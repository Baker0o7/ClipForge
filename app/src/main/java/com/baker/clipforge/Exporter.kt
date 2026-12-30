@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import kotlin.math.ceil
import kotlin.concurrent.thread

fun clippedItem(clip: Clip): MediaItem = MediaItem.Builder()
    .setUri(clip.uri)
    .setClippingConfiguration(
        MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(clip.startMs)
            .setEndPositionMs(clip.endMs)
            .build()
    )
    .build()

fun musicItem(uri: Uri, startMs: Long): MediaItem = MediaItem.Builder()
    .setUri(uri)
    .setClippingConfiguration(
        MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).build()
    )
    .build()

/** Decodes a picture at exactly [width] pixels wide, or null if it cannot be read. */
fun loadBitmap(context: Context, uri: Uri, width: Int): Bitmap? = runCatching {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        val height = (width.toLong() * info.size.height / info.size.width).toInt().coerceAtLeast(1)
        decoder.setTargetSize(width.coerceAtLeast(1), height)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
}.getOrNull()

/** The bitrate used when none is chosen, in megabits a second. */
fun autoMbps(p: Project): Int {
    val pixels = p.outWidth.toLong() * p.outHeight
    val base = when {
        pixels <= 1_000_000 -> 6
        pixels <= 2_200_000 -> 12
        pixels <= 4_000_000 -> 20
        else -> 36
    }
    val rated = if (p.export.fps == 60) base * 3 / 2 else base
    // H.265 needs less for the same picture.
    return if (p.export.hevc) (rated * 7 / 10) else rated
}

/** Must be used from the main thread. */
class Exporter(private val context: Context) {
    private var transformer: Transformer? = null
    private var output: File? = null
    private var run = 0

    /** [onDone] also gets what was really written, as the phone may not manage what was asked. */
    fun start(project: Project, onDone: (Uri, String) -> Unit, onFailed: (String) -> Unit) {
        val file = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        output = file
        val mine = ++run
        val t = Transformer.Builder(context)
            .setVideoMimeType(if (project.export.hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(
                DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(
                        VideoEncoderSettings.Builder()
                            .setBitrate(bitrate(project))
                            .build()
                    )
                    .build()
            )
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    transformer = null
                    // Copying a large video would freeze the UI, so do it off the main thread.
                    thread {
                        val result = runCatching { saveToGallery(file) }
                        file.delete()
                        context.mainExecutor.execute {
                            if (mine != run) result.onSuccess { context.contentResolver.delete(it, null, null) }
                            else result.fold({
                                val codec = if (exportResult.videoMimeType == MimeTypes.VIDEO_H265) "H.265" else "H.264"
                                // Portrait video is stored on its side with a turn flag, so give the size as it plays.
                                val (short, long) = listOf(exportResult.width, exportResult.height).sorted()
                                val size = if (project.outWidth < project.outHeight) "$short×$long" else "$long×$short"
                                onDone(it, "$size $codec")
                            }) { onFailed(it.message ?: "Could not save video") }
                        }
                    }
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException,
                ) {
                    transformer = null
                    file.delete()
                    Log.e("ClipForge", "Export failed", exportException)
                    onFailed("${exportException.errorCodeName}: ${exportException.message}")
                }
            })
            .build()
        transformer = t
        // Reading pictures and frames takes a while, so it is done away from the screen's thread.
        thread {
            val composition = runCatching { compose(project) }
            context.mainExecutor.execute {
                if (mine != run) return@execute
                composition.mapCatching { t.start(it, file.absolutePath) }.onFailure {
                    Log.e("ClipForge", "Export could not start", it)
                    transformer = null
                    onFailed(it.message ?: "Export failed to start")
                }
            }
        }
    }

    fun progress(): Int {
        val holder = ProgressHolder()
        val state = transformer?.getProgress(holder) ?: return 100
        return if (state == Transformer.PROGRESS_STATE_AVAILABLE) holder.progress else 0
    }

    fun cancel() {
        run++
        transformer?.cancel()
        transformer = null
        output?.delete()
    }

    private fun compose(p: Project): Composition {
        val videoItems = p.clips.map { clip ->
            val audio = mutableListOf<AudioProcessor>()
            val video = mutableListOf<Effect>()
            // Dropped on each clip in the source's own time, so a sped-up clip keeps more of its frames.
            if (p.export.fps > 0) video += FrameRateCap(p.export.fps / clip.speed)
            video += clip.transform()
            video += Presentation.createForWidthAndHeight(
                p.outWidth, p.outHeight, clip.layout
            )
            video += clip.framing()
            if (clip.volume != 1f) audio += gain(clip.volume)
            // Before the colour effects, so that the outgoing frame is coloured with everything else.
            outgoing(p, p.clips.indexOf(clip))?.let { video += OverlayEffect(listOf<TextureOverlay>(it)) }
            video += p.colorEffects()
            if (clip.fx != VideoFx.NONE) video += FxEffect(clip.fx)
            if (clip.speed != 1f || clip.voiceFx != VoiceFx.NONE) {
                audio += SonicAudioProcessor().apply {
                    setSpeed(clip.speed)
                    setPitch(clip.voiceFx.pitch)
                }
            }
            if (clip.speed != 1f) {
                video += SpeedChangeEffect(clip.speed)
            }
            EditedMediaItem.Builder(clippedItem(clip))
                .setRemoveAudio(p.originalMuted)
                .setEffects(Effects(audio, video))
                .build()
        }
        val videoTrack = EditedMediaItemSequence.Builder(videoItems)
        // Lets clips with and without sound sit in the same timeline.
        if (!p.originalMuted) videoTrack.experimentalSetForceAudioTrack(true)

        val tracks = mutableListOf(videoTrack.build())
        p.music?.let { uri ->
            val mixer = gain(p.musicVolume)
            val song = EditedMediaItem.Builder(musicItem(uri, p.musicStartMs))
                .setRemoveVideo(true)
                .setEffects(Effects(listOf<AudioProcessor>(mixer), emptyList()))
                .build()
            tracks += EditedMediaItemSequence.Builder(song).setIsLooping(true).build()
        }

        voiceTrack(p)?.let { tracks += it }
        if (p.pips.any { it.hasSound && it.startMs < p.durationMs }) tracks += pipSoundTrack(p)

        val builder = Composition.Builder(tracks)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        val frameEffects = mutableListOf<Effect>()
        if (p.clips.any { it.transition == Transition.BLUR || it.transition == Transition.WHIP }) {
            frameEffects += TransitionBlur { p.lookAt(it / 1000) }
        }
        // Transitions and fades go first, so text stays readable through them.
        if (p.clips.any { it.transition != Transition.NONE && !it.transition.mixes }) frameEffects.addAll(transitions(p))
        if (p.fades) frameEffects += fade(p)
        // Stickers go first so that text is drawn on top of them.
        val base = minOf(p.outWidth, p.outHeight)
        val overlays: List<TextureOverlay> =
            p.pips.map { pip(it, base) } + p.stickers.mapNotNull { sticker(it, minOf(p.outWidth, p.outHeight)) } +
                p.texts.map { overlay(it, minOf(p.outWidth, p.outHeight), p.outWidth) } +
                listOfNotNull(if (p.captions.isEmpty()) null else captions(p))
        if (overlays.isNotEmpty()) frameEffects += OverlayEffect(overlays)
        if (frameEffects.isNotEmpty()) builder.setEffects(Effects(emptyList(), frameEffects))
        return builder.build()
    }

    private fun transitions(p: Project): List<Effect> {
        val aspect = p.outWidth.toFloat() / p.outHeight
        val move = MatrixTransformation { timeUs ->
            val look = p.lookAt(timeUs / 1000)
            Matrix().apply {
                // Frame coordinates are square, so stretch to real proportions before turning.
                postScale(aspect * look.scale, look.scale)
                postRotate(-look.turn)
                postScale(1 / aspect, 1f)
                postTranslate(2 * look.shift, 0f)
            }
        }
        val cover = RgbMatrix { timeUs, _ ->
            val look = p.lookAt(timeUs / 1000)
            val keep = 1 - look.cover
            val add = if (look.white) look.cover else 0f
            floatArrayOf(
                keep, 0f, 0f, 0f,
                0f, keep, 0f, 0f,
                0f, 0f, keep, 0f,
                add, add, add, 1f,
            )
        }
        return listOf(move, cover)
    }

    /** The last frame of the clip before, laid over the start of clip [index] while the two mix. */
    private fun outgoing(p: Project, index: Int): BitmapOverlay? {
        val length = p.mixLength(index)
        if (length <= 0) return null
        val clip = p.clips[index]
        val bitmap = outgoingFrame(context, p.clips[index - 1], p.outWidth, p.outHeight) ?: return null
        // Times here are the source video's own, before any change of speed.
        val lengthUs = length * 1000 * clip.speed
        return object : BitmapOverlay() {
            private var first = -1L
            override fun getBitmap(presentationTimeUs: Long) = bitmap
            override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                if (first < 0) first = presentationTimeUs
                val progress = (presentationTimeUs - first) / lengthUs
                val look = if (progress >= 1f) Outgoing(alpha = 0f) else clip.transition.outgoing(progress)
                // The right edge of the frame is placed, which lets it slide off to the left.
                return StaticOverlaySettings.Builder()
                    .setOverlayFrameAnchor(if (look.shift < 0) 1f else 0f, 0f)
                    .setBackgroundFrameAnchor(if (look.shift < 0) (1 + 2 * look.shift).coerceAtLeast(-1f) else 0f, 0f)
                    .setScale(look.scale, look.scale)
                    .setAlphaScale(look.alpha)
                    .build()
            }
        }
    }

    private fun bitrate(p: Project): Int {
        if (p.export.mbps > 0) return p.export.mbps * 1_000_000
        return autoMbps(p) * 1_000_000
    }

    /** One overlay for all the subtitles, redrawn only when the spoken word changes. */
    private fun captions(p: Project): BitmapOverlay {
        val blank = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        fun settings(alpha: Float) = StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(0f, 1 - p.captionY * 2)
            .setAlphaScale(alpha)
            .build()
        val shown = settings(1f)
        val hidden = settings(0f)
        val size = p.captionSize * minOf(p.outWidth, p.outHeight)

        return object : BitmapOverlay() {
            private var drawn: Pair<Long, Int>? = null
            private var bitmap = blank

            override fun getBitmap(presentationTimeUs: Long): Bitmap {
                val ms = presentationTimeUs / 1000
                val caption = p.captions.at(ms) ?: return blank
                val key = caption.id to caption.wordAt(ms)
                if (key != drawn) {
                    drawn = key
                    bitmap = captionBitmap(caption, key.second, size, p.outWidth * 9 / 10, p.captionColor)
                }
                return bitmap
            }

            override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings =
                if (p.captions.at(presentationTimeUs / 1000) != null) shown else hidden
        }
    }

    private fun fade(p: Project) = RgbMatrix { presentationTimeUs, _ ->
        val level = p.brightnessAt(presentationTimeUs / 1000)
        floatArrayOf(
            level, 0f, 0f, 0f,
            0f, level, 0f, 0f,
            0f, 0f, level, 0f,
            0f, 0f, 0f, 1f,
        )
    }

    /** All takes on one audio track, with silence between them. */
    private fun voiceTrack(p: Project): EditedMediaItemSequence? {
        val takes = p.voices.sortedBy { it.startMs }.filter { it.startMs < p.durationMs }
        if (takes.isEmpty()) return null
        val track = EditedMediaItemSequence.Builder().experimentalSetForceAudioTrack(true)
        var cursor = 0L
        for (take in takes) {
            if (take.startMs > cursor) track.addGap((take.startMs - cursor) * 1000)
            val length = minOf(take.durationMs, p.durationMs - take.startMs)
            val item = MediaItem.Builder()
                .setUri(Uri.fromFile(File(take.path)))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setEndPositionMs(length).build()
                )
                .build()
            track.addItem(EditedMediaItem.Builder(item).build())
            cursor = take.startMs + length
        }
        return track.build()
    }

    private fun sticker(item: Sticker, frameWidth: Int): BitmapOverlay? {
        val bitmap = loadBitmap(context, item.uri, (item.size * frameWidth).toInt()) ?: return null

        fun settings(alpha: Float) = StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(item.x * 2 - 1, 1 - item.y * 2)
            .setAlphaScale(alpha)
            .build()
        val shown = settings(1f)
        val hidden = settings(0f)

        return object : BitmapOverlay() {
            override fun getBitmap(presentationTimeUs: Long) = bitmap
            override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                val ms = presentationTimeUs / 1000
                return if (ms >= item.startMs && ms <= item.endMs) shown else hidden
            }
        }
    }

    /** The overlay videos' sound, on one track with silence between them. */
    private fun pipSoundTrack(p: Project): EditedMediaItemSequence {
        val track = EditedMediaItemSequence.Builder().experimentalSetForceAudioTrack(true)
        var cursor = 0L
        for (pip in p.pips.sortedBy { it.startMs }.filter { it.hasSound && it.startMs < p.durationMs }) {
            if (pip.startMs > cursor) track.addGap((pip.startMs - cursor) * 1000)
            val length = minOf(pip.durationMs, p.durationMs - pip.startMs)
            val item = MediaItem.Builder()
                .setUri(pip.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setEndPositionMs(length).build()
                )
                .build()
            val audio = mutableListOf<AudioProcessor>()
            if (pip.volume != 1f) audio += gain(pip.volume)
            track.addItem(
                EditedMediaItem.Builder(item)
                    .setRemoveVideo(true)
                    .setEffects(Effects(audio, emptyList()))
                    .build()
            )
            cursor = pip.startMs + length
        }
        return track.build()
    }

    /**
     * Draws the second video by reading its frame for each output frame. Slower than decoding it
     * as a stream, but it handles any start time, size and position.
     */
    private fun pip(item: Pip, base: Int): BitmapOverlay {
        val width = (item.size * base).toInt().coerceAtLeast(2)
        val height = (width * item.aspect).toInt().coerceAtLeast(2)
        val blank = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        fun settings(alpha: Float) = StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(item.x * 2 - 1, 1 - item.y * 2)
            .setAlphaScale(alpha)
            .build()
        val shown = settings(1f)
        val hidden = settings(0f)

        return object : BitmapOverlay() {
            private var retriever: MediaMetadataRetriever? = null
            private var frame: Bitmap? = null
            private var step = -1L

            private fun visible(ms: Long) = ms >= item.startMs && ms < item.endMs

            override fun getBitmap(presentationTimeUs: Long): Bitmap {
                val ms = presentationTimeUs / 1000
                if (!visible(ms)) return blank
                val wanted = (ms - item.startMs) * 30 / 1000
                if (wanted != step) {
                    step = wanted
                    val source = retriever ?: MediaMetadataRetriever().also {
                        it.setDataSource(context, item.uri)
                        retriever = it
                    }
                    source.getScaledFrameAtTime(
                        wanted * 1_000_000 / 30, MediaMetadataRetriever.OPTION_CLOSEST, width, height
                    )?.let {
                        frame = if (it.config == Bitmap.Config.ARGB_8888) it
                        else it.copy(Bitmap.Config.ARGB_8888, false)
                    }
                }
                return frame ?: blank
            }

            override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings =
                if (visible(presentationTimeUs / 1000)) shown else hidden

            // Called between clips too, after which frames are asked for again.
            override fun release() {
                super.release()
                retriever?.release()
                retriever = null
                step = -1
            }
        }
    }

    private fun gain(volume: Float) = ChannelMixingAudioProcessor().apply {
        for (channels in 1..2) {
            putChannelMixingMatrix(
                ChannelMixingMatrix.createForConstantGain(channels, channels).scaleBy(volume)
            )
        }
    }

    private fun overlay(item: TextItem, base: Int, frameWidth: Int): BitmapOverlay {
        val bitmap = textBitmap(item, base, frameWidth)

        fun settings(pose: Pose) = StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(item.x * 2 - 1, 1 - (item.y + pose.rise) * 2)
            .setScale(pose.scale, pose.scale)
            .setAlphaScale(pose.alpha)
            .build()
        val still = settings(Pose())
        val hidden = settings(Pose(alpha = 0f))

        return object : BitmapOverlay() {
            override fun getBitmap(presentationTimeUs: Long) = bitmap
            override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
                val ms = presentationTimeUs / 1000
                if (ms < item.startMs || ms > item.endMs) return hidden
                val pose = item.poseAt(ms)
                return if (pose == Pose()) still else settings(pose)
            }
        }
    }

    /**
     * Drawn here rather than with Media3's TextOverlay, which measures text before applying its
     * size and font and so wraps large or wide lettering in the wrong places.
     */
    private fun textBitmap(item: TextItem, base: Int, frameWidth: Int): Bitmap {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = item.color
            textSize = item.size * base
            typeface = item.font.typeface
        }
        val span = SpannableString(item.text)
        if (item.boxed) {
            span.setSpan(
                BackgroundColorSpan(boxColor(item.color)), 0, span.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        val width = ceil(Layout.getDesiredWidth(span, paint)).toInt().coerceIn(1, frameWidth)
        val layout = StaticLayout.Builder.obtain(span, 0, span.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .build()
        val bitmap = Bitmap.createBitmap(width, layout.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        layout.draw(Canvas(bitmap))
        return bitmap
    }

    private fun saveToGallery(file: File): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "ClipForge_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ClipForge")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create gallery entry")
        try {
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        return uri
    }
}
