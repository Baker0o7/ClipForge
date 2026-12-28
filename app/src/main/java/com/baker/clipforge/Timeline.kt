package com.baker.clipforge

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val DEFAULT_ZOOM = 56f // dp per second
private val FRAME = 56.dp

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
    var zoom by rememberSaveable { mutableFloatStateOf(DEFAULT_ZOOM) }
    val pxPerMs = with(LocalDensity.current) { zoom.dp.toPx() } / 1000f
    val dragged by scroll.interactionSource.collectIsDraggedAsState()
    var scrubbing by remember { mutableStateOf(false) }

    LaunchedEffect(dragged, scroll.isScrollInProgress) {
        if (dragged) {
            scrubbing = true
            preview.video.pause()
        } else if (!scroll.isScrollInProgress) {
            scrubbing = false
        }
    }
    LaunchedEffect(scrubbing, pxPerMs) {
        if (scrubbing) snapshotFlow { scroll.value }.collect { preview.seek((it / pxPerMs).toLong()) }
    }
    // maxValue changes once a new clip has been measured, so it is a key too.
    LaunchedEffect(preview.positionMs, scrubbing, scroll.maxValue, pxPerMs) {
        if (!scrubbing) scroll.scrollTo((preview.positionMs * pxPerMs).roundToInt())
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
                        zoom = (zoom * event.calculateZoom()).coerceIn(12f, 160f)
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
                Ruler(project.durationMs)
                Box {
                    Row(Modifier.height(FRAME)) {
                        project.clips.forEach { clip ->
                            key(clip.id) {
                                ClipStrip(clip, clip.id == selectedId) { onSelect(clip.id) }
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
private fun Ruler(durationMs: Long) {
    val zoom = LocalZoom.current
    val step = listOf(1, 2, 5, 10, 30, 60).firstOrNull { it * zoom >= 56f } ?: 120
    Box(Modifier.width(widthOf(durationMs)).height(18.dp)) {
        for (second in 0..(durationMs / 1000).toInt() step step) {
            Text(
                "%d:%02d".format(second / 60, second % 60),
                Modifier.offset(x = widthOf(second * 1000L)).wrapContentWidth(unbounded = true),
                style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1,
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
private fun ClipStrip(clip: Clip, selected: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val width = widthOf(clip.outputMs)
    val count = ceil(width / FRAME).toInt().coerceAtLeast(1)
    val frames by produceState(emptyList<Bitmap>(), clip.uri, clip.startMs, clip.endMs, count) {
        value = withContext(Dispatchers.IO) { frames(context, clip, count.coerceAtMost(24)) }
    }
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.width(width).fillMaxHeight().padding(horizontal = 1.dp).clip(shape).background(Raised)
            .clickable(onClick = onClick)
            .border(2.dp, if (selected) Color.White else Color.Transparent, shape),
    ) {
        Row(Modifier.padding(if (selected) 2.dp else 0.dp).clip(RoundedCornerShape(8.dp))) {
            if (frames.isNotEmpty()) repeat(count) { i ->
                Image(
                    frames[i * frames.size / count].asImageBitmap(), null,
                    Modifier.weight(1f).fillMaxHeight(), contentScale = ContentScale.Crop,
                )
            }
        }
        Text(
            if (clip.speed == 1f) time(clip.outputMs) else "${time(clip.outputMs)} · ${clip.speed}x",
            Modifier.align(Alignment.BottomStart).padding(4.dp).clip(RoundedCornerShape(6.dp))
                .background(Color(0x99000000)).padding(horizontal = 4.dp),
            style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1,
        )
    }
}

private fun frames(context: Context, clip: Clip, count: Int): List<Bitmap> {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(context, clip.uri)
        (0 until count).mapNotNull {
            val at = clip.startMs + (clip.endMs - clip.startMs) * it / count
            r.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 120, 120)
        }
    } catch (e: Exception) {
        emptyList()
    } finally {
        r.release()
    }
}

fun time(ms: Long): String = "%d:%02d.%d".format(ms / 60000, ms / 1000 % 60, ms / 100 % 10)
