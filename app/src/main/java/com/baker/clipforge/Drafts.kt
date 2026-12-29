package com.baker.clipforge

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** What the drafts list shows. */
data class DraftInfo(val id: Long, val modified: Long, val project: Project)

/** Autosaved drafts, one file each. Media stays where it is; only its URI is stored. */
class Drafts(private val context: Context) {
    private val folder = File(context.filesDir, "drafts").apply { mkdirs() }

    init {
        // Earlier versions kept a single draft here.
        File(context.filesDir, "draft.json").takeIf { it.exists() }?.renameTo(File(folder, "1.json"))
    }

    private fun fileFor(id: Long) = AtomicFile(File(folder, "$id.json"))

    private fun ids(): List<Long> =
        folder.listFiles()?.mapNotNull { it.name.removeSuffix(".json").toLongOrNull() }.orEmpty()

    /** Every read and write goes through one thread, so they happen in the order they were asked for. */
    private fun <T> now(work: () -> T): T = disk.submit(Callable(work)).get()

    /** Newest first. Reads every draft, so the result arrives later, on the main thread. */
    fun list(onDone: (List<DraftInfo>) -> Unit) = disk.execute {
        val found = ids()
            .mapNotNull { id -> read(id)?.let { DraftInfo(id, File(folder, "$id.json").lastModified(), it) } }
            .sortedByDescending { it.modified }
        context.mainExecutor.execute { onDone(found) }
    }

    fun delete(id: Long) = disk.execute { fileFor(id).delete() }

    /** Removes those of [files] that no draft uses, unless a draft cannot be read. */
    fun sweep(files: List<File>) = disk.execute {
        val used = ids().map { read(it) ?: return@execute }
            .flatMap { p ->
                p.voices.map { it.path } + p.clips.mapNotNull { it.uri.path } +
                    p.clips.mapNotNull { it.original?.uri?.path } + listOfNotNull(p.grade.lut)
            }.toSet()
        files.filterNot { it.absolutePath in used }.forEach { it.delete() }
    }

    /** Without this, access to a picked file is lost when the app process dies. */
    fun keepAccess(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun save(id: Long, p: Project) = disk.execute { write(id, p) }

    private fun write(id: Long, p: Project) {
        val file = fileFor(id)
        val json = JSONObject()
            .put("filter", p.filter.name)
            .put("music", p.music?.toString())
            .put("originalMuted", p.originalMuted)
            .put("musicVolume", p.musicVolume.toDouble())
            .put("fades", p.fades)
            .put("export", JSONObject().put("shortSide", p.export.shortSide).put("width", p.export.width)
                .put("height", p.export.height).put("fps", p.export.fps).put("hevc", p.export.hevc)
                .put("mbps", p.export.mbps))
            .put("grade", JSONObject().put("preset", p.grade.preset.name)
                .put("curves", JSONArray(p.grade.curves.map { c -> JSONArray(c.map { it.toDouble() }) }))
                .put("shadows", wheel(p.grade.shadows)).put("mids", wheel(p.grade.mids))
                .put("highlights", wheel(p.grade.highlights)).put("lut", p.grade.lut)
                .put("lutName", p.grade.lutName).put("strength", p.grade.strength.toDouble()))
            .put("beats", JSONArray(p.beats))
            .put("songMs", p.songMs)
            .put("ratio", p.ratio.name)
            .put("enhance", p.enhance)
            .put("captionColor", p.captionColor)
            .put("captionY", p.captionY.toDouble())
            .put("captionSize", p.captionSize.toDouble())
            .put("captions", JSONArray(p.captions.map { c ->
                JSONObject().put("id", c.id).put("words", JSONArray(c.words.map {
                    JSONObject().put("text", it.text).put("startMs", it.startMs).put("endMs", it.endMs)
                        .put("fixed", it.fixed)
                }))
            }))
            .put("pips", JSONArray(p.pips.map {
                JSONObject().put("id", it.id).put("uri", it.uri.toString()).put("durationMs", it.durationMs)
                    .put("aspect", it.aspect.toDouble()).put("hasSound", it.hasSound).put("startMs", it.startMs)
                    .put("x", it.x.toDouble()).put("y", it.y.toDouble()).put("size", it.size.toDouble())
                    .put("volume", it.volume.toDouble())
            }))
            .put("musicStartMs", p.musicStartMs)
            .put("brightness", p.brightness.toDouble())
            .put("contrast", p.contrast.toDouble())
            .put("saturation", p.saturation.toDouble())
            .put("stickers", JSONArray(p.stickers.map {
                JSONObject().put("id", it.id).put("uri", it.uri.toString())
                    .put("x", it.x.toDouble()).put("y", it.y.toDouble()).put("size", it.size.toDouble())
                    .put("startMs", it.startMs).put("endMs", it.endMs)
            }))
            .put("voices", JSONArray(p.voices.map {
                JSONObject().put("id", it.id).put("path", it.path)
                    .put("startMs", it.startMs).put("durationMs", it.durationMs).put("textId", it.textId)
            }))
            .put("clips", JSONArray(p.clips.map {
                JSONObject().put("id", it.id).put("uri", it.uri.toString())
                    .put("sourceMs", it.sourceMs).put("startMs", it.startMs)
                    .put("endMs", it.endMs).put("speed", it.speed.toDouble())
                    .put("volume", it.volume.toDouble()).put("turns", it.turns).put("mirrored", it.mirrored).put("fill", it.fill).put("fx", it.fx.name).put("transition", it.transition.name).put("voiceFx", it.voiceFx.name)
                    .put("zoom", it.zoom.toDouble()).put("panX", it.panX.toDouble()).put("panY", it.panY.toDouble())
                    .put("original", it.original?.let { o ->
                        JSONObject().put("uri", o.uri.toString()).put("sourceMs", o.sourceMs)
                            .put("startMs", o.startMs).put("endMs", o.endMs)
                    })
            }))
            .put("texts", JSONArray(p.texts.map {
                JSONObject().put("id", it.id).put("text", it.text).put("color", it.color)
                    .put("size", it.size.toDouble()).put("x", it.x.toDouble()).put("y", it.y.toDouble())
                    .put("startMs", it.startMs).put("endMs", it.endMs).put("boxed", it.boxed).put("anim", it.anim.name).put("font", it.font.name)
            }))
        val stream = runCatching { file.startWrite() }.getOrNull() ?: return
        try {
            stream.write(json.toString().toByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
        }
    }

    /** Returns null if there is no usable draft. Media that has since been deleted is dropped. */
    fun load(id: Long): Project? = now { read(id) }

    private fun read(id: Long): Project? = runCatching {
        val json = JSONObject(String(fileFor(id).readFully()))
        Project(
            clips = json.getJSONArray("clips").objects().map {
                Clip(
                    it.getLong("id"), Uri.parse(it.getString("uri")), it.getLong("sourceMs"),
                    it.getLong("startMs"), it.getLong("endMs"), it.getDouble("speed").toFloat(), it.optDouble("volume", 1.0).toFloat(),
                    it.optInt("turns"), it.optBoolean("mirrored"), it.optBoolean("fill"),
                    runCatching { VideoFx.valueOf(it.optString("fx")) }.getOrDefault(VideoFx.NONE),
                    runCatching { Transition.valueOf(it.optString("transition")) }.getOrDefault(Transition.NONE),
                    runCatching { VoiceFx.valueOf(it.optString("voiceFx")) }.getOrDefault(VoiceFx.NONE),
                    it.optDouble("zoom", 1.0).toFloat(), it.optDouble("panX", 0.0).toFloat(),
                    it.optDouble("panY", 0.0).toFloat(),
                    it.optJSONObject("original")?.let { o ->
                        Original(Uri.parse(o.getString("uri")), o.getLong("sourceMs"), o.getLong("startMs"), o.getLong("endMs"))
                    },
                )
            }.filter { readable(it.uri) },
            texts = json.getJSONArray("texts").objects().map {
                TextItem(
                    it.getLong("id"), it.getString("text"), it.getInt("color"),
                    it.getDouble("size").toFloat(), it.getDouble("x").toFloat(),
                    it.getDouble("y").toFloat(), it.getLong("startMs"), it.getLong("endMs"), it.optBoolean("boxed"),
                    runCatching { TextAnim.valueOf(it.optString("anim")) }.getOrDefault(TextAnim.NONE),
                    runCatching { TextFont.valueOf(it.optString("font")) }.getOrDefault(TextFont.CLASSIC),
                )
            },
            filter = Filter.valueOf(json.getString("filter")),
            music = if (json.has("music")) Uri.parse(json.getString("music")).takeIf(::readable) else null,
            originalMuted = json.getBoolean("originalMuted"),
            musicVolume = json.getDouble("musicVolume").toFloat(),
            // Missing from drafts saved by earlier versions.
            fades = json.optBoolean("fades"),
            // Drafts from earlier versions only chose between 720p and 1080p.
            export = json.optJSONObject("export")?.let {
                ExportSettings(
                    it.optInt("shortSide", 720), it.optInt("width"), it.optInt("height"), it.optInt("fps"),
                    it.optBoolean("hevc"), it.optInt("mbps"),
                )
            } ?: ExportSettings(if (json.optBoolean("hd")) 1080 else 720),
            grade = json.optJSONObject("grade")?.let { g ->
                Grade(
                    runCatching { GradePreset.valueOf(g.optString("preset")) }.getOrDefault(GradePreset.NONE),
                    g.getJSONArray("curves").let { all ->
                        (0 until all.length()).map { i ->
                            val c = all.getJSONArray(i)
                            (0 until c.length()).map { c.getDouble(it).toFloat() }
                        }
                    },
                    wheel(g.getJSONObject("shadows")), wheel(g.getJSONObject("mids")),
                    wheel(g.getJSONObject("highlights")),
                    if (g.has("lut")) g.getString("lut") else null,
                    if (g.has("lutName")) g.getString("lutName") else null,
                    g.optDouble("strength", 1.0).toFloat(),
                )
            } ?: Grade(),
            beats = json.optJSONArray("beats")?.let { a -> (0 until a.length()).map(a::getLong) }.orEmpty(),
            songMs = json.optLong("songMs"),
            ratio = runCatching { Ratio.valueOf(json.optString("ratio")) }.getOrDefault(Ratio.TALL),
            enhance = json.optBoolean("enhance"),
            captionColor = json.optInt("captionColor", 0xFFFFD60A.toInt()),
            captionY = json.optDouble("captionY", 0.76).toFloat(),
            captionSize = json.optDouble("captionSize", 0.07).toFloat(),
            captions = json.optJSONArray("captions")?.objects().orEmpty().map { c ->
                Caption(c.getLong("id"), c.getJSONArray("words").objects().map {
                    Word(
                        it.getString("text"), it.getLong("startMs"), it.getLong("endMs"), it.optBoolean("fixed"),
                    )
                })
            }.filter { it.words.isNotEmpty() },
            pips = json.optJSONArray("pips")?.objects().orEmpty().map {
                Pip(
                    it.getLong("id"), Uri.parse(it.getString("uri")), it.getLong("durationMs"),
                    it.getDouble("aspect").toFloat(), it.getBoolean("hasSound"), it.getLong("startMs"),
                    it.getDouble("x").toFloat(), it.getDouble("y").toFloat(),
                    it.getDouble("size").toFloat(), it.getDouble("volume").toFloat(),
                )
            }.filter { readable(it.uri) },
            musicStartMs = json.optLong("musicStartMs"),
            brightness = json.optDouble("brightness", 0.0).toFloat(),
            contrast = json.optDouble("contrast", 0.0).toFloat(),
            saturation = json.optDouble("saturation", 0.0).toFloat(),
            stickers = json.optJSONArray("stickers")?.objects().orEmpty().map {
                Sticker(
                    it.getLong("id"), Uri.parse(it.getString("uri")), it.getDouble("x").toFloat(),
                    it.getDouble("y").toFloat(), it.getDouble("size").toFloat(),
                    it.getLong("startMs"), it.getLong("endMs"),
                )
            }.filter { readable(it.uri) },
            voices = json.optJSONArray("voices")?.objects().orEmpty().map {
                Voice(
                    it.getLong("id"), it.getString("path"), it.getLong("startMs"), it.getLong("durationMs"),
                    if (it.has("textId")) it.getLong("textId") else null,
                )
            }.filter { File(it.path).exists() },
        )
    }.getOrNull()

    private fun readable(uri: Uri): Boolean = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")!!.close()
    }.isSuccess

    private fun wheel(w: Wheel) =
        JSONObject().put("x", w.x.toDouble()).put("y", w.y.toDouble()).put("light", w.light.toDouble())

    private fun wheel(o: JSONObject) =
        Wheel(o.getDouble("x").toFloat(), o.getDouble("y").toFloat(), o.getDouble("light").toFloat())

    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

    private companion object {
        val disk = Executors.newSingleThreadExecutor()
    }
}
