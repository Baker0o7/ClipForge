package com.baker.clipforge

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.provider.OpenableColumns
import java.io.File

enum class JobState { QUEUED, RUNNING, DONE, FAILED }

/** One export, of the project as it was when asked for. */
data class ExportJob(
    val id: Int,
    val project: Project,
    val state: JobState = JobState.QUEUED,
    val percent: Int = 0,
    val uri: Uri? = null,
    val detail: String = "",
    /** What had to be changed for this phone to manage it. */
    val note: String = "",
)

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    var project by mutableStateOf(Project())
        private set
    var selectedId by mutableStateOf<Long?>(null)
    var message by mutableStateOf<String?>(null)
    /** Exports waiting, running and finished, oldest first. */
    var jobs by mutableStateOf(emptyList<ExportJob>())
        private set
    val exporting: Boolean get() = jobs.any { it.state == JobState.QUEUED || it.state == JobState.RUNNING }
    val progress: Int get() = jobs.find { it.state == JobState.RUNNING }?.percent ?: 0
    private var nextJob = 1

    private val history = ArrayDeque<Project>()
    var undoCount by mutableIntStateOf(0)
        private set
    private val future = ArrayDeque<Project>()
    var redoCount by mutableIntStateOf(0)
        private set
    var exported by mutableStateOf<Uri?>(null)
    var importing by mutableStateOf(false)
        private set

    private var nextId = 1L
    private val exporter = Exporter(app)
    private var poll: Job? = null

    private val drafts = Drafts(app)
    private val recorder = Recorder(app)
    private val stabilizer = Stabilizer(app)
    private var steadying: Job? = null
    /** Percent done while a clip is being stabilised, otherwise null. */
    var stabilizing by mutableStateOf<Int?>(null)
        private set
    private val freezer = Freezer(app)
    var freezing by mutableStateOf(false)
        private set
    private val transcriber = Transcriber(app)
    private val reframer = Reframer(app)
    private val keyer = Keyer(app)
    private val luts = File(app.filesDir, "luts").apply { mkdirs() }
    private var thinking: Job? = null
    /** What the captioning or reframing work is doing and how far along, or null when idle. */
    var working by mutableStateOf<Pair<String, Int>?>(null)
        private set
    private val speaker = Speaker(app)
    var speaking by mutableStateOf(false)
        private set
    private var recordingFrom = 0L
    var recording by mutableStateOf(false)
        private set

    /** Null while the drafts list is showing. */
    var draftId by mutableStateOf<Long?>(null)
        private set
    var draftList by mutableStateOf(emptyList<DraftInfo>())
        private set

    private fun refreshDrafts() = drafts.list { draftList = it }

    init {
        // Half-written videos left behind if the app was closed during an export.
        app.cacheDir.listFiles { f -> f.name.startsWith("export_") }?.forEach { it.delete() }
        // Files left over from deleted drafts and undone edits. Listed now, so that nothing made
        // from here on can be caught up in the clean-out.
        drafts.sweep(
            listOf(recorder.folder, stabilizer.folder, freezer.folder, reframer.folder, keyer.folder, luts)
                .flatMap { it.listFiles()?.toList().orEmpty() }
        )
        refreshDrafts()
        // Keeps the app alive while there is work to finish.
        viewModelScope.launch {
            snapshotFlow { exporting || working != null || stabilizing != null }.distinctUntilChanged().collect { busy ->
                val service = Intent(app, WorkService::class.java)
                runCatching { if (busy) app.startService(service) else app.stopService(service) }
            }
        }
    }

    fun openDraft(id: Long) {
        val saved = drafts.load(id) ?: run {
            message = "That draft could not be opened"
            return
        }
        reset(saved)
        draftId = id
    }

    fun newDraft(uris: List<Uri>) {
        reset(Project())
        draftId = System.currentTimeMillis()
        addClips(uris)
    }

    /** Back to the list. A draft with no clips is not worth keeping. */
    fun closeDraft() {
        val id = draftId ?: return
        if (project.clips.isEmpty()) drafts.delete(id)
        draftId = null
        refreshDrafts()
    }

    fun deleteDraft(id: Long) {
        drafts.delete(id)
        refreshDrafts()
    }

    private fun reset(to: Project) {
        project = to
        selectedId = null
        history.clear()
        future.clear()
        undoCount = 0
        redoCount = 0
        val ids = to.clips.map { it.id } + to.texts.map { it.id } + to.captions.map { it.id } +
            to.voices.map { it.id } + to.stickers.map { it.id } + to.pips.map { it.id }
        nextId = (ids.maxOrNull() ?: 0L) + 1
    }

    private fun persist() {
        draftId?.let { drafts.save(it, project) }
    }

    /** Swaps the video of the selected clip, keeping its length where possible and its settings. */
    fun replaceSelected(uri: Uri) = viewModelScope.launch {
        val id = selectedId ?: return@launch
        val ms = withContext(Dispatchers.IO) { durationOf(uri) }
        if (ms == null) {
            message = "That file could not be read"
            return@launch
        }
        drafts.keepAccess(uri)
        edit { p ->
            p.copy(clips = p.clips.map {
                if (it.id != id) it
                else it.copy(uri = uri, sourceMs = ms, startMs = 0, endMs = minOf(ms, it.endMs - it.startMs), original = null)
            })
        }
    }

    val selected: Clip? get() = project.clips.find { it.id == selectedId }

    fun edit(retime: Boolean = true, change: (Project) -> Project) {
        var next = change(project)
        // Captions follow their video, unless this edit is about the captions themselves.
        if (retime && next.clips != project.clips && next.captions.isNotEmpty() && next.captions == project.captions) {
            next = next.copy(captions = retimeCaptions(project, next, ::newId))
        }
        if (next == project) return
        history.addLast(project)
        if (history.size > 30) history.removeFirst()
        undoCount = history.size
        future.clear()
        redoCount = 0
        project = next
        persist()
    }

    /** How to export is not part of the edit, so undo and redo leave it as it was chosen. */
    fun setExport(change: (ExportSettings) -> ExportSettings) {
        fun apply(p: Project) = p.copy(export = change(p.export))
        val next = apply(project)
        if (next == project) return
        for (i in history.indices) history[i] = apply(history[i])
        for (i in future.indices) future[i] = apply(future[i])
        project = next
        persist()
    }

    fun undo() {
        val previous = history.removeLastOrNull() ?: return
        future.addLast(project)
        restore(previous)
    }

    fun redo() {
        val next = future.removeLastOrNull() ?: return
        history.addLast(project)
        restore(next)
    }

    private fun restore(to: Project) {
        project = to
        undoCount = history.size
        redoCount = future.size
        persist()
    }

    fun newId() = nextId++

    /** Takes the sound of a video as the music, after checking it has any. */
    fun setSoundFromVideo(uri: Uri) = viewModelScope.launch {
        val draft = draftId
        val hasSound = withContext(Dispatchers.IO) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(getApplication<Application>(), uri)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
            } catch (e: Exception) {
                false
            } finally {
                r.release()
            }
        }
        if (draftId != draft) return@launch
        if (hasSound) setMusic(uri) else message = "That video has no sound"
    }

    fun setMusic(uri: Uri) {
        drafts.keepAccess(uri)
        // Beats belong to the old song.
        edit { it.copy(music = uri, musicStartMs = 0, beats = emptyList(), songMs = 0) }
    }

    /** A new overlay video replaces any it would overlap, as only one shows at a time. */
    fun addPip(uri: Uri, atMs: Long) = viewModelScope.launch {
        val pip = withContext(Dispatchers.IO) { readPip(uri, atMs) }
        if (pip == null) {
            message = "That video could not be read"
            return@launch
        }
        drafts.keepAccess(uri)
        edit { p ->
            p.copy(pips = p.pips.filterNot { it.startMs < pip.endMs && pip.startMs < it.endMs } + pip)
        }
    }

    private fun readPip(uri: Uri, atMs: Long): Pip? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(getApplication<Application>(), uri)
            fun read(key: Int) = r.extractMetadata(key)?.toLong() ?: 0
            val ms = read(MediaMetadataRetriever.METADATA_KEY_DURATION)
            var w = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            var h = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val turned = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
            if (turned) w = h.also { h = w }
            if (ms < MIN_CLIP_MS || w <= 0 || h <= 0) null
            else Pip(
                newId(), uri, ms, h.toFloat() / w,
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null, atMs,
            )
        } catch (e: Exception) {
            null
        } finally {
            r.release()
        }
    }

    fun addSticker(uri: Uri, atMs: Long) {
        drafts.keepAccess(uri)
        val sticker = Sticker(newId(), uri, startMs = atMs)
        edit { it.copy(stickers = it.stickers + sticker) }
    }

    fun addClips(uris: List<Uri>) = viewModelScope.launch {
        val draft = draftId
        importing = true
        uris.forEach(drafts::keepAccess)
        val found = withContext(Dispatchers.IO) { uris.mapNotNull { u -> durationOf(u)?.let { u to it } } }
        if (found.size < uris.size) message = "Some files could not be read"
        val clips = found.map { (uri, ms) -> Clip(newId(), uri, ms) }
        if (draftId == draft) edit { it.copy(clips = it.clips + clips) }
        importing = false
    }

    private fun durationOf(uri: Uri): Long? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(getApplication<Application>(), uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
                ?.takeIf { it >= MIN_CLIP_MS }
        } catch (e: Exception) {
            null
        } finally {
            r.release()
        }
    }

    fun updateSelected(change: (Clip) -> Clip) = edit { p ->
        p.copy(clips = p.clips.map { if (it.id == selectedId) change(it) else it })
    }

    /** Splits whichever clip is under the playhead. */
    fun split(atMs: Long) {
        var offset = 0L
        for ((i, c) in project.clips.withIndex()) {
            if (atMs < offset + c.outputMs) {
                val cut = c.startMs + ((atMs - offset) * c.speed).toLong()
                if (cut - c.startMs < MIN_CLIP_MS || c.endMs - cut < MIN_CLIP_MS) break
                val second = c.copy(id = newId(), startMs = cut, transition = Transition.NONE)
                edit { p ->
                    p.copy(clips = p.clips.toMutableList().apply {
                        set(i, c.copy(endMs = cut))
                        add(i + 1, second)
                    })
                }
                selectedId = second.id
                return
            }
            offset += c.outputMs
        }
        message = "Move the playhead further from the clip edge"
    }

    fun deleteSelected() {
        edit { p -> p.copy(clips = p.clips.filterNot { it.id == selectedId }) }
        selectedId = null
    }

    fun duplicateSelected() {
        val i = project.clips.indexOfFirst { it.id == selectedId }
        if (i < 0) return
        val copy = project.clips[i].copy(id = newId())
        edit { p -> p.copy(clips = p.clips.toMutableList().apply { add(i + 1, copy) }) }
        selectedId = copy.id
    }

    /** Holds the frame under the playhead as a still clip, cutting the video around it. */
    fun freeze(atMs: Long) {
        if (freezing) return
        var offset = 0L
        val clip = project.clips.firstOrNull {
            val inside = atMs < offset + it.outputMs
            if (!inside) offset += it.outputMs
            inside
        } ?: project.clips.lastOrNull()?.also { offset -= it.outputMs } ?: return
        val cut = (clip.startMs + ((atMs - offset) * clip.speed).toLong()).coerceIn(clip.startMs, clip.endMs)
        val draft = draftId
        freezing = true
        viewModelScope.launch {
            try {
                // The very end of a video often has no frame to read.
                val frame = cut.coerceAtMost(clip.endMs - 50)
                val file = freezer.run(clip.uri, frame)
                val still = Clip(
                    newId(), Uri.fromFile(file), FREEZE_MAX_MS, endMs = FREEZE_MS,
                    turns = clip.turns, mirrored = clip.mirrored, fill = clip.fill, fx = clip.fx,
                    zoom = clip.zoom, panX = clip.panX, panY = clip.panY,
                )
                if (draftId != draft) return@launch
                edit { p ->
                    val i = p.clips.indexOfFirst { it.id == clip.id }
                    if (i < 0) return@edit p
                    val clips = p.clips.toMutableList()
                    when {
                        cut - clip.startMs < MIN_CLIP_MS -> clips.add(i, still)
                        clip.endMs - cut < MIN_CLIP_MS -> clips.add(i + 1, still)
                        else -> {
                            clips[i] = clip.copy(endMs = cut)
                            clips.add(i + 1, still)
                            clips.add(i + 2, clip.copy(id = newId(), startMs = cut, transition = Transition.NONE))
                        }
                    }
                    p.copy(clips = clips)
                }
                selectedId = still.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Could not freeze the frame: ${e.message}"
            } finally {
                freezing = false
            }
        }
    }

    fun stabilizeSelected() {
        val clip = selected ?: return
        if (stabilizing != null) return
        stabilizing = 0
        steadying = viewModelScope.launch {
            try {
                val file = stabilizer.run(clip) { stabilizing = it }
                val ms = withContext(Dispatchers.IO) { durationOf(Uri.fromFile(file)) }
                    ?: error("The stabilised video could not be read")
                edit { p ->
                    p.copy(clips = p.clips.map {
                        if (it.id != clip.id) it
                        else it.copy(uri = Uri.fromFile(file), sourceMs = ms, startMs = 0, endMs = ms, original = null)
                    })
                }
                message = "Clip stabilised. Undo to compare."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Could not stabilise: ${e.message}"
            } finally {
                stabilizing = null
            }
        }
    }

    fun cancelStabilizing() {
        steadying?.cancel()
    }

    /** Adds a spoken version of a text where the text appears, replacing any earlier one. */
    fun speak(item: TextItem) {
        if (speaking) return
        val draft = draftId
        speaking = true
        viewModelScope.launch {
            try {
                val (file, length) = speaker.speak(item.text, recorder.folder)
                if (draftId != draft) return@launch
                val take = Voice(newId(), file.absolutePath, item.startMs, length, item.id)
                edit { p ->
                    p.copy(voices = p.voices.filterNot {
                        it.textId == item.id || (it.startMs < take.endMs && take.startMs < it.endMs)
                    } + take)
                }
            } catch (e: TimeoutCancellationException) {
                Log.e("ClipForge", "Speech timed out", e)
                message = "Text-to-speech did not respond"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("ClipForge", "Speech failed", e)
                message = "Could not read the text: ${e.message}"
            } finally {
                speaking = false
            }
        }
    }

    fun generateCaptions(language: SpeechLanguage, model: SpeechModel, translate: Boolean = false) {
        if (working != null) return
        val draft = draftId
        val from = project
        working = "Getting ready" to 0
        thinking = viewModelScope.launch {
            try {
                val words = transcriber.words(from, model, language, translate) { stage, percent -> working = stage to percent }
                if (draftId != draft) return@launch
                if (words.isEmpty()) {
                    message = "No speech was found"
                } else {
                    val lines = toCaptions(words, ::newId)
                    edit { it.copy(captions = lines) }
                    message = if (translate) "${lines.size} English caption lines added. Undo to compare."
                    else "${lines.size} caption lines added"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Throwable, so that running out of memory is reported rather than closing the app.
                Log.e("ClipForge", "Captions failed", e)
                message = "Could not make captions: ${e.message}"
            } finally {
                working = null
            }
        }
    }

    /** Crops clips to the video's shape, following faces or movement. A wide video becomes 9:16. */
    fun reframe(only: Long?) {
        if (working != null) return
        val draft = draftId
        val targets = project.clips.filter { only == null || it.id == only }
        val ratio = if (project.ratio == Ratio.WIDE) Ratio.TALL else project.ratio
        working = "Finding the subject" to 0
        thinking = viewModelScope.launch {
            try {
                val results = mutableMapOf<Long, Clip>()
                var faces = 0
                var turned = 0
                targets.forEachIndexed { i, clip ->
                    if (clip.turns != 0) {
                        turned++
                        return@forEachIndexed
                    }
                    val done = reframer.run(clip, ratio.width.toFloat() / ratio.height) {
                        working = "Following the subject" to (i * 100 + it) / targets.size
                    } ?: return@forEachIndexed
                    val uri = Uri.fromFile(done.file)
                    val ms = withContext(Dispatchers.IO) { durationOf(uri) }
                        ?: error("The reframed video could not be read")
                    faces += done.facesSeen
                    results[clip.id] = clip.copy(
                        uri = uri, sourceMs = ms, startMs = 0, endMs = ms,
                        fill = true, zoom = 1f, panX = 0f, panY = 0f, original = null,
                    )
                }
                Log.i("ClipForge", "Reframed ${results.size} clips, $faces checks saw a face")
                if (draftId != draft) return@launch
                if (results.isEmpty()) {
                    message = if (turned > 0) "Undo the rotation first, then reframe"
                    else "Already the right shape, so nothing to reframe"
                } else {
                    edit { p -> p.copy(ratio = ratio, export = p.export.copy(width = 0, height = 0), clips = p.clips.map { results[it.id] ?: it }) }
                    message = (if (faces > 0) "Reframed on faces" else "No face found, followed movement") +
                        ". Undo to compare."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("ClipForge", "Reframe failed", e)
                message = "Could not reframe: ${e.message}"
            } finally {
                working = null
            }
        }
    }

    /** Cuts, shapes and finishes the whole video in one go, as a single step to undo. */
    fun autoEdit(options: AutoOptions) {
        if (working != null || project.clips.isEmpty()) return
        val draft = draftId
        val from = project
        working = "Looking at your video" to 0
        thinking = viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val notes = mutableListOf<String>()
                var next = from
                when (options.style) {
                    EditStyle.TALKING -> {
                        var removedMs = 0L
                        val pieces = from.clips.flatMapIndexed { i, clip ->
                            working = "Finding pauses" to i * 100 / from.clips.size
                            val stretches = if (from.originalMuted) null else withContext(Dispatchers.Default) {
                                decodeMono(app, clip.uri, clip.startMs, clip.endMs)?.let { spokenStretches(it, 550) }
                            }
                            val cut = if (stretches == null) listOf(clip) else cutPauses(clip, stretches, ::newId)
                            removedMs += clip.outputMs - cut.sumOf { it.outputMs }
                            cut
                        }
                        if (removedMs > 0) notes += "%.1f s of pauses cut".format(removedMs / 1000f)
                        next = next.copy(clips = pieces)
                    }
                    EditStyle.HIGHLIGHTS -> {
                        var frames = 0
                        val total = from.clips.sumOf { minOf(60L, (it.endMs - it.startMs) / 500 + 1) }.coerceAtLeast(1)
                        val scores = withContext(Dispatchers.IO) {
                            from.clips.map { clip ->
                                scoreClip(app, clip) {
                                    ensureActive()
                                    working = "Picking the best moments" to (frames++ * 100 / total).toInt().coerceAtMost(99)
                                }
                            }
                        }
                        // The song is listened to if that has not been done yet.
                        val song = from.music
                        if (song != null && from.beats.isEmpty()) {
                            working = "Listening for the beat" to 0
                            withContext(Dispatchers.Default) {
                                decodeMono(app, song, 0, 600_000)?.let { findBeats(it) to it.size * 1000L / SAMPLE_RATE }
                            }?.let { (beats, ms) -> next = next.copy(beats = beats, songMs = ms) }
                        }
                        val beatMs = tempo(next.beats).takeIf { it > 0 }?.let { 60_000L / it }
                        val perShot = beatMs?.let { (2500f / it).roundToInt().coerceIn(2, 8) }
                        val shotMs = if (beatMs != null && perShot != null) beatMs * perShot else 2500L
                        var shots = highlights(from.clips, scores, options.lengthMs, shotMs, ::newId)
                        if (perShot != null && song != null) {
                            shots = syncToBeats(next.copy(clips = shots), perShot)
                            next = next.copy(originalMuted = true)
                            notes += "cut to the beat"
                        }
                        next = next.copy(clips = withTransitions(shots))
                        notes += "${shots.size} shots"
                    }
                    EditStyle.CINEMATIC -> {
                        next = next.copy(clips = from.clips.mapIndexed { i, clip ->
                            // Shakes off the reach for the record button at either end.
                            val trim = if (clip.endMs - clip.startMs > 2500) 300L else 0L
                            clip.copy(
                                startMs = clip.startMs + trim, endMs = clip.endMs - trim,
                                transition = if (i == 0) Transition.NONE else Transition.CROSSFADE,
                            )
                        })
                    }
                }

                // Existing captions follow the cuts now, before any clip is swapped for a new file.
                if (next.clips != from.clips && from.captions.isNotEmpty()) {
                    next = next.copy(captions = retimeCaptions(from, next, ::newId))
                }

                working = "Grading the colour" to 0
                val curves = withContext(Dispatchers.IO) { autoCurves(app, next.clips) }
                val preset = when (options.style) {
                    EditStyle.TALKING -> GradePreset.NONE
                    EditStyle.HIGHLIGHTS -> GradePreset.TEAL_ORANGE
                    EditStyle.CINEMATIC -> GradePreset.FILM
                }
                next = next.copy(
                    grade = next.grade.copy(preset = preset, curves = curves ?: next.grade.curves, strength = 0.8f),
                    enhance = true,
                )

                if (options.vertical) {
                    val ratio = Ratio.TALL
                    var reframed = false
                    val clips = next.clips.mapIndexed { i, clip ->
                        if (clip.turns != 0) return@mapIndexed clip
                        val done = reframer.run(clip, ratio.width.toFloat() / ratio.height) {
                            working = "Making it vertical" to (i * 100 + it) / next.clips.size
                        } ?: return@mapIndexed clip
                        val uri = Uri.fromFile(done.file)
                        val ms = withContext(Dispatchers.IO) { durationOf(uri) } ?: error("The reframed video could not be read")
                        reframed = true
                        clip.copy(uri = uri, sourceMs = ms, startMs = 0, endMs = ms, fill = true, original = null)
                    }
                    next = next.copy(clips = clips, ratio = ratio, export = next.export.copy(width = 0, height = 0))
                    if (reframed) notes += "made vertical"
                }

                if (options.captions || options.tidy) {
                    // The edit is still worth having if the speech cannot be read.
                    try {
                        val (model, language) = speechChoice()
                        var words = transcriber.words(next, model, language) { stage, percent ->
                            working = stage to percent
                        }
                        if (options.tidy) {
                            val stumbles = findStumbles(words)
                            if (stumbles.isNotEmpty()) {
                                val before = next.copy(captions = words.map { Caption(newId(), listOf(it)) })
                                val after = before.copy(clips = removeStretches(before.clips, stumbles, ::newId))
                                if (after.clips.isNotEmpty()) {
                                    // The words move with the cuts, and the ones cut out drop away.
                                    words = retimeCaptions(before, after, ::newId).flatMap { it.words }
                                    next = next.copy(
                                        clips = after.clips,
                                        captions = retimeCaptions(next, next.copy(clips = after.clips), ::newId),
                                    )
                                    notes += "${stumbles.size} stumbles cut"
                                }
                            }
                        }
                        if (options.captions && words.isNotEmpty()) {
                            next = next.copy(captions = toCaptions(words, ::newId))
                            notes += "captions added"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Log.e("ClipForge", "Captions failed during auto edit", e)
                        notes += "speech not read: ${e.message}"
                    }
                }

                // Last, so that it aims at the pieces as they finally are.
                if (options.style == EditStyle.TALKING) {
                    working = "Framing the shots" to 0
                    val shape = next.frameWidth.toFloat() / next.frameHeight
                    next = next.copy(clips = withContext(Dispatchers.IO) { withPunchIns(app, next.clips, shape) })
                }

                if (draftId != draft) return@launch
                if (project != from) {
                    message = "The video changed while it was being edited, so nothing was applied"
                    return@launch
                }
                selectedId = null
                edit(retime = false) { next }
                message = "Edited" + (if (notes.isEmpty()) "" else ": " + notes.joinToString()) + ". Undo to compare."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("ClipForge", "Auto edit failed", e)
                message = "Could not finish the edit: ${e.message}"
            } finally {
                working = null
            }
        }
    }

    /** The language and quality last chosen for captions. */
    private fun speechChoice(): Pair<SpeechModel, SpeechLanguage> {
        val saved = getApplication<Application>().getSharedPreferences("captions", Context.MODE_PRIVATE)
        val model = SpeechModel.entries.find { it.name == saved.getString("model", null) } ?: SpeechModel.FAST
        val language = SpeechLanguage.entries.find { it.name == saved.getString("language", null) } ?: SpeechLanguage.AUTO
        return model to language
    }

    /** Listens to the whole video and cuts out filler words and repeats. */
    fun cleanSpeech() {
        if (working != null || project.clips.isEmpty()) return
        val draft = draftId
        val from = project
        working = "Listening" to 0
        thinking = viewModelScope.launch {
            try {
                val (model, language) = speechChoice()
                val words = transcriber.words(from, model, language) { stage, percent -> working = stage to percent }
                val stumbles = findStumbles(words)
                if (draftId != draft) return@launch
                val clips = removeStretches(from.clips, stumbles, ::newId)
                if (project != from) {
                    message = "The video changed while it was being checked, so nothing was cut"
                } else if (words.isEmpty()) {
                    message = "No speech was found"
                } else if (stumbles.isEmpty() || clips.isEmpty()) {
                    message = "No filler words or repeats found"
                } else {
                    selectedId = null
                    edit { it.copy(clips = clips) }
                    message = "Cut ${stumbles.size} filler words or repeats. Undo to compare."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("ClipForge", "Cleaning up speech failed", e)
                message = "Could not clean up the speech: ${e.message}"
            } finally {
                working = null
            }
        }
    }

    /** Cuts the part of the video under one caption line. */
    fun cutCaption(id: Long) {
        val line = project.captions.find { it.id == id } ?: return
        val clips = removeStretches(project.clips, listOf(line.startMs..line.endMs), ::newId)
        if (clips.isEmpty()) {
            message = "That line is the whole video"
            return
        }
        selectedId = null
        edit { it.copy(clips = clips) }
        message = "Cut from the video"
    }

    fun cancelWork() {
        thinking?.cancel()
    }

    fun startRecording(atMs: Long): Boolean {
        if (recording) return false
        recordingFrom = atMs
        recording = recorder.start()
        if (!recording) message = "Could not open the microphone"
        return recording
    }

    /** A new take replaces any it overlaps. */
    fun stopRecording() {
        if (!recording) return
        recording = false
        val (file, length) = recorder.stop() ?: return
        val take = Voice(newId(), file.absolutePath, recordingFrom, length)
        edit { p ->
            p.copy(voices = p.voices.filterNot { it.startMs < take.endMs && take.startMs < it.endMs } + take)
        }
    }

    fun move(by: Int) = edit { p ->
        val from = p.clips.indexOfFirst { it.id == selectedId }
        val to = from + by
        if (from < 0 || to !in p.clips.indices) p
        else p.copy(clips = p.clips.toMutableList().apply { add(to, removeAt(from)) })
    }

    /** Finds the beats of the music. */
    fun detectBeats() {
        val song = project.music ?: return
        if (working != null) return
        val draft = draftId
        working = "Listening for the beat" to 0
        thinking = viewModelScope.launch {
            try {
                val (beats, length) = withContext(Dispatchers.Default) {
                    // Ten minutes is plenty, and keeps a long recording from using up memory.
                    val samples = decodeMono(getApplication(), song, 0, 600_000) ?: error("That music has no sound")
                    findBeats(samples) to samples.size * 1000L / SAMPLE_RATE
                }
                if (draftId != draft || project.music != song) return@launch
                if (beats.isEmpty()) message = "No steady beat was found"
                else {
                    edit { it.copy(beats = beats, songMs = length) }
                    message = "${beats.size} beats found, about ${tempo(beats)} a minute"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("ClipForge", "Beat detection failed", e)
                message = "Could not find the beat: ${e.message}"
            } finally {
                working = null
            }
        }
    }

    fun syncCuts(every: Int?) {
        val synced = syncToBeats(project, every)
        if (synced == project.clips) message = "The cuts are already on the beat, or there is no video to spare"
        else edit { it.copy(clips = synced) }
    }

    fun greenScreen(clipId: Long, key: ChromaKey?, backdrop: Backdrop) {
        val clip = project.clips.find { it.id == clipId } ?: return
        if (working != null) return
        val draft = draftId
        val from = clip.original ?: Original(clip.uri, clip.sourceMs, clip.startMs, clip.endMs)
        // Redone from the untouched video, keeping any trimming done since.
        val source = if (clip.original == null) clip else clip.copy(
            uri = from.uri, sourceMs = from.sourceMs,
            startMs = from.startMs + clip.startMs, endMs = from.startMs + clip.endMs, original = null,
        )
        working = "Replacing the background" to 0
        thinking = viewModelScope.launch {
            try {
                val file = keyer.run(source, key, backdrop) { working = "Replacing the background" to it }
                val ms = withContext(Dispatchers.IO) { durationOf(Uri.fromFile(file)) }
                    ?: error("The new video could not be read")
                if (draftId != draft) return@launch
                val original = Original(source.uri, source.sourceMs, source.startMs, source.endMs)
                edit { p ->
                    p.copy(clips = p.clips.map {
                        if (it.id != clipId) it
                        else it.copy(uri = Uri.fromFile(file), sourceMs = ms, startMs = 0, endMs = ms, original = original)
                    })
                }
                message = "Background replaced"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("ClipForge", "Green screen failed", e)
                message = "Could not replace the background: ${e.message}"
            } finally {
                working = null
            }
        }
    }

    /** Splits every clip around its pauses and drops them. */
    fun removePauses(minPauseMs: Long) {
        if (working != null) return
        if (project.originalMuted) {
            message = "Turn the original sound back on first"
            return
        }
        val draft = draftId
        val from = project.clips
        working = "Finding pauses" to 0
        thinking = viewModelScope.launch {
            try {
                var removedMs = 0L
                var unclear = 0
                val clips = from.flatMapIndexed { i, clip ->
                    working = "Finding pauses" to i * 100 / from.size
                    val stretches = withContext(Dispatchers.Default) {
                        decodeMono(getApplication(), clip.uri, clip.startMs, clip.endMs)
                            ?.let { spokenStretches(it, minPauseMs) }
                    }
                    if (stretches == null) unclear++
                    val pieces = if (stretches == null) listOf(clip) else cutPauses(clip, stretches, ::newId)
                    removedMs += clip.outputMs - pieces.sumOf { it.outputMs }
                    pieces
                }
                if (draftId != draft || project.clips != from) return@launch
                if (clips == from) {
                    message = if (unclear == from.size) "No clear pauses in this sound" else "No pauses that long"
                } else {
                    selectedId = null
                    edit { it.copy(clips = clips) }
                    message = "Cut ${"%.1f".format(removedMs / 1000f)} s of pauses. Undo to compare."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("ClipForge", "Cutting pauses failed", e)
                message = "Could not cut the pauses: ${e.message}"
            } finally {
                working = null
            }
        }
    }

    /** Sets the tone curves from what is in the footage. */
    fun autoColor() {
        if (working != null) return
        val draft = draftId
        val clips = project.clips
        working = "Looking at the colour" to 0
        thinking = viewModelScope.launch {
            try {
                val curves = withContext(Dispatchers.IO) { autoCurves(getApplication(), clips) }
                if (draftId != draft) return@launch
                if (curves == null) message = "No frame could be read"
                else {
                    edit { it.copy(grade = it.grade.copy(curves = curves, strength = 1f)) }
                    message = "Colour adjusted. Fine-tune it in Grade, or undo."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("ClipForge", "Auto colour failed", e)
                message = "Could not adjust the colour: ${e.message}"
            } finally {
                working = null
            }
        }
    }

    fun removeGreenScreen(clipId: Long) = edit { p ->
        p.copy(clips = p.clips.map {
            val from = it.original
            if (it.id != clipId || from == null) it
            else it.copy(
                uri = from.uri, sourceMs = from.sourceMs, startMs = from.startMs + it.startMs,
                endMs = (from.startMs + it.endMs).coerceAtMost(from.sourceMs), original = null,
            )
        })
    }

    /** Copies a .cube file into the app and turns it on. */
    fun importLut(uri: Uri) {
        val draft = draftId
        viewModelScope.launch {
            try {
                val (file, name) = withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    val file = File(luts, "lut_${System.currentTimeMillis()}.cube")
                    app.contentResolver.openInputStream(uri)!!.use { input ->
                        file.outputStream().use { input.copyTo(it) }
                    }
                    try {
                        file.useLines { parseCube(it) }
                    } catch (e: Exception) {
                        file.delete()
                        throw e
                    }
                    val name = app.contentResolver
                        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                        ?: uri.lastPathSegment ?: "LUT"
                    file to name
                }
                if (draftId != draft) return@launch
                edit { it.copy(grade = it.grade.copy(lut = file.absolutePath, lutName = name, strength = 1f)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Could not use that LUT: ${e.message}"
            }
        }
    }

    /** Adds the project as it is now to the export queue. */
    fun export() {
        if (project.clips.isEmpty()) return
        jobs = jobs + ExportJob(nextJob++, project)
        runNext()
    }

    private fun update(id: Int, change: (ExportJob) -> ExportJob) {
        jobs = jobs.map { if (it.id == id) change(it) else it }
    }

    private fun runNext() {
        if (jobs.any { it.state == JobState.RUNNING }) return
        val job = jobs.find { it.state == JobState.QUEUED } ?: return
        update(job.id) { it.copy(state = JobState.RUNNING) }
        fun finished() {
            poll?.cancel()
            runNext()
        }
        poll = viewModelScope.launch {
            while (true) {
                delay(300)
                update(job.id) { it.copy(percent = exporter.progress()) }
            }
        }
        exporter.start(
            job.project,
            onDone = { uri, detail ->
                update(job.id) { it.copy(state = JobState.DONE, percent = 100, uri = uri, detail = detail + it.note) }
                if (jobs.none { it.state == JobState.QUEUED }) exported = uri
                else message = "Video ${job.id} saved, starting the next"
                finished()
            },
            onFailed = { reason ->
                // Not every phone can encode H.265 or anything above 1080p, so try something easier.
                val wanted = job.project.export
                val easier = when {
                    wanted.hevc -> wanted.copy(hevc = false) to "H.265"
                    !wanted.custom && wanted.shortSide > 1080 -> wanted.copy(shortSide = 1080) to "that size"
                    else -> null
                }
                if (easier == null) {
                    update(job.id) { it.copy(state = JobState.FAILED, detail = reason) }
                    message = "Export failed. $reason"
                } else {
                    update(job.id) {
                        it.copy(
                            project = it.project.copy(export = easier.first), state = JobState.QUEUED, percent = 0,
                            note = it.note + " · this phone could not do ${easier.second}",
                        )
                    }
                    message = "This phone could not do ${easier.second}, trying again without it"
                }
                finished()
            },
        )
    }

    fun clearFinished() {
        jobs = jobs.filter { it.state == JobState.QUEUED || it.state == JobState.RUNNING }
    }

    /** Cancels one export, or clears it from the list if it has finished. */
    fun cancelExport(id: Int) {
        val job = jobs.find { it.id == id } ?: return
        if (job.state == JobState.RUNNING) {
            exporter.cancel()
            poll?.cancel()
        }
        jobs = jobs.filterNot { it.id == id }
        runNext()
    }

    override fun onCleared() {
        stopRecording()
        exporter.cancel()
        val app = getApplication<Application>()
        app.stopService(Intent(app, WorkService::class.java))
    }
}
