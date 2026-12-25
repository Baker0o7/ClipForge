@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Plays the clip list plus the looping music track, on one output timeline. */
class PreviewState(val video: ExoPlayer, val music: ExoPlayer, val voice: ExoPlayer) {
    private var voiceId: Long? = null
    var recording = false
    var positionMs by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    var project = Project()

    fun toggle() {
        when {
            video.playbackState == Player.STATE_ENDED -> {
                seek(0)
                video.play()
            }
            video.playWhenReady -> video.pause()
            else -> video.play()
        }
    }

    fun seek(ms: Long) {
        val target = ms.coerceIn(0, project.durationMs)
        var offset = 0L
        for ((i, c) in project.clips.withIndex()) {
            if (target < offset + c.outputMs || i == project.clips.lastIndex) {
                video.seekTo(i, ((target - offset) * c.speed).toLong())
                break
            }
            offset += c.outputMs
        }
        positionMs = target
        syncMusic(force = true)
        syncVoice(force = true)
    }

    fun applySpeed() {
        project.clips.getOrNull(video.currentMediaItemIndex)?.let { video.setPlaybackSpeed(it.speed) }
    }

    fun tick() {
        val i = video.currentMediaItemIndex
        val c = project.clips.getOrNull(i) ?: return
        positionMs = project.offsetOf(i) + (video.currentPosition / c.speed).toLong()
        syncMusic(force = false)
        syncVoice(force = false)
    }

    fun syncVoice(force: Boolean) {
        val take = project.voices.find { positionMs >= it.startMs && positionMs < it.endMs }
        if (take == null || recording) {
            voice.pause()
            voiceId = null
            return
        }
        if (take.id != voiceId) {
            voiceId = take.id
            voice.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(take.path))))
            voice.prepare()
            voice.seekTo(positionMs - take.startMs)
        } else if (force || abs(voice.currentPosition - (positionMs - take.startMs)) > 300) {
            voice.seekTo(positionMs - take.startMs)
        }
        voice.playWhenReady = video.isPlaying
    }

    private fun syncMusic(force: Boolean) {
        val length = music.duration
        if (length != C.TIME_UNSET && length > 0) {
            val wanted = positionMs % length
            if (force || abs(music.currentPosition - wanted) > 300) music.seekTo(wanted)
        }
        music.playWhenReady = video.isPlaying
    }
}

@Composable
fun rememberPreview(project: Project): PreviewState {
    val context = LocalContext.current
    val state = remember {
        PreviewState(
            ExoPlayer.Builder(context).build(),
            ExoPlayer.Builder(context).build(),
            ExoPlayer.Builder(context).build(),
        ).apply {
            // Has to be called before prepare() so filters can change during playback.
            video.setVideoEffects(emptyList())
        }
    }
    val owner = LocalLifecycleOwner.current

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = state.applySpeed()
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                state.playing = isPlaying
                state.music.playWhenReady = isPlaying
                state.voice.playWhenReady = isPlaying
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) state.video.pause()
        }
        state.video.addListener(listener)
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            state.video.release()
            state.music.release()
            state.voice.release()
        }
    }

    val clipKey = project.clips.map { listOf(it.uri, it.startMs, it.endMs, it.speed) }
    LaunchedEffect(clipKey) {
        val at = state.positionMs
        state.project = project
        state.video.setMediaItems(project.clips.map(::clippedItem))
        state.video.prepare()
        state.seek(at)
        state.applySpeed()
    }
    SideEffect { state.project = project }

    LaunchedEffect(project.filter) {
        state.video.setVideoEffects(project.filter.effects())
        state.video.seekTo(state.video.currentPosition) // redraws the frame while paused
    }
    LaunchedEffect(project.music) {
        state.music.clearMediaItems()
        project.music?.let {
            state.music.setMediaItem(MediaItem.fromUri(it))
            state.music.repeatMode = Player.REPEAT_MODE_ONE
            state.music.prepare()
        }
    }
    LaunchedEffect(project.originalMuted, project.musicVolume) {
        state.video.volume = if (project.originalMuted) 0f else 1f
        state.music.volume = project.musicVolume
    }
    LaunchedEffect(project.voices) { state.syncVoice(force = true) }
    LaunchedEffect(state.playing) {
        while (state.playing) {
            state.tick()
            delay(50)
        }
    }
    return state
}

@Composable
fun PreviewPane(
    preview: PreviewState,
    project: Project,
    onMoveText: (TextItem) -> Unit,
    onTapText: (TextItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier, contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.aspectRatio(9f / 16f).background(Color.Black)) {
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            AndroidView(
                factory = { PlayerView(it).apply { useController = false; player = preview.video } },
                modifier = Modifier.fillMaxSize(),
            )
            val dim = 1f - project.brightnessAt(preview.positionMs)
            if (project.fades && preview.playing && dim > 0f) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
            }
            project.texts
                .filter { preview.positionMs >= it.startMs && preview.positionMs <= it.endMs }
                .forEach { item ->
                    key(item.id) {
                        TextSticker(item, width, height, onMoveText) { onTapText(item) }
                    }
                }
        }
    }
}

@Composable
private fun TextSticker(
    item: TextItem,
    frameWidth: Int,
    frameHeight: Int,
    onMoved: (TextItem) -> Unit,
    onTap: () -> Unit,
) {
    var x by remember(item.x) { mutableFloatStateOf(item.x) }
    var y by remember(item.y) { mutableFloatStateOf(item.y) }
    val current by rememberUpdatedState(item)
    val currentTap by rememberUpdatedState(onTap)
    val currentMoved by rememberUpdatedState(onMoved)
    val size = with(LocalDensity.current) { (item.size * frameWidth).toSp() }

    Text(
        item.text,
        color = Color(item.color),
        fontSize = size,
        lineHeight = size * 1.2f,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .layout { measurable, constraints ->
                val p = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                layout(constraints.maxWidth, 0) {
                    p.place(
                        (x * frameWidth - p.width / 2f).roundToInt(),
                        (y * frameHeight - p.height / 2f).roundToInt(),
                    )
                }
            }
            .pointerInput(item.id) { detectTapGestures { currentTap() } }
            .pointerInput(item.id, frameWidth, frameHeight) {
                detectDragGestures(onDragEnd = { currentMoved(current.copy(x = x, y = y)) }) { change, drag ->
                    change.consume()
                    x = (x + drag.x / frameWidth).coerceIn(0f, 1f)
                    y = (y + drag.y / frameHeight).coerceIn(0f, 1f)
                }
            },
    )
}
