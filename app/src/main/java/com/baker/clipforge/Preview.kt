@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import android.view.LayoutInflater
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Plays the clip list plus the looping music track, on one output timeline. */
class PreviewState(
    val video: ExoPlayer,
    val music: ExoPlayer,
    val voice: ExoPlayer,
    val pip: ExoPlayer,
) {
    private var voiceId: Long? = null
    private var pipKey: Any? = null
    var recording by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    var project = Project()
    /** While held, shows the picture without the colour grade. */
    var comparing by mutableStateOf(false)
    /** Read by the blur shader on the player's own thread. */
    @Volatile var blurNow = Look()
    private var effectsKey: List<Any> = listOf(Filter.NONE, 0f, 0f, 0f, false, 0, false, false, Ratio.TALL, VideoFx.NONE)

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
        blurNow = Look()
        syncMusic(force = true)
        syncVoice(force = true)
        syncPip(force = true)
    }

    private val blurs: Boolean
        get() = project.clips.any { it.transition == Transition.BLUR || it.transition == Transition.WHIP }

    /** Applies the settings of whichever clip is playing. */
    fun applyClip() {
        val clip = project.clips.getOrNull(video.currentMediaItemIndex) ?: return
        video.playbackParameters = PlaybackParameters(clip.speed, clip.voiceFx.pitch)
        video.volume = if (recording || project.originalMuted) 0f else clip.volume
        music.volume = if (recording) 0f else project.musicVolume
        val key = listOf(
            project.filter, project.brightness, project.contrast, project.saturation,
            project.enhance, clip.turns, clip.mirrored, clip.fill, project.frameWidth, project.frameHeight, clip.fx,
            clip.zoom, clip.panX, clip.panY, project.grade, comparing, blurs,
        )
        if (key != effectsKey) {
            effectsKey = key
            val transform = clip.transform()
            // A turned clip is letterboxed here the same way the export does it.
            val frame = if (transform.isEmpty() && !clip.fill && clip.fx == VideoFx.NONE && clip.zoom <= 1f) emptyList() else listOf(
                Presentation.createForWidthAndHeight(project.frameWidth, project.frameHeight, clip.layout)
            )
            val animated = if (clip.fx == VideoFx.NONE) emptyList() else listOf(FxEffect(clip.fx))
            val blur = if (blurs) listOf(TransitionBlur { blurNow }) else emptyList()
            video.setVideoEffects(
                transform + frame + clip.framing() + project.colorEffects(graded = !comparing) + animated + blur
            )
            // Redraws the frame while paused. The player ignores a seek to the very same spot, so
            // step a millisecond to one side.
            val at = video.currentPosition
            video.seekTo(if (at > 0) at - 1 else 1)
        }
    }

    fun tick() {
        val i = video.currentMediaItemIndex
        val c = project.clips.getOrNull(i) ?: return
        positionMs = project.offsetOf(i) + (video.currentPosition / c.speed).toLong()
        blurNow = if (blurs) project.lookAt(positionMs) else Look()
        syncMusic(force = false)
        syncVoice(force = false)
        syncPip(force = false)
    }

    fun syncPip(force: Boolean) {
        val item = project.pips.find { positionMs >= it.startMs && positionMs < it.endMs }
        if (item == null) {
            pip.pause()
            return
        }
        val at = positionMs - item.startMs
        val key = item.id to item.uri
        if (key != pipKey) {
            pipKey = key
            pip.setMediaItem(MediaItem.fromUri(item.uri))
            pip.prepare()
            pip.seekTo(at)
        } else if (force || abs(pip.currentPosition - at) > 300) {
            pip.seekTo(at)
        }
        pip.volume = if (recording) 0f else item.volume
        pip.playWhenReady = video.isPlaying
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
            ExoPlayer.Builder(context)
                // Gives way to phone calls and other apps, and stops when headphones are pulled out.
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                    true,
                )
                .setHandleAudioBecomingNoisy(true)
                .build(),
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
            private var restarts = 0
            private var lastError = 0L
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = state.applyClip()
            // Otherwise the next seek or added clip would start playing by itself.
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) state.video.pause()
            }
            override fun onPlayerError(error: PlaybackException) {
                Log.e("ClipForge", "Preview failed", error)
                val now = SystemClock.elapsedRealtime()
                if (now - lastError > 30_000) restarts = 0
                lastError = now
                // Video processing can time out while the phone is busy; preparing again keeps the place.
                if (restarts++ < 2) {
                    state.video.prepare()
                    return
                }
                Toast.makeText(context, "This video cannot be played: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                state.playing = isPlaying
                state.music.playWhenReady = isPlaying
                state.voice.playWhenReady = isPlaying
                state.pip.playWhenReady = isPlaying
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
            state.pip.release()
        }
    }

    val clipKey = project.clips.map { listOf(it.uri, it.startMs, it.endMs, it.speed) }
    LaunchedEffect(clipKey) {
        val at = state.positionMs
        state.project = project
        state.video.setMediaItems(project.clips.map(::clippedItem))
        state.video.prepare()
        state.seek(at)
        state.applyClip()
    }
    SideEffect { state.project = project }

    LaunchedEffect(project.music, project.musicStartMs) {
        state.music.clearMediaItems()
        project.music?.let {
            state.music.setMediaItem(musicItem(it, project.musicStartMs))
            state.music.repeatMode = Player.REPEAT_MODE_ONE
            state.music.prepare()
        }
    }
    LaunchedEffect(
        project.filter, project.brightness, project.contrast, project.saturation, project.enhance, project.ratio,
        project.frameWidth, project.frameHeight, project.grade, state.comparing,
        project.clips, project.originalMuted, project.musicVolume, state.recording,
    ) {
        state.project = project
        state.applyClip()
    }
    LaunchedEffect(project.voices) { state.syncVoice(force = true) }
    LaunchedEffect(project.pips) {
        state.project = project
        state.syncPip(force = true)
    }
    LaunchedEffect(state.playing) {
        while (state.playing) {
            state.tick()
            // Transitions move the picture, so they need a finer clock.
            delay(if (state.project.clips.any { it.transition != Transition.NONE }) 16 else 50)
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
    onTapVideo: () -> Unit,
    onMoveSticker: (Sticker) -> Unit,
    onTapSticker: (Sticker) -> Unit,
    onMovePip: (Pip) -> Unit,
    onTapPip: (Pip) -> Unit,
    onTapCaption: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier, contentAlignment = Alignment.Center) {
        BoxWithConstraints(
            Modifier.aspectRatio(project.frameWidth.toFloat() / project.frameHeight).clipToBounds()
                .background(Color.Black)
        ) {
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val currentTapVideo by rememberUpdatedState(onTapVideo)
            val currentTapCaption by rememberUpdatedState(onTapCaption)
            // The player's surface keeps one size and is scaled to fit. With effects on, ExoPlayer
            // does not reliably follow a surface that resizes, which left the picture off-centre.
            val full = LocalConfiguration.current.screenWidthDp.dp
            val fullPx = with(LocalDensity.current) { full.toPx() }
            key(project.frameWidth, project.frameHeight) {
                AndroidView(
                    factory = {
                        (LayoutInflater.from(it).inflate(R.layout.player, null) as PlayerView)
                            .apply { player = preview.video }
                    },
                    onRelease = { it.player = null },
                    modifier = Modifier
                        .graphicsLayer {
                            val look = project.lookAt(preview.positionMs)
                            scaleX = width / fullPx * look.scale
                            scaleY = width / fullPx * look.scale
                            rotationZ = look.turn
                            translationX = look.shift * width
                        }
                        .requiredSize(full, full * project.frameHeight / project.frameWidth),
                )
            }
            OutgoingPicture(preview, project, width, height)
            // The playhead moves many times a second. Deriving what is on screen from it means this
            // is only laid out again when that actually changes.
            val dim by remember(project) {
                derivedStateOf {
                    if (project.fades && preview.playing) 1f - project.brightnessAt(preview.positionMs) else 0f
                }
            }
            if (dim > 0f) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
            }
            val look by remember(project) { derivedStateOf { project.lookAt(preview.positionMs) } }
            if (look.cover > 0f) {
                val cover = if (look.white) Color.White else Color.Black
                Box(Modifier.fillMaxSize().background(cover.copy(alpha = look.cover)))
            }
            // Catches taps on the picture; text is drawn above it and keeps its own gestures.
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { currentTapVideo() } })
            var guides by remember { mutableStateOf(false to false) }
            val guideColor = Color(0xFFFFD60A)
            if (guides.first) Box(Modifier.align(Alignment.Center).width(1.dp).fillMaxHeight().background(guideColor))
            if (guides.second) Box(Modifier.align(Alignment.Center).height(1.dp).fillMaxWidth().background(guideColor))
            val pipNow by remember(project) {
                derivedStateOf { project.pips.find { preview.positionMs >= it.startMs && preview.positionMs < it.endMs } }
            }
            pipNow?.let { item ->
                    key(item.id) {
                        Movable(
                            item.id, item.x, item.y, width, height,
                            onMoved = { x, y -> onMovePip(item.copy(x = x, y = y)) },
                            onSnap = { x, y -> guides = x to y },
                            onTap = { onTapPip(item) },
                        ) { modifier ->
                            val w = with(LocalDensity.current) { (item.size * minOf(width, height)).toDp() }
                            AndroidView(
                                factory = { TextureView(it).also(preview.pip::setVideoTextureView) },
                                onRelease = preview.pip::clearVideoTextureView,
                                modifier = modifier.width(w).height(w * item.aspect),
                            )
                        }
                    }
                }
            val stickersNow by remember(project) {
                derivedStateOf { project.stickers.filter { preview.positionMs >= it.startMs && preview.positionMs <= it.endMs } }
            }
            stickersNow.forEach { item ->
                    key(item.id) {
                        val context = LocalContext.current
                        val px = (item.size * minOf(width, height)).toInt()
                        val image by produceState<ImageBitmap?>(null, item.uri, px) {
                            value = withContext(Dispatchers.IO) { loadBitmap(context, item.uri, px)?.asImageBitmap() }
                        }
                        Movable(
                            item.id, item.x, item.y, width, height,
                            onMoved = { x, y -> onMoveSticker(item.copy(x = x, y = y)) },
                            onSnap = { x, y -> guides = x to y },
                            onTap = { onTapSticker(item) },
                        ) { modifier ->
                            image?.let {
                                val dp = with(LocalDensity.current) { px.toDp() }
                                Image(it, "Sticker", modifier.width(dp), contentScale = ContentScale.FillWidth)
                            }
                        }
                    }
                }
            val captionNow by remember(project) {
                derivedStateOf { project.captions.at(preview.positionMs)?.let { it to it.wordAt(preview.positionMs) } }
            }
            captionNow?.let { (caption, active) ->
                val size = project.captionSize * minOf(width, height)
                val image = remember(caption, active, size, width, project.captionColor) {
                    captionBitmap(caption, active, size, width * 9 / 10, project.captionColor).asImageBitmap()
                }
                Image(
                    image, caption.text,
                    Modifier.pointerInput(Unit) { detectTapGestures { currentTapCaption() } }.layout { measurable, constraints ->
                        val p = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                        layout(constraints.maxWidth, 0) {
                            p.place((width - p.width) / 2, (project.captionY * height - p.height / 2f).roundToInt())
                        }
                    }.requiredSize(
                        with(LocalDensity.current) { image.width.toDp() },
                        with(LocalDensity.current) { image.height.toDp() },
                    ),
                )
            }
            val textsNow by remember(project) {
                derivedStateOf {
                    val ms = preview.positionMs
                    val playing = preview.playing
                    // Shown at rest while paused, so a new text is not invisible while editing.
                    project.texts.filter { ms >= it.startMs && ms <= it.endMs }
                        .map { it to if (playing) it.poseAt(ms) else Pose() }
                }
            }
            textsNow.forEach { (item, pose) ->
                key(item.id) {
                    TextSticker(item, pose, width, height, onMoveText, { x, y -> guides = x to y }) { onTapText(item) }
                }
            }
        }
    }
}

/**
 * The last frame of the clip before, drawn over the player while two clips mix. The export puts it
 * in the video itself; here the filter is only approximated on it.
 */
@Composable
private fun BoxScope.OutgoingPicture(preview: PreviewState, project: Project, width: Int, height: Int) {
    val context = LocalContext.current
    val frames = remember(project.clips, project.frameWidth, project.frameHeight) { mutableStateMapOf<Int, ImageBitmap>() }
    LaunchedEffect(frames) {
        for (i in project.clips.indices) {
            if (project.mixLength(i) <= 0) continue
            val frame = withContext(Dispatchers.IO) {
                outgoingFrame(context, project.clips[i - 1], project.frameWidth / 2, project.frameHeight / 2)
            }
            if (frame != null) frames[i] = frame.asImageBitmap()
        }
    }
    // Only while playing: a paused playhead at the start of a clip should show that clip.
    val mixing by remember(project) {
        derivedStateOf {
            var start = 0L
            var found: Pair<Int, Float>? = null
            if (preview.playing) for (i in project.clips.indices) {
                val length = project.mixLength(i)
                val into = preview.positionMs - start
                if (length > 0 && into >= 0 && into < length) found = i to into.toFloat() / length
                start += project.clips[i].outputMs
            }
            found
        }
    }
    val (index, progress) = mixing ?: return
    val image = frames[index] ?: return
    val look = project.clips[index].transition.outgoing(progress)
    val colors = remember(project.filter) { ColorFilter.colorMatrix(project.filter.swatch()) }
    Image(
        image, null,
        Modifier.matchParentSize().graphicsLayer {
            alpha = look.alpha
            translationX = look.shift * width
            scaleX = look.scale
            scaleY = look.scale
        },
        contentScale = ContentScale.FillBounds, colorFilter = colors,
    )
}

@Composable
private fun TextSticker(
    item: TextItem,
    pose: Pose,
    frameWidth: Int,
    frameHeight: Int,
    onMoved: (TextItem) -> Unit,
    onSnap: (Boolean, Boolean) -> Unit,
    onTap: () -> Unit,
) {
    val size = with(LocalDensity.current) { (item.size * minOf(frameWidth, frameHeight)).toSp() }
    Movable(
        item.id, item.x, item.y, frameWidth, frameHeight,
        onMoved = { x, y -> onMoved(item.copy(x = x, y = y)) },
        onSnap = onSnap,
        onTap = onTap,
    ) { modifier ->
        Text(
            item.text,
            color = Color(item.color),
            fontSize = size,
            fontFamily = FontFamily(item.font.typeface),
            style = TextStyle(background = if (item.boxed) Color(boxColor(item.color)) else Color.Unspecified),
            lineHeight = size * 1.2f,
            textAlign = TextAlign.Center,
            modifier = modifier.graphicsLayer {
                alpha = pose.alpha
                scaleX = pose.scale
                scaleY = pose.scale
                translationY = pose.rise * frameHeight
            },
        )
    }
}

/** Places its content by the centre point, and lets it be tapped and dragged. */
@Composable
private fun Movable(
    id: Long,
    startX: Float,
    startY: Float,
    frameWidth: Int,
    frameHeight: Int,
    onMoved: (Float, Float) -> Unit,
    onSnap: (Boolean, Boolean) -> Unit,
    onTap: () -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    // One state for the life of the item, because the drag handler below holds on to it.
    var x by remember { mutableFloatStateOf(startX) }
    var y by remember { mutableFloatStateOf(startY) }
    LaunchedEffect(startX, startY) {
        x = startX
        y = startY
    }
    val currentMoved by rememberUpdatedState(onMoved)
    val currentTap by rememberUpdatedState(onTap)
    val currentSnap by rememberUpdatedState(onSnap)
    val haptics = LocalHapticFeedback.current

    content(
        Modifier
            .layout { measurable, constraints ->
                val p = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                layout(constraints.maxWidth, 0) {
                    p.place(
                        (x * frameWidth - p.width / 2f).roundToInt(),
                        (y * frameHeight - p.height / 2f).roundToInt(),
                    )
                }
            }
            .pointerInput(id) { detectTapGestures { currentTap() } }
            .pointerInput(id, frameWidth, frameHeight) {
                // Where the finger is, before snapping, so text can be pulled off a guide again.
                var rawX = 0f
                var rawY = 0f
                var snapped = false to false
                fun finish() {
                    currentSnap(false, false)
                    currentMoved(x, y)
                }
                detectDragGestures(
                    onDragStart = { rawX = x; rawY = y; snapped = false to false },
                    onDragEnd = { finish() },
                    onDragCancel = { finish() },
                ) { change, drag ->
                    change.consume()
                    rawX = (rawX + drag.x / frameWidth).coerceIn(0f, 1f)
                    rawY = (rawY + drag.y / frameHeight).coerceIn(0f, 1f)
                    val now = (abs(rawX - 0.5f) < 0.025f) to (abs(rawY - 0.5f) < 0.015f)
                    if ((now.first && !snapped.first) || (now.second && !snapped.second)) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                    snapped = now
                    currentSnap(now.first, now.second)
                    x = if (now.first) 0.5f else rawX
                    y = if (now.second) 0.5f else rawY
                }
            }
    )
}
