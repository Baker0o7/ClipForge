@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.media3.common.Effect
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Size
import androidx.media3.effect.MatrixTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val SAMPLE_US = 150_000L
private const val SIDE = 480

/** Where the subject is at each checked moment, as fractions of the upright picture. */
private class Path(
    val timesUs: LongArray, val x: FloatArray, val y: FloatArray,
    val aspect: Float, val faces: Int,
)

class Reframed(val file: File, val facesSeen: Int, val checks: Int)

/**
 * Writes a copy of a clip cropped to a new shape, with the crop window following the subject:
 * a face if there is one, otherwise whatever moves, otherwise the most prominent object.
 */
class Reframer(private val context: Context) {
    val folder: File get() = File(context.filesDir, "reframed").apply { mkdirs() }

    /** [aspect] is the wanted width divided by height. Returns null if the clip already has that shape. */
    suspend fun run(clip: Clip, aspect: Float, onProgress: (Int) -> Unit): Reframed? {
        val path = withContext(Dispatchers.Default) { follow(clip) { onProgress(it / 2) } }
        if (abs(path.aspect - aspect) / aspect < 0.03f) return null
        val output = File(folder, "reframed_${System.currentTimeMillis()}.mp4")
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
                .setEffects(Effects(emptyList(), listOf<Effect>(FollowCrop(path, aspect))))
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
            return Reframed(output, path.faces, path.timesUs.size)
        } finally {
            if (!finished) {
                transformer.cancel()
                output.delete()
            }
        }
    }

    /** A crop window of the wanted shape that slides along the path. */
    private class FollowCrop(private val path: Path, private val aspect: Float) : MatrixTransformation {
        private var width = 1f
        private var height = 1f
        private var first = -1L

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            val source = inputWidth.toFloat() / inputHeight
            width = minOf(1f, aspect / source)
            height = minOf(1f, source / aspect)
            fun even(v: Float) = (v / 2).roundToInt() * 2
            return Size(even(inputWidth * width), even(inputHeight * height))
        }

        override fun getMatrix(presentationTimeUs: Long): Matrix {
            if (first < 0) first = presentationTimeUs
            val t = presentationTimeUs - first
            val found = path.timesUs.binarySearch(t)
            val after = (if (found >= 0) found else -found - 1).coerceIn(0, path.timesUs.size - 1)
            val before = (after - 1).coerceAtLeast(0)
            val span = path.timesUs[after] - path.timesUs[before]
            val mix = if (span > 0) ((t - path.timesUs[before]).toFloat() / span).coerceIn(0f, 1f) else 1f
            val cx = (path.x[before] + (path.x[after] - path.x[before]) * mix).coerceIn(width / 2, 1 - width / 2)
            val cy = (path.y[before] + (path.y[after] - path.y[before]) * mix).coerceIn(height / 2, 1 - height / 2)
            return Matrix().apply {
                // Frame coordinates run -1..1 with y pointing up.
                postTranslate(1 - 2 * cx, 2 * cy - 1)
                postScale(1 / width, 1 / height)
            }
        }
    }

    private suspend fun follow(clip: Clip, onProgress: (Int) -> Unit): Path {
        val faceFinder = FaceDetection.getClient(
            FaceDetectorOptions.Builder().setMinFaceSize(0.06f).build()
        )
        val objectFinder = ObjectDetection.getClient(
            ObjectDetectorOptions.Builder()
                .setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE)
                .enableMultipleObjects()
                .build()
        )
        val times = ArrayList<Long>()
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        var x = 0.5f
        var y = 0.5f
        var faces = 0
        var aspect = 1f
        var previous: IntArray? = null
        try {
            frames(clip) { timeUs, picture ->
                val w = picture.width
                val h = picture.height
                aspect = w.toFloat() / h
                val image = InputImage.fromBitmap(picture, 0)
                // Biggest face, leaning towards the one followed a moment ago.
                val face = runCatching { Tasks.await(faceFinder.process(image)) }
                    .onFailure { Log.w("ClipForge", "Face detection failed", it) }
                    .getOrNull()
                    ?.maxByOrNull {
                        val box = it.boundingBox
                        val far = abs(box.exactCenterX() / w - x) + abs(box.exactCenterY() / h - y)
                        box.width().toFloat() * box.height() / (w * h) - if (times.isEmpty()) 0f else far * 0.05f
                    }
                val gray = IntArray(w * h).also { pixels ->
                    picture.getPixels(pixels, 0, w, 0, 0, w, h)
                    for (i in pixels.indices) {
                        val c = pixels[i]
                        pixels[i] = ((c shr 16 and 255) * 3 + (c shr 8 and 255) * 6 + (c and 255)) / 10
                    }
                }
                if (face != null) {
                    faces++
                    x = face.boundingBox.exactCenterX() / w
                    y = face.boundingBox.exactCenterY() / h
                } else {
                    val moved = movement(previous, gray, w)
                    if (moved != null) {
                        x = moved.first
                        y = moved.second
                    } else if (times.isEmpty()) {
                        runCatching { Tasks.await(objectFinder.process(image)) }.getOrNull()
                            ?.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                            ?.let {
                                x = it.boundingBox.exactCenterX() / w
                                y = it.boundingBox.exactCenterY() / h
                            }
                    }
                }
                previous = gray
                times += timeUs
                xs += x
                ys += y
                onProgress((timeUs / 10 / (clip.endMs - clip.startMs)).toInt().coerceIn(0, 100))
            }
        } finally {
            faceFinder.close()
            objectFinder.close()
        }
        check(times.isNotEmpty()) { "No frames could be read" }
        val t = times.toLongArray()
        return Path(t, smooth(xs, t), smooth(ys, t), aspect, faces)
    }

    /** The middle of whatever changed since the last check, or null if nothing or everything did. */
    private fun movement(before: IntArray?, now: IntArray, width: Int): Pair<Float, Float>? {
        if (before == null || before.size != now.size) return null
        var total = 0L
        var sumX = 0L
        var sumY = 0L
        var changed = 0
        for (i in now.indices) {
            val d = abs(now[i] - before[i])
            if (d > 24) {
                changed++
                total += d
                sumX += d.toLong() * (i % width)
                sumY += d.toLong() * (i / width)
            }
        }
        val share = changed.toFloat() / now.size
        if (share < 0.004f || share > 0.45f) return null
        return sumX.toFloat() / total / width to sumY.toFloat() / total / (now.size / width)
    }

    /** Looks both ways in time, so the camera move is gentle without lagging behind. */
    private fun smooth(values: List<Float>, timesUs: LongArray): FloatArray {
        val steady = values.indices.map { i ->
            values.subList(maxOf(0, i - 2), minOf(values.size, i + 3)).sorted().let { it[it.size / 2] }
        }
        return FloatArray(values.size) { i ->
            var sum = 0f
            var weights = 0f
            for (j in values.indices) {
                val d = (timesUs[j] - timesUs[i]) / 400_000f
                if (abs(d) > 3) continue
                val w = exp(-d * d / 2)
                sum += steady[j] * w
                weights += w
            }
            sum / weights
        }
    }

    /** Decodes the clip once, handing over a small upright picture every so often. */
    private suspend fun frames(clip: Clip, onFrame: (Long, Bitmap) -> Unit) {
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
            format.setInteger(MediaFormat.KEY_ROTATION, 0)
            format.setInteger(
                MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
            extractor.selectTrack(index)
            extractor.seekTo(clip.startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            var next = 0L
            while (true) {
                coroutineContext.ensureActive()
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
                    if (inputDone && ++idle > 300) break
                    continue
                }
                idle = 0
                val relative = info.presentationTimeUs - clip.startMs * 1000
                if (info.size > 0 && relative >= next && info.presentationTimeUs <= clip.endMs * 1000) {
                    val picture = codec.getOutputImage(out)?.use { picture(it, rotation) }
                        ?: error("This phone's decoder cannot be read for reframing")
                    onFrame(relative, picture)
                    next = relative + SAMPLE_US
                }
                codec.releaseOutputBuffer(out, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } finally {
            decoder?.release()
            extractor.release()
        }
    }

    /** A decoded YUV frame as a small colour picture, turned the way it is shown. */
    private fun picture(image: Image, rotation: Int): Bitmap {
        val crop = image.cropRect
        val step = (maxOf(crop.width(), crop.height()) / SIDE).coerceAtLeast(1)
        val width = crop.width() / step / 2 * 2
        val height = crop.height() / step / 2 * 2
        val (yPlane, uPlane, vPlane) = image.planes
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val sy = crop.top + row * step
            for (col in 0 until width) {
                val sx = crop.left + col * step
                val l = yPlane.buffer.get(sy * yPlane.rowStride + sx * yPlane.pixelStride).toInt() and 255
                val c = sy / 2 * uPlane.rowStride + sx / 2 * uPlane.pixelStride
                val u = (uPlane.buffer.get(c).toInt() and 255) - 128
                val v = (vPlane.buffer.get(sy / 2 * vPlane.rowStride + sx / 2 * vPlane.pixelStride).toInt() and 255) - 128
                val r = (l + 1.402f * v).toInt().coerceIn(0, 255)
                val g = (l - 0.344f * u - 0.714f * v).toInt().coerceIn(0, 255)
                val b = (l + 1.772f * u).toInt().coerceIn(0, 255)
                pixels[row * width + col] = -0x1000000 or (r shl 16) or (g shl 8) or b
            }
        }
        val flat = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        if (rotation == 0) return flat
        return Bitmap.createBitmap(flat, 0, 0, width, height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
    }
}
