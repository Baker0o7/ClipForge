@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.baker.clipforge

import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaCodecList
import android.media.MediaMetadataRetriever
import android.media.MediaFormat
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlin.math.hypot

@Composable
private fun <T> Choices(options: List<T>, label: (T) -> String, selected: T?, onPick: (T) -> Unit) {
    ChoiceRow {
        options.forEach { Pill(label(it), it == selected) { onPick(it) } }
    }
}

// ---- Colour grading

private enum class GradeTab(val label: String) { PRESETS("Presets"), CURVES("Curves"), WHEELS("Wheels"), LUT("LUT") }

/** Held down to see the picture without the grade. */
@Composable
fun CompareButton(preview: PreviewState) {
    DisposableEffect(Unit) { onDispose { preview.comparing = false } }
    Text(
        if (preview.comparing) "Before" else "Hold to compare",
        Modifier.clip(CircleShape).background(if (preview.comparing) Accent else Raised)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    preview.comparing = true
                    tryAwaitRelease()
                    preview.comparing = false
                })
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        color = if (preview.comparing) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.labelMedium,
    )
}

@Composable
fun GradePanel(vm: EditorViewModel) {
    val grade = vm.project.grade
    var tab by remember { mutableStateOf(GradeTab.PRESETS) }
    fun set(change: (Grade) -> Grade) = vm.edit { it.copy(grade = change(it.grade)) }
    val pickLut = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importLut(uri)
    }
    Column {
        Choices(GradeTab.entries, { it.label }, tab) { tab = it }
        Column(Modifier.height(190.dp).verticalScroll(rememberScrollState())) {
            when (tab) {
                GradeTab.PRESETS -> {
                    Choices(GradePreset.entries, { it.label }, grade.preset) { p -> set { it.copy(preset = p) } }
                    var strength by remember(grade.strength) { mutableFloatStateOf(grade.strength) }
                    SliderRow("Intensity", "${(strength * 100).toInt()}%") {
                        AppSlider(strength, { strength = it }, 0f..1f, { set { it.copy(strength = strength) } })
                    }
                    TextButton({ set { Grade() } }) { Text("Reset all grading") }
                }
                GradeTab.CURVES -> Curves(grade.curves) { curves -> set { it.copy(curves = curves) } }
                GradeTab.WHEELS -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) { ColorWheel("Shadows", grade.shadows) { w -> set { it.copy(shadows = w) } } }
                    Box(Modifier.weight(1f)) { ColorWheel("Midtones", grade.mids) { w -> set { it.copy(mids = w) } } }
                    Box(Modifier.weight(1f)) { ColorWheel("Highlights", grade.highlights) { w -> set { it.copy(highlights = w) } } }
                  }
                  TextButton({ set { it.copy(shadows = Wheel(), mids = Wheel(), highlights = Wheel()) } }) { Text("Reset wheels") }
                }
                GradeTab.LUT -> {
                    Text(grade.lutName ?: "Load a 3D LUT (.cube) from your phone.", color = Muted)
                    Row {
                        TextButton({ pickLut.launch(arrayOf("*/*")) }) { Text("Choose .cube file") }
                        if (grade.lut != null) TextButton({ set { it.copy(lut = null, lutName = null) } }) { Text("Remove") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Curves(curves: List<List<Float>>, onSet: (List<List<Float>>) -> Unit) {
    var channel by remember { mutableIntStateOf(0) }
    val names = listOf("All", "Red", "Green", "Blue")
    val colors = listOf(Color.White, Color(0xFFFF453A), Color(0xFF30D158), Color(0xFF0A84FF))
    var points by remember(curves, channel) { mutableStateOf(curves[channel]) }
    val current by rememberUpdatedState(curves)
    fun save(to: List<Float>) = onSet(current.mapIndexed { i, c -> if (i == channel) to else c })

    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Choices(names.indices.toList(), { names[it] }, channel) { channel = it } }
        TextButton({ save(STRAIGHT) }) { Text("Reset") }
    }
    Canvas(
        Modifier.fillMaxWidth().height(130.dp).clip(RoundedCornerShape(12.dp)).background(Raised)
            .pointerInput(curves, channel) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    // Takes the point nearest sideways and moves it up and down.
                    val index = ((down.position.x / size.width) * 4).let { kotlin.math.round(it).toInt() }.coerceIn(0, 4)
                    fun move(y: Float) {
                        points = points.toMutableList().also { it[index] = (1 - y / size.height).coerceIn(0f, 1f) }
                    }
                    move(down.position.y)
                    down.consume()
                    drag(down.id) { move(it.position.y); it.consume() }
                    save(points)
                }
            }
    ) {
        val inset = 8.dp.toPx()
        fun at(x: Float, y: Float) = Offset(inset + x * (size.width - 2 * inset), inset + (1 - y) * (size.height - 2 * inset))
        drawLine(Color(0x40FFFFFF), at(0f, 0f), at(1f, 1f), 1.dp.toPx())
        val path = Path()
        for (i in 0..64) {
            val p = at(i / 64f, curveAt(points, i / 64f))
            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
        }
        drawPath(path, colors[channel], style = Stroke(2.dp.toPx()))
        points.forEachIndexed { i, y -> drawCircle(colors[channel], 6.dp.toPx(), at(i / 4f, y)) }
    }
}

@Composable
private fun ColorWheel(label: String, wheel: Wheel, onSet: (Wheel) -> Unit) {
    var now by remember(wheel) { mutableStateOf(wheel) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(
            Modifier.size(80.dp).pointerInput(wheel) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun move(at: Offset) {
                        var x = at.x / size.width * 2 - 1
                        var y = 1 - at.y / size.height * 2
                        val r = hypot(x, y)
                        if (r > 1) { x /= r; y /= r }
                        now = now.copy(x = x, y = y)
                    }
                    move(down.position)
                    down.consume()
                    drag(down.id) { move(it.position); it.consume() }
                    onSet(now)
                }
            }
        ) {
            // Hues run anticlockwise from red on the right; the sweep gradient runs clockwise.
            drawCircle(Brush.sweepGradient(listOf(Color.Red, Color.Magenta, Color.Blue, Color.Cyan, Color.Green, Color.Yellow, Color.Red)))
            drawCircle(Brush.radialGradient(listOf(Color.White, Color.Transparent)))
            val spot = Offset((now.x + 1) / 2 * size.width, (1 - now.y) / 2 * size.height)
            drawCircle(Color.Black, 7.dp.toPx(), spot)
            drawCircle(Color.White, 5.dp.toPx(), spot)
        }
        Text(label, style = MaterialTheme.typography.labelSmall)
        AppSlider(now.light, { now = now.copy(light = it) }, -1f..1f, { onSet(now) })
    }
}

// ---- Beats

@Composable
fun BeatsPanel(vm: EditorViewModel, onAddMusic: () -> Unit) {
    val project = vm.project
    Column {
        when {
            project.music == null -> {
                Text("Add music first, then its beats can be found.", color = Muted)
                TextButton(onAddMusic) { Text("Add music") }
            }
            project.beats.isEmpty() -> {
                Text("Finds the beat of your music and marks it on the timeline.", color = Muted)
                GradientButton("Detect beats", Modifier.padding(vertical = 8.dp)) { vm.detectBeats() }
            }
            else -> {
                Text("${project.beats.size} beats, about ${tempo(project.beats)} a minute. Change clip lengths so cuts land on them:", color = Muted)
                ChoiceRow {
                    Pill("Nearest beat", false) { vm.syncCuts(null) }
                    listOf(1, 2, 4, 8).forEach { n -> Pill(if (n == 1) "1 beat each" else "$n beats each", false) { vm.syncCuts(n) } }
                }
                TextButton({ vm.edit { it.copy(beats = emptyList()) } }) { Text("Remove markers") }
            }
        }
    }
}

// ---- Green screen

@Composable
fun GreenScreenSheet(vm: EditorViewModel, clip: Clip, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var key by remember { mutableStateOf(ChromaKey()) }
    var backdrop by remember { mutableStateOf<Backdrop>(Backdrop.Plain(0xFF101018.toInt())) }
    // A green screen is assumed if one is visible; otherwise the person is found.
    var person by remember { mutableStateOf(true) }
    val source = clip.original?.uri ?: clip.uri
    val at = clip.original?.let { it.startMs + clip.startMs } ?: clip.startMs

    val frame by produceState<Bitmap?>(null, source, at) {
        value = withContext(Dispatchers.IO) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(context, source)
                r.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 360, 360)
                    ?.copy(Bitmap.Config.ARGB_8888, false)
            } catch (e: Exception) {
                null
            } finally {
                r.release()
            }
        }
    }
    LaunchedEffect(frame) {
        frame?.let { f ->
            screenColor(f)?.let {
                key = key.copy(color = it)
                person = false
                if (backdrop == Backdrop.Blurred) backdrop = Backdrop.Plain(0xFF101018.toInt())
            }
        }
    }
    val mask by produceState<Bitmap?>(null, frame) {
        value = frame?.let { f ->
            withContext(Dispatchers.Default) {
                val segmenter = personSegmenter(video = false)
                try {
                    segmenter.mask(f)
                } catch (e: Exception) {
                    android.util.Log.w("ClipForge", "Person preview failed", e)
                    null
                } finally {
                    segmenter.close()
                }
            }
        }
    }
    val behind by produceState<Bitmap?>(null, frame, backdrop) {
        value = frame?.takeIf { backdrop != Backdrop.Blurred }?.let { f ->
            withContext(Dispatchers.IO) {
                runCatching {
                    val frames = BackdropFrames(context, backdrop, f.width, f.height)
                    try {
                        frames.at(0)
                    } finally {
                        frames.release()
                    }
                }.getOrNull()
            }
        }
    }
    var result by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(frame, behind, mask, person, backdrop) {
        val f = frame ?: return@LaunchedEffect
        val blurred = backdrop == Backdrop.Blurred
        val b = if (blurred) null else behind?.takeIf { it.width == f.width && it.height == f.height }
        if (b == null && !blurred) return@LaunchedEffect
        if (person) {
            val m = mask ?: return@LaunchedEffect
            result = withContext(Dispatchers.Default) { cutOut(f, m, b) }
        } else if (b != null) {
            // Skips the slider positions passed over while the last one was still being drawn.
            snapshotFlow { key }.conflate().collect { now ->
                result = withContext(Dispatchers.Default) { keyed(f, now, b) }
            }
        }
    }
    val pickPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) backdrop = Backdrop.Picture(uri)
    }
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) backdrop = Backdrop.Video(uri)
    }

    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Background", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (clip.original != null) TextButton({ vm.removeGreenScreen(clip.id); onDismiss() }) { Text("Remove") }
                GradientButton("Apply") { vm.greenScreen(clip.id, key.takeUnless { person }, backdrop); onDismiss() }
            }
            ChoiceRow {
                Pill("AI cut-out", person) { person = true }
                Pill("Green screen", !person) {
                    person = false
                    if (backdrop == Backdrop.Blurred) backdrop = Backdrop.Plain(0xFF101018.toInt())
                }
            }
            (result ?: frame)?.let { picture ->
                Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                    Image(
                        picture.asImageBitmap(), "Background preview",
                        Modifier.height(260.dp).aspectRatio(picture.width.toFloat() / picture.height)
                            .clip(RoundedCornerShape(12.dp))
                            .pointerInput(frame, person) {
                                // A tap picks the colour to remove from the untouched frame.
                                detectTapGestures { tap ->
                                    if (!person) frame?.let {
                                        val x = (tap.x / size.width * it.width).toInt().coerceIn(0, it.width - 1)
                                        val y = (tap.y / size.height * it.height).toInt().coerceIn(0, it.height - 1)
                                        key = key.copy(color = it.getPixel(x, y))
                                    }
                                }
                            },
                        contentScale = ContentScale.FillBounds,
                    )
                }
            }
            if (person) Text(
                "Finds people and keeps them. Works best with one or two people, well lit and facing the camera.",
                color = Muted, style = MaterialTheme.typography.labelMedium,
            ) else Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(24.dp).background(Color(key.color), CircleShape).border(2.dp, Color.White, CircleShape))
                    Text("  Colour to remove. Tap the picture to pick it.", color = Muted, style = MaterialTheme.typography.labelMedium)
                }
                SliderRow("Strength", "${(key.tolerance * 100).toInt()}") { AppSlider(key.tolerance, { key = key.copy(tolerance = it) }) }
                SliderRow("Soft edge", "${(key.softness * 100).toInt()}") { AppSlider(key.softness, { key = key.copy(softness = it) }) }
                SliderRow("De-spill", "${(key.spill * 100).toInt()}") { AppSlider(key.spill, { key = key.copy(spill = it) }) }
            }
            Text("Replace with", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(0xFF101018, 0xFFFFFFFF, 0xFF0A4DFF, 0xFFFF8A3D, 0xFF7C4DFF).map { it.toInt() }.forEach { c ->
                    Box(
                        Modifier.padding(end = 10.dp).size(32.dp).clip(CircleShape).background(Color(c))
                            .border(3.dp, if (backdrop == Backdrop.Plain(c)) Accent else Raised, CircleShape)
                            .clickable { backdrop = Backdrop.Plain(c) }
                    )
                }
            }
            Row {
                if (person) Pill("Blur", backdrop == Backdrop.Blurred) { backdrop = Backdrop.Blurred }
                Pill("Photo", backdrop is Backdrop.Picture) {
                    pickPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
                Pill("Video", backdrop is Backdrop.Video) {
                    pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                }
            }
        }
    }
}

// ---- Export

private fun canEncodeHevc(): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
    info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true) }
}

private val SIZES = listOf(720 to "720p", 1080 to "1080p", 1440 to "2K", 2160 to "4K")

@Composable
fun ExportSheet(vm: EditorViewModel, onDismiss: () -> Unit, onExport: () -> Unit) {
    val project = vm.project
    val settings = project.export
    fun set(change: (ExportSettings) -> ExportSettings) = vm.setExport(change)
    val hevc = remember { canEncodeHevc() }
    var custom by remember { mutableStateOf(settings.custom) }
    var width by remember { mutableStateOf(if (settings.custom) settings.width.toString() else "") }
    var height by remember { mutableStateOf(if (settings.custom) settings.height.toString() else "") }
    fun setCustom() {
        val w = width.toIntOrNull() ?: return
        val h = height.toIntOrNull() ?: return
        if (w in 144..4096 && h in 144..4096) set { it.copy(width = w / 2 * 2, height = h / 2 * 2) }
    }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Export video", style = MaterialTheme.typography.titleLarge)
            Text("${time(project.durationMs)} · MP4 · ${project.outWidth}×${project.outHeight}", color = Muted)
            Text("Resolution", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
            ChoiceRow {
                SIZES.forEach { (side, name) ->
                    Pill(name, !custom && settings.shortSide == side) {
                        custom = false
                        set { it.copy(shortSide = side, width = 0, height = 0) }
                    }
                }
                Pill("Custom", custom) { custom = true }
            }
            if (custom) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
                OutlinedTextField(width, { width = it.filter(Char::isDigit).take(4); setCustom() }, Modifier.weight(1f),
                    label = { Text("Width") }, keyboardOptions = numbers, singleLine = true)
                OutlinedTextField(height, { height = it.filter(Char::isDigit).take(4); setCustom() }, Modifier.weight(1f),
                    label = { Text("Height") }, keyboardOptions = numbers, singleLine = true)
            }
            val unusable = custom && (width.toIntOrNull() !in 144..4096 || height.toIntOrNull() !in 144..4096)
            if (custom) Text(
                if (unusable) "Enter both, from 144 to 4096. Until then the size above is used."
                else "This also changes the shape of the video.",
                color = if (unusable) MaterialTheme.colorScheme.error else Muted,
                style = MaterialTheme.typography.labelMedium,
            )
            Text("Frames per second", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
            Choices(listOf(0, 24, 30, 60), { if (it == 0) "Same as video" else "$it" }, settings.fps) { f -> set { it.copy(fps = f) } }
            if (settings.fps > 0) Text(
                "Frames are removed to reach this, never invented: slower footage keeps its own rate.",
                color = Muted, style = MaterialTheme.typography.labelMedium,
            )
            Text("Format", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
            Choices(if (hevc) listOf(false, true) else listOf(false), { if (it) "H.265 (smaller)" else "H.264 (plays anywhere)" }, settings.hevc) { h ->
                set { it.copy(hevc = h) }
            }
            var mbps by remember(settings.mbps) { mutableFloatStateOf(settings.mbps.toFloat()) }
            val rate = if (mbps < 1) autoMbps(project) else mbps.toInt()
            SliderRow("Bitrate", if (mbps < 1) "Auto" else "${mbps.toInt()} Mb") {
                AppSlider(mbps, { mbps = it }, 0f..80f, { set { it.copy(mbps = mbps.toInt()) } })
            }
            Text("About ${rate * (project.durationMs / 1000) / 8 + 1} MB", color = Muted, style = MaterialTheme.typography.labelMedium)
            GradientButton(if (vm.exporting) "Add to queue" else "Save to gallery", Modifier.fillMaxWidth().padding(top = 12.dp)) {
                onDismiss()
                onExport()
            }
            QueueList(vm)
        }
    }
}

@Composable
fun QueueList(vm: EditorViewModel) {
    val context = LocalContext.current
    if (vm.jobs.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Exports", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (vm.jobs.count { it.state == JobState.DONE || it.state == JobState.FAILED } > 1) {
            TextButton({ vm.clearFinished() }) { Text("Clear finished") }
        }
    }
    vm.jobs.forEach { job ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(enabled = job.uri != null) { job.uri?.let { watch(context, it) } }) {
                Text("Video ${job.id} · ${time(job.project.durationMs)}", style = MaterialTheme.typography.labelLarge)
                Text(
                    when (job.state) {
                        JobState.QUEUED -> "Waiting · ${job.project.outWidth}×${job.project.outHeight}"
                        JobState.RUNNING -> "Exporting ${job.percent}%"
                        JobState.DONE -> "Saved · ${job.detail} · tap to watch"
                        JobState.FAILED -> "Failed: ${job.detail}"
                    },
                    color = Muted, style = MaterialTheme.typography.labelMedium, maxLines = 2,
                )
            }
            job.uri?.let { uri -> TextButton({ share(context, uri) }) { Text("Share") } }
            TextButton({ vm.cancelExport(job.id) }) {
                Text(if (job.state == JobState.QUEUED || job.state == JobState.RUNNING) "Cancel" else "Clear")
            }
        }
    }
}

fun watch(context: android.content.Context, uri: Uri) {
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(view)
    } catch (e: android.content.ActivityNotFoundException) {
        android.widget.Toast.makeText(context, "No app on this phone can play it", android.widget.Toast.LENGTH_LONG).show()
    }
}

fun share(context: android.content.Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share video"))
}
