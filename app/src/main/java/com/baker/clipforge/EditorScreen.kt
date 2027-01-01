@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.baker.clipforge

import android.Manifest
import androidx.compose.material.icons.rounded.PictureInPicture
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.ScrollState
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.SwapHoriz
import kotlin.math.roundToInt
import androidx.compose.material.icons.rounded.AspectRatio
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.saveable.rememberSaveable
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FilterVintage
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MovieFilter
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Panel { NONE, TRIM, SPEED, CLIP_VOLUME, FILTER, ADJUST, SOUND, RATIO, EFFECTS, TRANSITION, ZOOM, VOICE_FX, GRADE, BEATS, AI }

@Composable
fun EditorScreen(vm: EditorViewModel) {
    val context = LocalContext.current
    val project = vm.project
    val preview = rememberPreview(project)
    var panel by remember { mutableStateOf(Panel.NONE) }
    var captioning by remember { mutableStateOf(false) }
    var greenScreening by remember { mutableStateOf(false) }
    var autoEditing by remember { mutableStateOf(false) }
    // Set when the export is left to run while editing carries on.
    var exportHidden by remember { mutableStateOf(false) }
    var showingQueue by remember { mutableStateOf(false) }
    var confirmReframe by remember { mutableStateOf(false) }
    var editingText by remember { mutableStateOf<TextItem?>(null) }
    var editingStickerId by remember { mutableStateOf<Long?>(null) }
    var editingPipId by remember { mutableStateOf<Long?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    val pickVideos = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { if (it.isNotEmpty()) vm.addClips(it) }
    val pickMusic = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.setMusic(uri)
    }
    val pickSticker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.addSticker(uri, preview.positionMs)
    }
    fun addSticker() = pickSticker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    val pickSoundVideo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.setSoundFromVideo(uri)
    }
    val pickReplacement = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.replaceSelected(uri)
    }
    val pickPip = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) vm.addPip(uri, preview.positionMs)
    }
    fun addVideos() = pickVideos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))

    fun record() {
        preview.video.pause()
        if (preview.positionMs >= project.durationMs - MIN_CLIP_MS) preview.seek(0)
        if (vm.startRecording(preview.positionMs)) {
            preview.recording = true
            // Silence playback so the microphone only picks up the voice.
            preview.applyClip()
            preview.syncVoice(force = true)
            preview.video.play()
        }
    }
    fun stopRecording() {
        if (!preview.recording) return
        preview.video.pause()
        preview.recording = false
        preview.applyClip()
        vm.stopRecording()
    }
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) record() else vm.message = "Microphone permission is needed for voiceover"
    }
    if (vm.recording) {
        // Stop at the end of the video, or if the app goes to the background.
        LaunchedEffect(Unit) {
            val lifecycleStillActive = { lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
            while (preview.video.playbackState != Player.STATE_ENDED && lifecycleStillActive()) delay(100)
            stopRecording()
        }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Recording voiceover") },
            text = { Clock(preview, project.durationMs) },
            confirmButton = { TextButton({ stopRecording() }) { Text("Stop") } },
        )
    }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(vm.message) {
        val message = vm.message ?: return@LaunchedEffect
        vm.message = null
        val undoable = "ndo to compare" in message || message.endsWith("or undo.") ||
            message.endsWith(" is on all clips") || message.endsWith(" is on every cut")
        if (!undoable || vm.project.clips.isEmpty()) {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            return@LaunchedEffect
        }
        val after = vm.project
        // Not in this effect, which restarts as soon as the message is taken.
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val text = message.substringBefore(". Undo to compare").substringBefore(". Fine-tune")
            val result = snackbar.showSnackbar(text, "Undo", duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed && vm.project === after) vm.undo()
        }
    }

    fun deleteClip() {
        vm.deleteSelected()
        val after = vm.project
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar("Clip deleted", "Undo", duration = SnackbarDuration.Short)
            // Only if nothing else has changed since, so it can't undo the wrong thing.
            if (result == SnackbarResult.ActionPerformed && vm.project === after) vm.undo()
        }
    }
    var choosingExport by remember { mutableStateOf(false) }
    var group by rememberSaveable { mutableStateOf<ToolGroup?>(null) }
    // Coming back from a clip's own tools starts at the first row again.
    LaunchedEffect(vm.selectedId) { if (vm.selectedId != null) group = null }
    val haptics = LocalHapticFeedback.current
    fun split() {
        preview.video.pause()
        val before = project.clips.size
        vm.split(preview.positionMs)
        if (vm.project.clips.size > before) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    val clip = vm.selected
    if (clip == null && panel in listOf(Panel.TRIM, Panel.SPEED, Panel.CLIP_VOLUME, Panel.EFFECTS, Panel.TRANSITION, Panel.ZOOM, Panel.VOICE_FX)) panel = Panel.NONE
    BackHandler {
        when {
            panel != Panel.NONE -> panel = Panel.NONE
            clip != null -> vm.selectedId = null
            group != null -> group = null
            else -> vm.closeDraft()
        }
    }
    val view = LocalView.current
    DisposableEffect(vm.exporting, vm.stabilizing != null, vm.working != null) {
        view.keepScreenOn = vm.exporting || vm.stabilizing != null || vm.working != null
        onDispose { view.keepScreenOn = false }
    }

    fun toggle(p: Panel) { panel = if (panel == p) Panel.NONE else p }
    fun newText() {
        preview.video.pause()
        editingText = TextItem(vm.newId(), "", 0xFFFFFFFF.toInt(), 0.08f, startMs = preview.positionMs)
    }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        if (project.clips.isEmpty()) {
            EmptyState(vm.undoCount > 0, { vm.undo() }, { addVideos() }, { vm.closeDraft() })
            return@Column
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(Raised)
                    .clickable { preview.video.pause(); vm.closeDraft() },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Close, "Back to drafts", Modifier.size(20.dp)) }
            Spacer(Modifier.weight(1f))
            if (vm.exporting && exportHidden) {
                TextButton({ showingQueue = true }) {
                    val waiting = vm.jobs.count { it.state == JobState.QUEUED }
                    Text("Exporting ${vm.progress}%" + if (waiting > 0) " · $waiting waiting" else "")
                }
            }
            GradientButton("Export") { preview.video.pause(); choosingExport = true }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
        PreviewPane(
            preview, project,
            onMoveText = { moved -> vm.edit { p -> p.copy(texts = p.texts.map { if (it.id == moved.id) moved else it }) } },
            onTapText = { preview.video.pause(); editingText = it },
            onTapVideo = { preview.toggle() },
            onMoveSticker = { moved -> vm.edit { p -> p.copy(stickers = p.stickers.map { if (it.id == moved.id) moved else it }) } },
            onTapSticker = { preview.video.pause(); editingStickerId = it.id },
            onMovePip = { moved -> vm.edit { p -> p.copy(pips = p.pips.map { if (it.id == moved.id) moved else it }) } },
            onTapPip = { preview.video.pause(); editingPipId = it.id },
            onTapCaption = { preview.video.pause(); captioning = true },
            modifier = Modifier.fillMaxSize(),
        )
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }

        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
            Clock(preview, project.durationMs, Modifier.align(Alignment.CenterStart))
            Box(
                Modifier.align(Alignment.Center).size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer)
                    .clickable { preview.toggle() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (preview.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play or pause",
                    Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Row(Modifier.align(Alignment.CenterEnd)) {
                val small = Modifier.size(40.dp)
                IconButton({ vm.undo() }, small, enabled = vm.undoCount > 0) { Icon(Icons.AutoMirrored.Rounded.Undo, "Undo") }
                IconButton({ vm.redo() }, small, enabled = vm.redoCount > 0) { Icon(Icons.AutoMirrored.Rounded.Redo, "Redo") }
                IconButton({ addVideos() }, small) { Icon(Icons.Rounded.Add, "Add clips") }
            }
        }

        Timeline(
            preview, project, vm.selectedId,
            onSelect = { id ->
                vm.selectedId = id
                // Bring the playhead onto the clip so edits to it are visible.
                val i = project.clips.indexOfFirst { it.id == id }
                if (i >= 0) {
                    val from = project.offsetOf(i)
                    if (preview.positionMs < from || preview.positionMs >= from + project.clips[i].outputMs) {
                        preview.video.pause()
                        preview.seek(from)
                        preview.applyClip()
                    }
                }
            },
            onText = { preview.video.pause(); editingText = it },
            onSticker = { preview.video.pause(); editingStickerId = it.id },
            onPip = { preview.video.pause(); editingPipId = it.id },
            onCaption = {
                preview.video.pause()
                preview.seek(it.startMs)
                captioning = true
            },
            onTransition = { id ->
                preview.video.pause()
                vm.selectedId = id
                panel = Panel.TRANSITION
            },
        )

        if (panel != Panel.NONE) PanelSheet(
            panel.title, { panel = Panel.NONE },
            action = { if (panel == Panel.GRADE) CompareButton(preview) },
        ) {
            when (panel) {
                Panel.TRIM -> if (clip != null) TrimPanel(clip) { start, end ->
                    vm.updateSelected { it.copy(startMs = start, endMs = end) }
                }
                Panel.SPEED -> if (clip != null) Column {
                    Chips(listOf(0.5f, 0.75f, 1f, 1.5f, 2f, 3f), { "${it}x" }, clip.speed) { s ->
                        vm.updateSelected { it.copy(speed = s) }
                    }
                    var speed by remember(clip.id, clip.speed) { mutableFloatStateOf(clip.speed) }
                    SliderRow("Custom", "${"%.2f".format(speed)}x") {
                        AppSlider(
                            speed, { speed = (it * 20).roundToInt() / 20f },
                            valueRange = 0.25f..4f,
                            onValueChangeFinished = { vm.updateSelected { it.copy(speed = speed) } },
                        )
                    }
                }
                Panel.CLIP_VOLUME -> if (clip != null) VolumeSlider("This clip", clip.volume) { v ->
                    vm.updateSelected { it.copy(volume = v) }
                }
                Panel.FILTER -> FilterStrip(clip ?: project.clips.firstOrNull(), project.filter) { f ->
                    vm.edit { it.copy(filter = f) }
                }
                Panel.RATIO -> Chips(Ratio.entries, { it.label }, project.ratio.takeIf { !project.export.custom }) { r ->
                    vm.edit { it.copy(ratio = r, export = it.export.copy(width = 0, height = 0)) }
                }
                Panel.GRADE -> GradePanel(vm)
                Panel.BEATS -> BeatsPanel(vm) { pickMusic.launch(arrayOf("audio/*")) }
                Panel.EFFECTS -> if (clip != null) Column {
                    Chips(VideoFx.entries, { it.label }, clip.fx) { fx -> vm.updateSelected { it.copy(fx = fx) } }
                    TextButton({
                        vm.edit { p -> p.copy(clips = p.clips.map { it.copy(fx = clip.fx) }) }
                        vm.message = "${clip.fx.label} is on all clips"
                    }) {
                        Text("Apply to all clips")
                    }
                }
                Panel.TRANSITION -> if (clip != null) Column {
                    if (project.clips.firstOrNull()?.id == clip.id) {
                        Text("The first clip has no cut before it. Pick a later clip.", color = Muted)
                    } else {
                        Chips(Transition.entries, { it.label }, clip.transition) { t ->
                            vm.updateSelected { it.copy(transition = t) }
                            // Play across the cut to show it.
                            val from = project.offsetOf(project.clips.indexOfFirst { it.id == clip.id })
                            preview.seek(from - 700)
                            preview.video.play()
                        }
                        TextButton({
                            vm.edit { p -> p.copy(clips = p.clips.map { it.copy(transition = clip.transition) }) }
                            vm.message = "${clip.transition.label} is on every cut"
                        }) { Text("Apply to all cuts") }
                    }
                }
                Panel.ZOOM -> if (clip != null) ZoomPanel(clip) { z, x, y ->
                    vm.updateSelected { it.copy(zoom = z, panX = x, panY = y) }
                }
                Panel.VOICE_FX -> if (clip != null) Column {
                    Chips(VoiceFx.entries, { it.label }, clip.voiceFx) { v ->
                        vm.updateSelected { it.copy(voiceFx = v) }
                        // Play the clip so the change can be heard.
                        preview.seek(project.offsetOf(project.clips.indexOfFirst { it.id == clip.id }))
                        preview.video.play()
                    }
                    Text("Changes this clip's own sound.", color = Muted)
                }
                Panel.ADJUST -> Column {
                    AdjustSlider("Brightness", project.brightness, 0.5f) { v -> vm.edit { it.copy(brightness = v) } }
                    AdjustSlider("Contrast", project.contrast, 0.5f) { v -> vm.edit { it.copy(contrast = v) } }
                    AdjustSlider("Saturation", project.saturation, 60f) { v -> vm.edit { it.copy(saturation = v) } }
                    TextButton({ vm.edit { it.copy(brightness = 0f, contrast = 0f, saturation = 0f) } }) { Text("Reset") }
                }
                Panel.SOUND -> Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Original sound", Modifier.weight(1f))
                        Switch(!project.originalMuted, { on -> vm.edit { it.copy(originalMuted = !on) } })
                    }
                    TextButton({
                        pickSoundVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    }) { Text("Use the sound from a video") }
                    if (project.music != null) {
                        VolumeSlider("Music", project.musicVolume) { v -> vm.edit { it.copy(musicVolume = v) } }
                        SongStart(project.music, project.musicStartMs) { ms -> vm.edit { it.copy(musicStartMs = ms) } }
                        Row {
                            TextButton({ pickMusic.launch(arrayOf("audio/*")) }) { Text("Change music") }
                            TextButton({ vm.edit { it.copy(music = null) } }) { Text("Remove music") }
                        }
                    }
                    if (project.voices.isNotEmpty()) {
                        TextButton({ vm.edit { it.copy(voices = emptyList()) } }) { Text("Remove voiceover") }
                    }
                }
                // A grid, so that every tool is in view at once.
                Panel.AI -> Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AiTile(Icons.Rounded.ClosedCaption, "Auto captions", "Speech to subtitles") {
                            panel = Panel.NONE
                            preview.video.pause()
                            captioning = true
                        }
                        AiTile(Icons.Rounded.Translate, "Arabic to English", "Captions · 190 MB once") {
                            panel = Panel.NONE
                            preview.video.pause()
                            // The larger model, as the small one is much weaker at Arabic.
                            vm.generateCaptions(SpeechLanguage.ARABIC, SpeechModel.BETTER, translate = true)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AiTile(Icons.Rounded.Wallpaper, "Change background", "No green screen") {
                            var end = 0L
                            val under = project.clips.firstOrNull { end += it.outputMs; preview.positionMs < end }
                            vm.selectedId = (under ?: project.clips.lastOrNull())?.id
                            panel = Panel.NONE
                            preview.video.pause()
                            greenScreening = true
                        }
                        AiTile(Icons.Rounded.RecordVoiceOver, "Clean up speech", "Cuts ums and repeats") {
                            panel = Panel.NONE
                            preview.video.pause()
                            vm.cleanSpeech()
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AiTile(Icons.Rounded.AutoFixHigh, "Auto colour", "Light and colour") {
                            preview.video.pause()
                            vm.autoColor()
                        }
                        AiTile(Icons.Rounded.Face, "Smart reframe", "Follows the subject") {
                            panel = Panel.NONE
                            preview.video.pause()
                            confirmReframe = true
                        }
                    }
                    Text("Cut pauses", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
                    ChoiceRow {
                        listOf("Long ones" to 900L, "Normal" to 550L, "Tight" to 320L).forEach { (name, ms) ->
                            Pill(name, false) {
                                panel = Panel.NONE
                                preview.video.pause()
                                vm.removePauses(ms)
                            }
                        }
                    }
                }
                Panel.NONE -> Unit
            }
        }

        // A different toolbar while a clip is selected.
        // Hidden while a panel is open, which gives the video that room back.
        if (panel == Panel.NONE) key(clip != null, group) {
            val tools = rememberScrollState()
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            // Stays put, so there is always a way back however far the tools are scrolled.
            if (clip != null) Tool(Icons.Rounded.KeyboardArrowDown, "Done") { vm.selectedId = null }
            else if (group != null) Tool(Icons.AutoMirrored.Rounded.ArrowBack, "Back") { group = null }
            Row(Modifier.weight(1f).scrollFade(tools).horizontalScroll(tools)) {
                if (clip == null) {
                    // Everyday tools stay in the first row; the rest are one tap further, by what they change.
                    when (group) {
                        null -> {
                            Tool(Icons.Rounded.ContentCut, "Split") { split() }
                            Tool(Icons.Rounded.MovieFilter, "Auto edit") { preview.video.pause(); autoEditing = true }
                            Tool(Icons.Rounded.AutoFixHigh, "AI", panel == Panel.AI) { toggle(Panel.AI) }
                            Tool(Icons.Rounded.TextFields, "Text") { newText() }
                            Tool(Icons.Rounded.ClosedCaption, "Captions", project.captions.isNotEmpty()) {
                                preview.video.pause()
                                captioning = true
                            }
                            Tool(
                                Icons.Rounded.MusicNote, "Audio",
                                project.music != null || project.voices.isNotEmpty() || project.originalMuted,
                            ) { group = ToolGroup.AUDIO }
                            Tool(
                                Icons.Rounded.FilterVintage, "Look",
                                project.filter != Filter.NONE || !project.grade.isNeutral || project.enhance || project.fades,
                            ) { group = ToolGroup.LOOK }
                            Tool(
                                Icons.Rounded.AddPhotoAlternate, "Overlay",
                                project.stickers.isNotEmpty() || project.pips.isNotEmpty(),
                            ) { group = ToolGroup.OVERLAY }
                            Tool(Icons.Rounded.AspectRatio, "Frame") { group = ToolGroup.FRAME }
                        }
                        ToolGroup.AUDIO -> {
                            Tool(Icons.Rounded.MusicNote, "Music", project.music != null) {
                                if (project.music == null) pickMusic.launch(arrayOf("audio/*")) else toggle(Panel.SOUND)
                            }
                            Tool(Icons.AutoMirrored.Rounded.VolumeUp, "Sound", panel == Panel.SOUND) { toggle(Panel.SOUND) }
                            Tool(Icons.Rounded.Mic, "Voiceover") { askMicrophone.launch(Manifest.permission.RECORD_AUDIO) }
                            Tool(Icons.Rounded.GraphicEq, "Beats", panel == Panel.BEATS) { toggle(Panel.BEATS) }
                        }
                        ToolGroup.LOOK -> {
                            Tool(Icons.Rounded.FilterVintage, "Filters", panel == Panel.FILTER) { toggle(Panel.FILTER) }
                            Tool(Icons.Rounded.AutoAwesome, "Effects") {
                                var end = 0L
                                val under = project.clips.firstOrNull { end += it.outputMs; preview.positionMs < end }
                                vm.selectedId = (under ?: project.clips.lastOrNull())?.id
                                panel = Panel.EFFECTS
                            }
                            Tool(Icons.Rounded.Palette, "Grade", !project.grade.isNeutral) { toggle(Panel.GRADE) }
                            Tool(Icons.Rounded.Tune, "Adjust", panel == Panel.ADJUST) { toggle(Panel.ADJUST) }
                            Tool(Icons.Rounded.Hd, "Enhance", project.enhance) {
                                // Turning it on also selects 1080p; the export sheet can still change that.
                                vm.edit {
                                    val side = if (it.enhance) it.export.shortSide else maxOf(it.export.shortSide, 1080)
                                    it.copy(enhance = !it.enhance, export = it.export.copy(shortSide = side))
                                }
                            }
                            Tool(Icons.Rounded.Gradient, "Fades", project.fades) { vm.edit { it.copy(fades = !it.fades) } }
                        }
                        ToolGroup.OVERLAY -> {
                            Tool(Icons.Rounded.AddPhotoAlternate, "Sticker") { addSticker() }
                            Tool(Icons.Rounded.PictureInPicture, "PiP") {
                                preview.video.pause()
                                pickPip.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                            }
                        }
                        ToolGroup.FRAME -> {
                            Tool(Icons.Rounded.AspectRatio, "Ratio", panel == Panel.RATIO) { toggle(Panel.RATIO) }
                            Tool(Icons.Rounded.Face, "Reframe") { preview.video.pause(); confirmReframe = true }
                        }
                    }
                } else {
                    Tool(Icons.Rounded.ContentCut, "Split") { split() }
                    Tool(Icons.Rounded.Crop, "Trim", panel == Panel.TRIM) { toggle(Panel.TRIM) }
                    Tool(Icons.Rounded.Speed, "Speed", panel == Panel.SPEED) { toggle(Panel.SPEED) }
                    Tool(Icons.Rounded.Delete, "Delete") { deleteClip() }
                    Tool(Icons.Rounded.ContentCopy, "Duplicate") { vm.duplicateSelected() }
                    Tool(Icons.Rounded.Animation, "Transition", panel == Panel.TRANSITION) { toggle(Panel.TRANSITION) }
                    Tool(Icons.Rounded.ZoomIn, "Zoom", panel == Panel.ZOOM) { toggle(Panel.ZOOM) }
                    Tool(Icons.Rounded.RecordVoiceOver, "Voice FX", panel == Panel.VOICE_FX) { toggle(Panel.VOICE_FX) }
                    Tool(Icons.AutoMirrored.Rounded.VolumeUp, "Volume", panel == Panel.CLIP_VOLUME) { toggle(Panel.CLIP_VOLUME) }
                    Tool(Icons.Rounded.AutoAwesome, "Effects", panel == Panel.EFFECTS) { toggle(Panel.EFFECTS) }
                    Tool(Icons.Rounded.AcUnit, "Freeze") { preview.video.pause(); vm.freeze(preview.positionMs) }
                    Tool(Icons.Rounded.Face, "Reframe") { preview.video.pause(); vm.reframe(clip.id) }
                    Tool(Icons.Rounded.Wallpaper, "Background", clip.original != null) {
                        preview.video.pause()
                        greenScreening = true
                    }
                    Tool(Icons.Rounded.AspectRatio, "Fill", clip.fill) { vm.updateSelected { it.copy(fill = !it.fill) } }
                    Tool(Icons.Rounded.RotateRight, "Rotate") { vm.updateSelected { it.copy(turns = (it.turns + 1) % 4) } }
                    Tool(Icons.Rounded.Flip, "Mirror") { vm.updateSelected { it.copy(mirrored = !it.mirrored) } }
                    Tool(Icons.Rounded.Vibration, "Stabilize") { preview.video.pause(); vm.stabilizeSelected() }
                    Tool(Icons.Rounded.SwapHoriz, "Replace") {
                        pickReplacement.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    }
                    Tool(Icons.AutoMirrored.Rounded.ArrowBack, "Move left", enabled = project.clips.firstOrNull() != clip) { vm.move(-1) }
                    Tool(Icons.AutoMirrored.Rounded.ArrowForward, "Move right", enabled = project.clips.lastOrNull() != clip) { vm.move(1) }
                }
            }
            }
        }
    }


    project.stickers.find { it.id == editingStickerId }?.let { sticker ->
        StickerSheet(
            sticker, project.durationMs,
            onDismiss = { editingStickerId = null },
            onSave = { saved ->
                vm.edit { p -> p.copy(stickers = p.stickers.map { if (it.id == saved.id) saved else it }) }
                editingStickerId = null
            },
            onDelete = {
                vm.edit { p -> p.copy(stickers = p.stickers.filterNot { it.id == sticker.id }) }
                editingStickerId = null
            },
        )
    }

    project.pips.find { it.id == editingPipId }?.let { pip ->
        fun update(change: (Pip) -> Pip) =
            vm.edit { p -> p.copy(pips = p.pips.map { if (it.id == pip.id) change(it) else it }) }
        ModalBottomSheet({ editingPipId = null }) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
                Text("Picture in picture", style = MaterialTheme.typography.titleLarge)
                Text("Drag it on the video to move it.", color = Muted)
                AdjustSize(pip.size) { s -> update { it.copy(size = s) } }
                if (pip.hasSound) VolumeSlider("Its sound", pip.volume) { v -> update { it.copy(volume = v) } }
                TextButton({
                    vm.edit { p -> p.copy(pips = p.pips.filterNot { it.id == pip.id }) }
                    editingPipId = null
                }) { Text("Remove") }
            }
        }
    }

    if (choosingExport) ExportSheet(vm, { choosingExport = false }) {
        // A second export joins the queue without interrupting.
        if (!vm.exporting) exportHidden = false
        vm.export()
    }
    if (showingQueue) ModalBottomSheet({ showingQueue = false }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) { QueueList(vm) }
    }
    if (autoEditing) AutoEditSheet(
        vm, { pickMusic.launch(arrayOf("audio/*")) }, { autoEditing = false }, { vm.autoEdit(it) }
    )
    if (greenScreening && clip != null) GreenScreenSheet(vm, clip) { greenScreening = false }

    vm.stabilizing?.let { percent ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Stabilizing $percent%") },
            text = { Progress("stabilize", percent) },
            confirmButton = { TextButton({ vm.cancelStabilizing() }) { Text("Cancel") } },
        )
    }

    if (captioning) CaptionSheet(vm, { captioning = false }) { preview.seek(it) }

    if (confirmReframe) {
        AlertDialog(
            onDismissRequest = { confirmReframe = false },
            title = { Text("Smart reframe") },
            text = {
                Text(
                    "Crops every clip to ${if (project.ratio == Ratio.WIDE) Ratio.TALL.label else project.ratio.label}, " +
                        "keeping faces or movement in the middle. You can undo it. To do one clip, tap it first."
                )
            },
            confirmButton = { TextButton({ confirmReframe = false; vm.reframe(null) }) { Text("Reframe") } },
            dismissButton = { TextButton({ confirmReframe = false }) { Text("Cancel") } },
        )
    }

    vm.working?.let { (stage, percent) ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("$stage $percent%") },
            text = { Progress(stage, percent) },
            confirmButton = { TextButton({ vm.cancelWork() }) { Text("Cancel") } },
        )
    }

    if (vm.speaking) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Reading your text") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
    }

    if (vm.freezing) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Freezing frame") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
    }

    if (vm.importing) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Adding clips") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
    }

    vm.exported?.let { uri ->
        AlertDialog(
            onDismissRequest = { vm.exported = null },
            title = { Text("Video saved") },
            text = { Text("It is in your gallery, under Movies/ClipForge.") },
            confirmButton = {
                TextButton({
                    val send = Intent(Intent.ACTION_SEND).setType("video/mp4")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, "Share video"))
                    vm.exported = null
                }) { Text("Share") }
            },
            dismissButton = {
                Row {
                    TextButton({ vm.exported = null }) { Text("Done") }
                    TextButton({ watch(context, uri); vm.exported = null }) { Text("Watch") }
                }
            },
        )
    }

    editingText?.let { item ->
        TextDialog(
            item, project.durationMs,
            spoken = project.voices.any { it.textId == item.id },
            onDismiss = { editingText = null },
            onSave = { saved, aloud ->
                val take = project.voices.find { it.textId == saved.id }
                val old = project.texts.find { it.id == saved.id }
                vm.edit { p ->
                    p.copy(
                        texts = p.texts.filterNot { it.id == saved.id } + saved,
                        voices = if (aloud) p.voices else p.voices.filterNot { it.textId == saved.id },
                    )
                }
                // Only read again when the words or their start time changed.
                if (aloud && (take == null || old?.text != saved.text || take.startMs != saved.startMs)) vm.speak(saved)
                editingText = null
            },
            onDelete = {
                vm.edit { p ->
                    p.copy(
                        texts = p.texts.filterNot { it.id == item.id },
                        voices = p.voices.filterNot { it.textId == item.id },
                    )
                }
                editingText = null
            },
        )
    }

    if (vm.exporting && !exportHidden) {
        val running = vm.jobs.find { it.state == JobState.RUNNING }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Exporting ${vm.progress}%") },
            text = { Progress(running?.id, vm.progress) },
            confirmButton = { TextButton({ exportHidden = true }) { Text("Keep editing") } },
            dismissButton = { TextButton({ running?.let { vm.cancelExport(it.id) } }) { Text("Cancel") } },
        )
    }
}

private enum class ToolGroup { AUDIO, LOOK, OVERLAY, FRAME }

/** A progress bar that says how long is left, once there is enough to judge by. [stage] restarts the estimate. */
@Composable
private fun Progress(stage: Any?, percent: Int) {
    val began = remember(stage) { SystemClock.elapsedRealtime() }
    val from = remember(stage) { percent }
    Column {
        LinearProgressIndicator(progress = { percent / 100f }, Modifier.fillMaxWidth())
        val spent = SystemClock.elapsedRealtime() - began
        val done = percent - from
        if (spent > 4000 && done >= 4 && percent < 100) {
            val left = spent * (100 - percent) / done / 1000
            Text(
                if (left >= 90) "About ${(left + 30) / 60} min left" else "About ${(left / 5 + 1) * 5} s left",
                Modifier.padding(top = 8.dp), color = Muted, style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

private val Panel.title: String
    get() = when (this) {
        Panel.TRIM -> "Trim"
        Panel.SPEED -> "Speed"
        Panel.CLIP_VOLUME -> "Clip volume"
        Panel.FILTER -> "Filters"
        Panel.ADJUST -> "Adjust"
        Panel.RATIO -> "Video shape"
        Panel.EFFECTS -> "Effects"
        Panel.TRANSITION -> "Transition into this clip"
        Panel.ZOOM -> "Zoom and reframe"
        Panel.VOICE_FX -> "Voice changer"
        Panel.SOUND -> "Sound"
        Panel.GRADE -> "Colour grading"
        Panel.BEATS -> "Beat sync"
        Panel.AI -> "AI tools"
        Panel.NONE -> ""
    }

@Composable
private fun ColumnScope.EmptyState(canUndo: Boolean, onUndo: () -> Unit, onAdd: () -> Unit, onBack: () -> Unit) {
    Column(
        Modifier.weight(1f).fillMaxWidth(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.VideoLibrary, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        Text("ClipForge", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineMedium)
        Text("Pick one or more videos to start", Modifier.padding(8.dp), color = Muted)
        Button(onAdd, Modifier.padding(top = 16.dp)) { Text("Add videos") }
        if (canUndo) TextButton(onUndo) { Text("Undo") }
        TextButton(onBack) { Text("Back to drafts") }
    }
}

@Composable
private fun PanelSheet(
    title: String, onClose: () -> Unit, action: @Composable () -> Unit = {}, content: @Composable () -> Unit,
) {
    Surface(
        Modifier.fillMaxWidth(),
        color = Sheet,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                action()
                IconButton(onClose) { Icon(Icons.Rounded.Check, "Close panel") }
            }
            content()
        }
    }
}

@Composable
private fun ZoomPanel(clip: Clip, onSet: (Float, Float, Float) -> Unit) = key(clip.id, clip.zoom, clip.panX, clip.panY) {
    var zoom by remember { mutableFloatStateOf(clip.zoom) }
    var x by remember { mutableFloatStateOf(clip.panX) }
    var y by remember { mutableFloatStateOf(clip.panY) }
    fun save() = onSet(zoom, x, y)
    Column {
        SliderRow("Zoom", "${"%.1f".format(zoom)}x") { AppSlider(zoom, { zoom = it }, 1f..3f, ::save) }
        if (zoom > 1f) {
            SliderRow("Sideways", "${(x * 100).toInt()}") { AppSlider(x, { x = it }, -1f..1f, ::save) }
            SliderRow("Up / down", "${(y * 100).toInt()}") { AppSlider(y, { y = it }, -1f..1f, ::save) }
        }
        TextButton({ onSet(1f, 0f, 0f) }) { Text("Reset") }
    }
}

@Composable
private fun TrimPanel(clip: Clip, onTrim: (Long, Long) -> Unit) = key(clip.id, clip.startMs, clip.endMs) {
    var range by remember { mutableStateOf(clip.startMs.toFloat()..clip.endMs.toFloat()) }
    Column {
        Text("Keep ${time(range.start.toLong())} to ${time(range.endInclusive.toLong())}")
        AppRangeSlider(
            value = range,
            onValueChange = { range = it },
            valueRange = 0f..clip.sourceMs.toFloat(),
            onValueChangeFinished = {
                val start = range.start.toLong().coerceAtMost(clip.sourceMs - MIN_CLIP_MS)
                val end = range.endInclusive.toLong().coerceIn(start + MIN_CLIP_MS, clip.sourceMs)
                onTrim(start, end)
            },
        )
    }
}

@Composable
private fun VolumeSlider(label: String, value: Float, onSet: (Float) -> Unit) {
    var volume by remember(value) { mutableFloatStateOf(value) }
    SliderRow(label, "${(volume * 100).toInt()}%") {
        AppSlider(volume, { volume = it }, onValueChangeFinished = { onSet(volume) })
    }
}

@Composable
private fun AdjustSlider(label: String, value: Float, limit: Float, onSet: (Float) -> Unit) {
    var current by remember(value) { mutableFloatStateOf(value) }
    SliderRow(label, "${(current / limit * 100).toInt()}") {
        AppSlider(current, { current = it }, valueRange = -limit..limit, onValueChangeFinished = { onSet(current) })
    }
}

@Composable
private fun SongStart(song: Uri, startMs: Long, onSet: (Long) -> Unit) {
    val context = LocalContext.current
    val length by produceState(0L, song) {
        value = withContext(Dispatchers.IO) { songLength(context, song) }
    }
    if (length <= 1000) return
    var start by remember(startMs, song) { mutableFloatStateOf(startMs.toFloat()) }
    SliderRow("Song from", time(start.toLong())) {
        AppSlider(
            start, { start = it },
            valueRange = 0f..(length - 1000).toFloat(),
            onValueChangeFinished = { onSet(start.toLong()) },
        )
    }
}

private fun songLength(context: Context, uri: Uri): Long {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(context, uri)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
    } catch (e: Exception) {
        0
    } finally {
        r.release()
    }
}

@Composable
private fun StickerSheet(
    item: Sticker,
    durationMs: Long,
    onDismiss: () -> Unit,
    onSave: (Sticker) -> Unit,
    onDelete: () -> Unit,
) {
    var size by remember { mutableFloatStateOf(item.size) }
    val total = durationMs.coerceAtLeast(1).toFloat()
    var range by remember {
        mutableStateOf(item.startMs.toFloat().coerceIn(0f, total)..item.endMs.toFloat().coerceIn(0f, total))
    }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onDelete) { Text("Delete") }
                Spacer(Modifier.weight(1f))
                Button({
                    onSave(item.copy(
                        size = size, startMs = range.start.toLong(),
                        endMs = if (range.endInclusive >= total) Long.MAX_VALUE else range.endInclusive.toLong(),
                    ))
                }) { Text("Done") }
            }
            Text("Size")
            AppSlider(size, { size = it }, valueRange = 0.1f..1f)
            Text("Visible ${time(range.start.toLong())} to ${time(range.endInclusive.toLong())}")
            AppRangeSlider(range, { range = it }, valueRange = 0f..total)
        }
    }
}

@Composable
private fun AdjustSize(value: Float, onSet: (Float) -> Unit) {
    var size by remember(value) { mutableFloatStateOf(value) }
    Text("Size")
    AppSlider(size, { size = it }, valueRange = 0.2f..1f, onValueChangeFinished = { onSet(size) })
}

@Composable
private fun Tool(
    icon: ImageVector,
    label: String,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tint = when {
        !enabled -> Color(0xFF55555E)
        active -> Accent
        else -> MaterialTheme.colorScheme.onSurface
    }
    Column(
        Modifier.clip(RoundedCornerShape(16.dp)).clickable(enabled = enabled, onClick = onClick)
            .widthIn(min = 68.dp).padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp))
                .background(if (active) Accent.copy(alpha = 0.18f) else Sheet),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(22.dp), tint = tint) }
        Text(label, Modifier.padding(top = 4.dp), color = tint, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

/** On its own so that the ticking time redraws only this. */
@Composable
private fun Clock(preview: PreviewState, durationMs: Long, modifier: Modifier = Modifier) {
    Row(modifier) {
        Text(time(preview.positionMs), style = MaterialTheme.typography.labelLarge)
        Text(" / ${time(durationMs)}", style = MaterialTheme.typography.labelLarge, color = Muted)
    }
}

@Composable
private fun RowScope.AiTile(icon: ImageVector, title: String, about: String, onClick: () -> Unit) {
    Row(
        Modifier.weight(1f).padding(vertical = 4.dp).clip(RoundedCornerShape(16.dp)).background(Raised)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = Accent)
        Column(Modifier.padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 2)
            Text(about, color = Muted, style = MaterialTheme.typography.labelSmall, maxLines = 2)
        }
    }
}

@Composable
private fun <T> Chips(options: List<T>, label: (T) -> String, selected: T?, onPick: (T) -> Unit) {
    ChoiceRow {
        options.forEach { Pill(label(it), it == selected) { onPick(it) } }
    }
}

@Composable
private fun TextDialog(
    item: TextItem,
    durationMs: Long,
    spoken: Boolean,
    onDismiss: () -> Unit,
    onSave: (TextItem, Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    var aloud by remember { mutableStateOf(spoken) }
    var text by remember { mutableStateOf(item.text) }
    var color by remember { mutableIntStateOf(item.color) }
    var size by remember { mutableFloatStateOf(item.size) }
    var boxed by remember { mutableStateOf(item.boxed) }
    var anim by remember { mutableStateOf(item.anim) }
    var font by remember { mutableStateOf(item.font) }
    val total = durationMs.coerceAtLeast(1).toFloat()
    var range by remember {
        mutableStateOf(item.startMs.toFloat().coerceIn(0f, total)..item.endMs.toFloat().coerceIn(0f, total))
    }
    val colors = listOf(0xFFFFFFFF, 0xFF000000, 0xFFFFD60A, 0xFFFF453A, 0xFF30D158, 0xFF0A84FF).map { it.toInt() }

    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val typing = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            if (item.text.isEmpty()) {
                // The field has to be on screen before it can take the keyboard.
                delay(300)
                typing.requestFocus()
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (item.text.isEmpty()) "Add text" else "Edit text",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                )
                if (item.text.isNotEmpty()) TextButton(onDelete) { Text("Delete") }
                Button(
                    {
                        onSave(item.copy(text = text.trim(), color = color, size = size, boxed = boxed, anim = anim, font = font,
                            startMs = range.start.toLong(), endMs = if (range.endInclusive >= total) Long.MAX_VALUE else range.endInclusive.toLong()), aloud)
                    },
                    enabled = text.isNotBlank(),
                ) { Text("Done") }
            }
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().focusRequester(typing), placeholder = { Text("Type text or emoji") })
            Row(Modifier.padding(vertical = 8.dp)) {
                colors.forEach {
                    Box(
                        Modifier.padding(end = 8.dp).size(32.dp).clip(CircleShape).background(Color(it))
                            .border(3.dp, if (it == color) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                            .clickable { color = it }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Background box", Modifier.weight(1f))
                Switch(boxed, { boxed = it })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Read aloud (text-to-speech)", Modifier.weight(1f))
                Switch(aloud, { aloud = it })
            }
            Text("Font")
            ChoiceRow {
                TextFont.entries.forEach {
                    Pill(it.label, font == it, FontFamily(it.typeface)) { font = it }
                }
            }
            Text("Animation")
            Chips(TextAnim.entries, { it.label }, anim) { anim = it }
            Text("Size")
            AppSlider(size, { size = it }, valueRange = 0.04f..0.2f)
            Text("Visible ${time(range.start.toLong())} to ${time(range.endInclusive.toLong())}")
            AppRangeSlider(range, { range = it }, valueRange = 0f..total)
        }
    }
}
