@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.content.Context
import android.graphics.Matrix
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.Effect
import androidx.media3.common.MimeTypes
import androidx.media3.effect.MatrixTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val ZOOM = 1.1f

/** Correction for each frame as a fraction of the upright picture's width and height. */
private class Track(val timesUs: LongArray, val x: FloatArray, val y: FloatArray)

/**
 * Removes hand shake by writing a new, steadied copy of the part of a video the clip uses.
 * The picture is zoomed by 10% to leave room to move it around.
 */
class Stabilizer(private val context: Context) {
    val folder: File get() = File(context.filesDir, "stabilized").apply { mkdirs() }

    /** Call from the main thread. [onProgress] gets 0..100. */
    suspend fun run(clip: Clip, onProgress: (Int) -> Unit): File {
        val track = withContext(Dispatchers.Default) { analyse(clip) { onProgress(it / 2) } }
        val output = File(folder, "stable_${System.currentTimeMillis()}.mp4")
        var finished = false
        val done = CompletableDeferred<Unit>()
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    done.complete(Unit)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException,
                ) {
                    done.completeExceptionally(exportException)
                }
            })
            .build()
        try {
            val item = EditedMediaItem.Builder(clippedItem(clip))
                .setEffects(Effects(emptyList(), listOf<Effect>(steady(track))))
                .build()
            val composition = Composition.Builder(listOf(EditedMediaItemSequence.Builder(item).build()))
                .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                .build()
            transformer.start(composition, output.absolutePath)
            val holder = ProgressHolder()
            while (!done.isCompleted) {
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress(50 + holder.progress / 2)
                }
                delay(250)
            }
            done.await()
            finished = true
            return output
        } finally {
            if (!finished) {
                transformer.cancel()
                output.delete()
            }
        }
    }

    private fun steady(track: Track): MatrixTransformation {
        var first = -1L
        return MatrixTransformation { timeUs ->
            if (first < 0) first = timeUs
            val found = track.timesUs.binarySearch(timeUs - first)
            val i = (if (found >= 0) found else -found - 1).coerceIn(0, track.timesUs.size - 1)
            Matrix().apply {
                postScale(ZOOM, ZOOM)
                // Frame coordinates run -1..1 with y pointing up.
                postTranslate(2 * track.x[i] * ZOOM, -2 * track.y[i] * ZOOM)
            }
        }
    }

    /** Decodes the clip once and follows how the picture moves from frame to frame. */
    private suspend fun analyse(clip: Clip, onProgress: (Int) -> Unit): Track {
        val job = currentCoroutineContext()
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(context, clip.uri, null)
            val index = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/")
            }
            val format = extractor.getTrackFormat(index)
            val rotation =
                if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
            format.setInteger(
                MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
            extractor.selectTrack(index)
            extractor.seekTo(clip.startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()

            val times = ArrayList<Long>()
            val pathX = ArrayList<Float>()
            val pathY = ArrayList<Float>()
            var previous: Gray? = null
            var x = 0f
            var y = 0f
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            while (true) {
                job.ensureActive()
                if (!inputDone) {
                    val input = codec.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(input)!!, 0)
                        if (size < 0 || extractor.sampleTime > clip.endMs * 1000 + 500_000) {
                            codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val out = codec.dequeueOutputBuffer(info, 10_000)
                if (out < 0) {
                    // Give up rather than hang if a decoder stops producing frames.
                    if (inputDone && ++idle > 300) break
                    continue
                }
                idle = 0
                val relative = info.presentationTimeUs - clip.startMs * 1000
                if (info.size > 0 && relative >= 0 && info.presentationTimeUs <= clip.endMs * 1000) {
                    val gray = codec.getOutputImage(out)?.use(::shrink)
                        ?: error("This phone's decoder cannot be read for stabilising")
                    previous?.let {
                        val (dx, dy) = shift(it, gray)
                        // Motion as a fraction of the frame, turned the way the video is displayed.
                        val fx = dx / gray.width
                        val fy = dy / gray.height
                        val (ux, uy) = when (rotation) {
                            90 -> -fy to fx
                            180 -> -fx to -fy
                            270 -> fy to -fx
                            else -> fx to fy
                        }
                        x += ux
                        y += uy
                    }
                    previous = gray
                    times += relative
                    pathX += x
                    pathY += y
                    onProgress((relative / 10 / (clip.endMs - clip.startMs)).toInt().coerceIn(0, 100))
                }
                codec.releaseOutputBuffer(out, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            check(times.size > 2) { "Too few frames to stabilise" }
            val timesUs = times.toLongArray()
            val limit = (ZOOM - 1) / 2 / ZOOM
            return Track(
                timesUs,
                corrections(pathX.toFloatArray(), timesUs, limit),
                corrections(pathY.toFloatArray(), timesUs, limit),
            )
        } finally {
            decoder?.release()
            extractor.release()
        }
    }

    /** Takes every few pixels of the brightness plane, giving a frame about 200 pixels across. */
    private fun shrink(image: Image): Gray {
        val crop = image.cropRect
        val plane = image.planes[0]
        val step = (minOf(crop.width(), crop.height()) / 160).coerceAtLeast(1)
        val width = crop.width() / step
        val height = crop.height() / step
        val buffer = plane.buffer
        val pixels = ByteArray(width * height)
        for (y in 0 until height) {
            val row = (crop.top + y * step) * plane.rowStride
            for (x in 0 until width) {
                pixels[y * width + x] = buffer.get(row + (crop.left + x * step) * plane.pixelStride)
            }
        }
        return Gray(width, height, pixels)
    }
}
