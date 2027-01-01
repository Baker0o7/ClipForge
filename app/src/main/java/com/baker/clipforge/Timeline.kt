@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val DEFAULT_ZOOM = 56f // dp per second
private val FRAME = 56.dp
private const val MAX_STRIP_PX = 120_000f

private val LocalZoom = compositionLocalOf { DEFAULT_ZOOM }

@Composable
private fun widthOf(ms: Long): Dp = (ms * LocalZoom.current / 1000f).dp

/** The clips scroll under a fixed playhead in the middle of the screen. */
@Composable
fun Timeline(
    preview: PreviewState,
    project: Project,
    selectedId: Long?,
    onSelect: (Long?) -> Unit,
    onText: (TextItem) -> Unit,
    onSticker: (Sticker) -> Unit,
    onPip: (Pip) -> Unit,
    onTransition: (Long) -> Unit,
    onCaption: (Caption) -> Unit,
) {
    val scroll = rememberScrollState()
    var pinched by rememberSaveable { mutableFloatStateOf(DEFAULT_ZOOM) }
    val density = LocalDensity.current
    // A long video at a high zoom would be wider than Android can lay out, which crashes.
    val most = (MAX_STRIP_PX * 1000f / (density.density * project.durationMs.coerceAtLeast(1))).coerceAtMost(160f)
    val zoom = pinched.coerceAtMost(most)
    val currentMost by rememberUpdatedState(most)
    val pxPerMs = with(density) { zoom.dp.toPx() } / 1000f
    val dragged by scroll.interactionSource.collectIsDraggedAsState()
    var scrubbing by remember { mutableStateOf(false) }

    LaunchedEffect(dragged, scroll.isScrollInProgress) {
        if (dragged) {
            scrubbing = true
            preview.video.pause()
        } else if (!scroll.isScrollInProgress && scrubbing) {
            // Lands exactly where the finger left it.
            preview.seek((scroll.value / pxPerMs).toLong())
            scrubbing = false
        }
    }
    LaunchedEffect(scrubbing, pxPerMs) {
        preview.video.isScrubbingModeEnabled = scrubbing
        // Seeking on every pixel floods the decoder, so take the latest position a few times a second.
        if (scrubbing) snapshotFlow { scroll.value }.conflate().collect {
            preview.seek((it / pxPerMs).toLong())
            delay(40)
        }
    }
    // Watched here rather than read above, so playback does not redraw the whole timeline.
    // maxValue changes once a new clip has been measured, so it is watched too.
    LaunchedEffect(scrubbing, pxPerMs) {
        if (!scrubbing) snapshotFlow { preview.positionMs to scroll.maxValue }.collect { (ms, _) ->
            scroll.scrollTo((ms * pxPerMs).roundToInt())
        }
    }

    CompositionLocalProvider(LocalZoom provides zoom) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(
            18.dp + FRAME + 26.dp * listOf(project.texts, project.stickers, project.voices, project.pips, project.captions).count { it.isNotEmpty() } + 8.dp
        ).pointerInput(Unit) {
            // Two fingers zoom. Watched on the way down so the scroll does not claim them.
            awaitEachGesture {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } > 1) {
                        pinched = (pinched.coerceAtMost(currentMost) * event.calculateZoom()).coerceIn(12f, 160f)
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }
    ) {
        val half = maxWidth / 2
        Row(Modifier.horizontalScroll(scroll)) {
            Spacer(Modifier.width(half))
            Column(
                Modifier.width(widthOf(project.durationMs))
                    .pointerInput(Unit) { detectTapGestures { onSelect(null) } }
            ) {
                val beats = remember(project.beats, project.musicStartMs, project.songMs, project.music, project.durationMs) {
                    project.beatTimes()
                }
                Ruler(project.durationMs, beats)
                Box {
                    Row(Modifier.height(FRAME)) {
                        project.clips.forEach { clip ->
                            key(clip.id) {
                                ClipStrip(clip, clip.id == selectedId, sound = !project.originalMuted && clip.volume > 0) { onSelect(clip.id) }
                            }
                        }
                    }
                    // A button on every cut, lit when that cut has a transition.
                    for (i in 1 until project.clips.size) {
                        val into = project.clips[i]
                        Box(
                            Modifier.offset(x = widthOf(project.offsetOf(i)) - 11.dp, y = (FRAME - 22.dp) / 2)
                                .size(22.dp).clip(RoundedCornerShape(6.dp))
                                .background(if (into.transition == Transition.NONE) Color.White else Accent)
                                .clickable { onTransition(into.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Animation, "Transition", Modifier.size(15.dp), tint = Color.Black)
                        }
                    }
                }
                // Only the tracks in use take up room; the rest goes to the preview.
                if (project.texts.isNotEmpty()) Track(project.durationMs) {
                    project.texts.forEach {
                        Bar(it.startMs, minOf(it.endMs, project.durationMs), it.text, Color(0xFF7C4DFF)) { onText(it) }
                    }
                }
                if (project.captions.isNotEmpty()) Track(project.durationMs) {
                    project.captions.forEach {
                        Bar(it.startMs, minOf(it.endMs, project.durationMs), it.text, Color(0xFF1565C0)) { onCaption(it) }
                    }
                }
                if (project.stickers.isNotEmpty()) Track(project.durationMs) {
                    project.stickers.forEach {
                        Bar(it.startMs, minOf(it.endMs, project.durationMs), "Sticker", Color(0xFFD81B60)) { onSticker(it) }
                    }
                }
                if (project.pips.isNotEmpty()) Track(project.durationMs) {
                    project.pips.forEach {
                        Bar(it.startMs, minOf(it.endMs, project.durationMs), "Overlay", Color(0xFFEF6C00)) { onPip(it) }
                    }
                }
                if (project.voices.isNotEmpty()) Track(project.durationMs) {
                    project.voices.forEach {
                        Bar(it.startMs, minOf(it.endMs, project.durationMs), "Voice", Color(0xFF00897B)) {}
                    }
                }
            }
            Spacer(Modifier.width(half))
        }
        Box(Modifier.align(Alignment.Center).width(2.dp).fillMaxHeight().background(Color.White))
    }
    }
}

/** Time marks, spaced so the labels never collide at the current zoom. */
@Composable
private fun Ruler(durationMs: Long, beats: List<Long>) {
    val labels = Muted.toArgb()
    val mark = Accent
    val zoom = LocalZoom.current
    val step = listOf(1, 2, 5, 10, 30, 60).firstOrNull { it * zoom >= 56f } ?: 120
    val density = LocalDensity.current
    val paint = remember(density, labels) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = labels
            textSize = with(density) { 11.sp.toPx() }
        }
    }
    // Drawn in one pass: a text element per mark is slow to lay out on long videos.
    Canvas(Modifier.width(widthOf(durationMs)).height(18.dp)) {
        val perSecond = size.width / (durationMs.coerceAtLeast(1) / 1000f)
        for (beat in beats) {
            drawCircle(mark, 2.dp.toPx(), Offset(beat / 1000f * perSecond, size.height - 2.dp.toPx()))
        }
        for (second in 0..(durationMs / 1000).toInt() step step) {
            drawContext.canvas.nativeCanvas.drawText(
                "%d:%02d".format(second / 60, second % 60), second * perSecond, -paint.fontMetrics.ascent, paint,
            )
        }
    }
}

@Composable
private fun Track(durationMs: Long, content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.padding(top = 4.dp).width(widthOf(durationMs)).height(22.dp), content = content)
}

@Composable
private fun Bar(startMs: Long, endMs: Long, label: String, color: Color, onClick: () -> Unit) {
    if (endMs <= startMs) return
    Box(
        Modifier.offset(x = widthOf(startMs)).width(widthOf(endMs - startMs)).fillMaxHeight()
            .clip(RoundedCornerShape(8.dp)).background(color).clickable(onClick = onClick)
    ) {
        Text(
            label, Modifier.align(Alignment.CenterStart).padding(horizontal = 8.dp), maxLines = 1, overflow = TextOverflow.Clip,
            style = MaterialTheme.typography.labelSmall, color = Color.White,
        )
    }
}

@Composable
private fun ClipStrip(clip: Clip, selected: Boolean, sound: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val width = widthOf(clip.outputMs)
    // Fixed by the video's length, not the zoom, so that pinching does not decode frames again.
    val count = ((clip.endMs - clip.startMs) / 1000).toInt().coerceIn(1, 16)
    val key = "${clip.uri}|${clip.startMs}|${clip.endMs}"
    val frames by produceState(thumbnails.get(key).orEmpty(), key) {
        value = thumbnails.get(key) ?: withContext(Dispatchers.IO) { frames(context, clip, count) }
            .also { if (it.isNotEmpty()) thumbnails.put(key, it) }
    }
    val images = remember(frames) { frames.map { it.asImageBitmap() } }
    val loudness by produceState(FloatArray(0), clip.uri, sound) {
        value = if (sound) peaks(context, clip.uri, clip.sourceMs) else FloatArray(0)
    }
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.width(width).fillMaxHeight().padding(horizontal = 1.dp).clip(shape).background(Raised)
            .clickable(onClick = onClick)
            .border(2.dp, if (selected) Color.White else Color.Transparent, shape),
    ) {
        Canvas(Modifier.fillMaxSize().padding(if (selected) 2.dp else 0.dp).clip(RoundedCornerShape(8.dp))) {
            if (images.isEmpty()) return@Canvas
            val cells = ceil(size.width / FRAME.toPx()).toInt().coerceAtLeast(1)
            val cell = size.width / cells
            for (i in 0 until cells) {
                val image = images[(i.toLong() * images.size / cells).toInt()]
                // The middle of the frame, in the shape of the cell.
                val scale = maxOf(cell / image.width, size.height / image.height)
                val w = (cell / scale).toInt().coerceIn(1, image.width)
                val h = (size.height / scale).toInt().coerceIn(1, image.height)
                drawImage(
                    image,
                    srcOffset = IntOffset((image.width - w) / 2, (image.height - h) / 2),
                    srcSize = IntSize(w, h),
                    dstOffset = IntOffset((i * cell).toInt(), 0),
                    dstSize = IntSize(ceil(cell).toInt(), size.height.toInt()),
                )
            }
        }
        // The clip's sound along the bottom, so that cuts can be placed in the gaps.
        if (loudness.isNotEmpty()) Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(20.dp)) {
            drawRect(Color(0x80000000))
            val step = 3.dp.toPx()
            var x = step / 2
            while (x < size.width) {
                val source = clip.startMs + ((clip.endMs - clip.startMs) * (x / size.width)).toLong()
                val level = loudness[(source / PEAK_MS).toInt().coerceIn(0, loudness.size - 1)]
                val tall = maxOf(1.dp.toPx(), level * (size.height - 2.dp.toPx()))
                drawLine(Color.White, Offset(x, size.height - tall), Offset(x, size.height), 2.dp.toPx())
                x += step
            }
        }
        Text(
            if (clip.speed == 1f) time(clip.outputMs) else "${time(clip.outputMs)} · ${clip.speed}x",
            Modifier.align(Alignment.TopStart).padding(4.dp).clip(RoundedCornerShape(6.dp))
                .background(Color(0x99000000)).padding(horizontal = 4.dp),
            style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1,
        )
    }
}

/** Thumbnails already decoded, so that they are not read again when a strip comes back. */
private val thumbnails = object : LruCache<String, List<Bitmap>>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: List<Bitmap>) = value.sumOf { it.allocationByteCount }
}

private suspend fun frames(context: Context, clip: Clip, count: Int): List<Bitmap> {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(context, clip.uri)
        (0 until count).mapNotNull {
            // Stops early when the strip is gone or the clip has changed.
            currentCoroutineContext().ensureActive()
            val at = clip.startMs + (clip.endMs - clip.startMs) * it / count
            r.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 120, 120)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    } finally {
        r.release()
    }
}

fun time(ms: Long): String = "%d:%02d.%d".format(ms / 60000, ms / 1000 % 60, ms / 100 % 10)
