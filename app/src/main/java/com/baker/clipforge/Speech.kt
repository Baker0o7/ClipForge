package com.baker.clipforge

import android.content.Context
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The native bridge to whisper.cpp. */
object Whisper {
    init {
        System.loadLibrary("clipforge_whisper")
    }

    external fun load(path: String): Long
    external fun free(handle: Long)
    external fun progress(): Int
    external fun cancel()
    external fun transcribe(handle: Long, audio: FloatArray, language: String, translate: Boolean, threads: Int): ByteArray?
}

enum class SpeechModel(val label: String, val file: String) {
    FAST("Fast · 60 MB", "ggml-base-q5_1.bin"),
    BETTER("Better · 190 MB", "ggml-small-q5_1.bin"),
}

enum class SpeechLanguage(val label: String, val code: String) {
    AUTO("Auto detect", "auto"),
    ENGLISH("English", "en"),
    ARABIC("العربية", "ar"),
}

private const val RATE = 16_000
private const val MODELS = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"

/** A stretch of sound to caption: which part of a file, and where it lands on the timeline. */
private data class Piece(
    val uri: Uri, val fromMs: Long, val toMs: Long, val at: Long, val speed: Float, val voice: Boolean = false,
)

private fun pieces(p: Project): List<Piece> {
    var offset = 0L
    val fromClips = p.clips.mapNotNull { clip ->
        val at = offset
        offset += clip.outputMs
        if (p.originalMuted || clip.volume == 0f) null
        else Piece(clip.uri, clip.startMs, clip.endMs, at, clip.speed)
    }
    // Spoken versions of on-screen text are already written down.
    val fromVoices = p.voices.filter { it.textId == null }
        .map { Piece(Uri.fromFile(File(it.path)), 0, it.durationMs, it.startMs, 1f, voice = true) }
    return fromClips + fromVoices
}

/** A phrase as words that share its time by their length. */
fun spread(phrase: String, fromMs: Long, toMs: Long, fixed: Boolean = false): List<Word> {
    val parts = phrase.split(Regex("\\s+")).filter { it.isNotEmpty() }
    val total = parts.sumOf { it.length + 1 }
    var used = 0
    return parts.map { part ->
        val start = fromMs + (toMs - fromMs) * used / total
        used += part.length + 1
        Word(part, start, fromMs + (toMs - fromMs) * used / total, fixed)
    }
}

/** Turns the project's speech into timed words, entirely on the phone. */
class Transcriber(private val context: Context) {
    private fun fileFor(model: SpeechModel) = File(File(context.filesDir, "models").apply { mkdirs() }, model.file)

    fun isReady(model: SpeechModel) = fileFor(model).exists()

    suspend fun words(
        project: Project,
        model: SpeechModel,
        language: SpeechLanguage,
        translate: Boolean = false,
        onStage: (String, Int) -> Unit,
    ): List<Word> = withContext(Dispatchers.IO) {
        val file = fileFor(model)
        if (!file.exists()) download(model, file) { onStage("Downloading speech model", it) }
        val pieces = pieces(project)
        onStage("Listening", 0)
        val handle = Whisper.load(file.absolutePath)
        if (handle == 0L) {
            file.delete()
            error("The speech model was damaged. Try again to download it afresh.")
        }
        try {
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            val words = mutableListOf<Word>()
            pieces.forEachIndexed { i, piece ->
                ensureActive()
                var audio = decodeMono(context, piece.uri, piece.fromMs, piece.toMs) ?: return@forEachIndexed
                val heardMs = audio.size * 1000L / RATE
                // The model gets nothing from less than a second of sound.
                if (audio.size < RATE * 3 / 2) audio = audio.copyOf(RATE * 3 / 2)
                val raw = coroutineScope {
                    val job = async(Dispatchers.Default) { Whisper.transcribe(handle, audio, language.code, translate, threads) }
                    try {
                        while (!job.isCompleted) {
                            onStage(if (translate) "Translating" else "Listening", (i * 100 + Whisper.progress()) / pieces.size)
                            delay(300)
                        }
                    } finally {
                        if (!job.isCompleted) Whisper.cancel()
                    }
                    job.await()
                }
                ensureActive()
                checkNotNull(raw) { "Speech recognition failed" }
                String(raw).lineSequence().forEach { line ->
                    val parts = line.split('\t', limit = 3)
                    if (parts.size < 3) return@forEach
                    val text = parts[2].trim()
                    val start = parts[0].toLong()
                    // Skip sound descriptions such as [Music] or (wind).
                    if (text.isEmpty() || text.first() in "[(*♪" || text.last() in "])♪" || start >= heardMs) {
                        return@forEach
                    }
                    val end = parts[1].toLong().coerceIn(start + 80, maxOf(start + 80, heardMs))
                    val from = piece.at + (start / piece.speed).toLong()
                    val to = piece.at + (end / piece.speed).toLong()
                    words += if (translate) spread(text, from, to, piece.voice) else listOf(Word(text, from, to, piece.voice))
                }
            }
            words
        } finally {
            Whisper.free(handle)
        }
    }

    private suspend fun download(model: SpeechModel, to: File, onProgress: (Int) -> Unit) {
        val part = File(to.path + ".part")
        val connection = URL(MODELS + model.file).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        try {
            check(connection.responseCode == 200) { "Download failed (${connection.responseCode})" }
            val total = connection.contentLengthLong
            var done = 0L
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        if (total > 0) onProgress((done * 100 / total).toInt())
                    }
                }
            }
            check(total <= 0 || done == total) { "The download was cut short" }
            check(part.renameTo(to)) { "Could not save the speech model" }
        } catch (e: java.io.IOException) {
            error("Could not download the speech model. Check your internet connection.")
        } finally {
            part.delete()
            connection.disconnect()
        }
    }
}
