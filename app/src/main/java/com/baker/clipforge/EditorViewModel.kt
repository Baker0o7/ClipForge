package com.baker.clipforge

import android.app.Application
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    var project by mutableStateOf(Project())
        private set
    var selectedId by mutableStateOf<Long?>(null)
    var message by mutableStateOf<String?>(null)
    var exporting by mutableStateOf(false)
        private set
    var progress by mutableIntStateOf(0)
        private set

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

    init {
        // Files left over from deleted drafts and undone edits. Listed now, so that nothing made
        // from here on can be caught up in the clean-out.
        drafts.sweep(
            listOf(recorder.folder, stabilizer.folder, freezer.folder, reframer.folder)
                .flatMap { it.listFiles()?.toList().orEmpty() }
        )
        refreshDrafts()
    }

    private fun refreshDrafts() = drafts.list { draftList = it }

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
                else it.copy(uri = uri, sourceMs = ms, startMs = 0, endMs = minOf(ms, it.endMs - it.startMs))
            })
        }
    }

    val selected: Clip? get() = project.clips.find { it.id == selectedId }

    fun edit(change: (Project) -> Project) {
        var next = change(project)
        // Captions follow their video, unless this edit is about the captions themselves.
        if (next.clips != project.clips && next.captions.isNotEmpty() && next.captions == project.captions) {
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
    fun setSoundFromVideo(uri: Uri) {
        val r = MediaMetadataRetriever()
        val hasSound = try {
            r.setDataSource(getApplication<Application>(), uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
        } catch (e: Exception) {
            false
        } finally {
            r.release()
        }
        if (hasSound) setMusic(uri) else message = "That video has no sound"
    }

    fun setMusic(uri: Uri) {
        drafts.keepAccess(uri)
        edit { it.copy(music = uri, musicStartMs = 0) }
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
                        else it.copy(uri = Uri.fromFile(file), sourceMs = ms, startMs = 0, endMs = ms)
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

    fun generateCaptions(language: SpeechLanguage, model: SpeechModel) {
        if (working != null) return
        val draft = draftId
        val from = project
        working = "Getting ready" to 0
        thinking = viewModelScope.launch {
            try {
                val words = transcriber.words(from, model, language) { stage, percent -> working = stage to percent }
                if (draftId != draft) return@launch
                if (words.isEmpty()) {
                    message = "No speech was found"
                } else {
                    val lines = toCaptions(words, ::newId)
                    edit { it.copy(captions = lines) }
                    message = "${lines.size} caption lines added"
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
                        fill = true, zoom = 1f, panX = 0f, panY = 0f,
                    )
                }
                Log.i("ClipForge", "Reframed ${results.size} clips, $faces checks saw a face")
                if (draftId != draft) return@launch
                if (results.isEmpty()) {
                    message = if (turned > 0) "Undo the rotation first, then reframe"
                    else "Already the right shape, so nothing to reframe"
                } else {
                    edit { p -> p.copy(ratio = ratio, clips = p.clips.map { results[it.id] ?: it }) }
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

    fun export() {
        if (exporting || project.clips.isEmpty()) return
        exporting = true
        progress = 0
        exporter.start(
            project,
            onDone = {
                finish(null)
                exported = it
            },
            onFailed = { finish("Export failed. $it") },
        )
        poll = viewModelScope.launch {
            while (exporting) {
                progress = exporter.progress()
                delay(300)
            }
        }
    }

    fun cancelExport() {
        exporter.cancel()
        finish("Export cancelled")
    }

    private fun finish(text: String?) {
        exporting = false
        poll?.cancel()
        message = text
    }

    override fun onCleared() {
        stopRecording()
        exporter.cancel()
    }
}
