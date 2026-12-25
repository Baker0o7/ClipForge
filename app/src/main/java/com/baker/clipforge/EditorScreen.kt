@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.baker.clipforge

import android.Manifest
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class Panel { NONE, TRIM, SPEED, FILTER, VOLUME }

@Composable
fun EditorScreen(vm: EditorViewModel) {
    val context = LocalContext.current
    val project = vm.project
    val preview = rememberPreview(project)
    var panel by remember { mutableStateOf(Panel.NONE) }
    var editingText by remember { mutableStateOf<TextItem?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    val pickVideos = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { if (it.isNotEmpty()) vm.addClips(it) }
    val pickMusic = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.setMusic(uri)
    }
    fun addVideos() = pickVideos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))

    fun record() {
        preview.video.pause()
        if (preview.positionMs >= project.durationMs - MIN_CLIP_MS) preview.seek(0)
        if (vm.startRecording(preview.positionMs)) {
            preview.recording = true
            // Silence playback so the microphone only picks up the voice.
            preview.video.volume = 0f
            preview.music.volume = 0f
            preview.syncVoice(force = true)
            preview.video.play()
        }
    }
    fun stopRecording() {
        if (!preview.recording) return
        preview.video.pause()
        preview.recording = false
        preview.video.volume = if (project.originalMuted) 0f else 1f
        preview.music.volume = project.musicVolume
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
            text = { Text("${time(preview.positionMs)} / ${time(project.durationMs)}") },
            confirmButton = { TextButton({ stopRecording() }) { Text("Stop") } },
        )
    }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            vm.message = null
        }
    }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ vm.undo() }, enabled = vm.undoCount > 0) { Text("Undo") }
            TextButton({ preview.video.pause(); vm.newProject() }, enabled = project.clips.isNotEmpty()) { Text("New") }
            Spacer(Modifier.weight(1f))
            Button({ preview.video.pause(); vm.export() }, enabled = project.clips.isNotEmpty()) { Text("Export") }
        }

        if (project.clips.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                Button({ addVideos() }) { Text("+ New video") }
            }
            return@Column
        }

        PreviewPane(
            preview, project,
            onMoveText = { moved -> vm.edit { p -> p.copy(texts = p.texts.map { if (it.id == moved.id) moved else it }) } },
            onTapText = { editingText = it },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )

        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ preview.toggle() }) { Text(if (preview.playing) "Pause" else "Play") }
            Slider(
                value = preview.positionMs.toFloat(),
                onValueChange = { preview.video.pause(); preview.seek(it.toLong()) },
                valueRange = 0f..project.durationMs.coerceAtLeast(1).toFloat(),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            Text("${time(preview.positionMs)} / ${time(project.durationMs)}", style = MaterialTheme.typography.labelSmall)
        }

        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            items(project.clips, key = { it.id }) { clip ->
                ClipTile(clip, clip.id == vm.selectedId) {
                    vm.selectedId = clip.id
                    preview.seek(project.offsetOf(project.clips.indexOf(clip)))
                }
            }
            item { OutlinedButton({ addVideos() }, Modifier.height(56.dp)) { Text("+") } }
        }

        val clip = vm.selected
        when (panel) {
            Panel.TRIM -> if (clip != null) key(clip.id, clip.startMs, clip.endMs) {
                var range by remember { mutableStateOf(clip.startMs.toFloat()..clip.endMs.toFloat()) }
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text("Keep ${time(range.start.toLong())} to ${time(range.endInclusive.toLong())}")
                    RangeSlider(
                        value = range,
                        onValueChange = { range = it },
                        valueRange = 0f..clip.sourceMs.toFloat(),
                        onValueChangeFinished = {
                            val start = range.start.toLong().coerceAtMost(clip.sourceMs - MIN_CLIP_MS)
                            val end = range.endInclusive.toLong().coerceIn(start + MIN_CLIP_MS, clip.sourceMs)
                            vm.updateSelected { it.copy(startMs = start, endMs = end) }
                        },
                    )
                }
            }
            Panel.SPEED -> Chips(listOf(0.5f, 0.75f, 1f, 1.5f, 2f, 3f), { "${it}x" }, clip?.speed) { s ->
                vm.updateSelected { it.copy(speed = s) }
            }
            Panel.FILTER -> Chips(Filter.entries, { it.label }, project.filter) { f ->
                vm.edit { it.copy(filter = f) }
            }
            Panel.VOLUME -> Column(Modifier.padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Original sound", Modifier.weight(1f))
                    Switch(!project.originalMuted, { on -> vm.edit { it.copy(originalMuted = !on) } })
                }
                if (project.voices.isNotEmpty()) {
                    TextButton({ vm.edit { it.copy(voices = emptyList()) } }) { Text("Remove voiceover") }
                }
                if (project.music != null) {
                    var volume by remember(project.musicVolume) { mutableFloatStateOf(project.musicVolume) }
                    Text("Music")
                    Slider(volume, { volume = it }, onValueChangeFinished = { vm.edit { it.copy(musicVolume = volume) } })
                    TextButton({ vm.edit { it.copy(music = null) } }) { Text("Remove music") }
                }
            }
            Panel.NONE -> Unit
        }

        fun toggle(p: Panel) { panel = if (panel == p) Panel.NONE else p }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp)) {
            Tool("Split") { preview.video.pause(); vm.split(preview.positionMs) }
            Tool("Trim") { toggle(Panel.TRIM) }
            Tool("Speed") { toggle(Panel.SPEED) }
            Tool("Text") {
                preview.video.pause()
                editingText = TextItem(vm.newId(), "", 0xFFFFFFFF.toInt(), 0.08f)
            }
            Tool("Voiceover") { askMicrophone.launch(Manifest.permission.RECORD_AUDIO) }
            Tool(if (project.fades) "Fades ✓" else "Fades") { vm.edit { it.copy(fades = !it.fades) } }
            Tool("Duplicate") { vm.duplicateSelected() }
            Tool("Music") { pickMusic.launch(arrayOf("audio/*")) }
            Tool("Filters") { toggle(Panel.FILTER) }
            Tool("Volume") { toggle(Panel.VOLUME) }
            Tool("◀ Move") { vm.move(-1) }
            Tool("Move ▶") { vm.move(1) }
            Tool("Delete") { vm.deleteSelected() }
        }
    }

    editingText?.let { item ->
        TextDialog(
            item, project.durationMs,
            onDismiss = { editingText = null },
            onSave = { saved ->
                vm.edit { p -> p.copy(texts = p.texts.filterNot { it.id == saved.id } + saved) }
                editingText = null
            },
            onDelete = {
                vm.edit { p -> p.copy(texts = p.texts.filterNot { it.id == item.id }) }
                editingText = null
            },
        )
    }

    if (vm.exporting) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Exporting ${vm.progress}%") },
            text = { LinearProgressIndicator(progress = { vm.progress / 100f }, Modifier.fillMaxWidth()) },
            confirmButton = { TextButton({ vm.cancelExport() }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Tool(label: String, onClick: () -> Unit) = TextButton(onClick) { Text(label) }

@Composable
private fun <T> Chips(options: List<T>, label: (T) -> String, selected: T?, onPick: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        options.forEach {
            FilterChip(it == selected, { onPick(it) }, { Text(label(it)) }, Modifier.padding(end = 6.dp))
        }
    }
}

@Composable
private fun ClipTile(clip: Clip, selected: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val thumb by produceState<Bitmap?>(null, clip.uri, clip.startMs) {
        value = withContext(Dispatchers.IO) { thumbnail(context, clip.uri, clip.startMs) }
    }
    val width = (clip.outputMs / 100).toInt().coerceIn(56, 220).dp
    Box(
        Modifier.width(width).height(56.dp).background(Color.DarkGray)
            .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
            .clickable(onClick = onClick)
    ) {
        thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Text(time(clip.outputMs), Modifier.align(Alignment.BottomStart).padding(3.dp), style = MaterialTheme.typography.labelSmall)
    }
}

private fun thumbnail(context: android.content.Context, uri: Uri, atMs: Long): Bitmap? {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(context, uri)
        r.getScaledFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160)
    } catch (e: Exception) {
        null
    } finally {
        r.release()
    }
}

@Composable
private fun TextDialog(
    item: TextItem,
    durationMs: Long,
    onDismiss: () -> Unit,
    onSave: (TextItem) -> Unit,
    onDelete: () -> Unit,
) {
    var text by remember { mutableStateOf(item.text) }
    var color by remember { mutableIntStateOf(item.color) }
    var size by remember { mutableFloatStateOf(item.size) }
    val total = durationMs.coerceAtLeast(1).toFloat()
    var range by remember {
        mutableStateOf(item.startMs.toFloat().coerceIn(0f, total)..item.endMs.toFloat().coerceIn(0f, total))
    }
    val colors = listOf(0xFFFFFFFF, 0xFF000000, 0xFFFFD60A, 0xFFFF453A, 0xFF30D158, 0xFF0A84FF).map { it.toInt() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Text or emoji sticker") },
        text = {
            Column {
                OutlinedTextField(text, { text = it })
                Row(Modifier.padding(vertical = 8.dp)) {
                    colors.forEach {
                        Box(
                            Modifier.padding(end = 8.dp).size(32.dp).clip(CircleShape).background(Color(it))
                                .border(3.dp, if (it == color) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                                .clickable { color = it }
                        )
                    }
                }
                Text("Size")
                Slider(size, { size = it }, valueRange = 0.04f..0.2f)
                Text("Visible ${time(range.start.toLong())} to ${time(range.endInclusive.toLong())}")
                RangeSlider(range, { range = it }, valueRange = 0f..total)
            }
        },
        confirmButton = {
            TextButton(
                {
                    onSave(item.copy(text = text.trim(), color = color, size = size,
                        startMs = range.start.toLong(), endMs = if (range.endInclusive >= total) Long.MAX_VALUE else range.endInclusive.toLong()))
                },
                enabled = text.isNotBlank(),
            ) { Text("Done") }
        },
        dismissButton = {
            Row {
                if (item.text.isNotEmpty()) TextButton(onDelete) { Text("Delete") }
                TextButton(onDismiss) { Text("Cancel") }
            }
        },
    )
}

private fun time(ms: Long): String = "%d:%02d.%d".format(ms / 60000, ms / 1000 % 60, ms / 100 % 10)
