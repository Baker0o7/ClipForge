@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.opengl.GLES20
import androidx.media3.common.Effect
import androidx.media3.common.MimeTypes
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import kotlin.math.hypot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/** [tolerance], [softness] and [spill] run 0..1. */
data class ChromaKey(
    val color: Int = 0xFF00C000.toInt(),
    val tolerance: Float = 0.4f,
    val softness: Float = 0.25f,
    val spill: Float = 0.6f,
)

/** What shows where the key colour was. */
sealed interface Backdrop {
    data class Plain(val color: Int) : Backdrop
    data class Picture(val uri: Uri) : Backdrop
    data class Video(val uri: Uri) : Backdrop
    /** The video's own background, out of focus. Only for the person cut-out. */
    data object Blurred : Backdrop
}

/** Colour without brightness, so that shadows on the screen still count as the screen. */
private fun chroma(r: Float, g: Float, b: Float): Pair<Float, Float> {
    val y = 0.299f * r + 0.587f * g + 0.114f * b
    return (b - y) * 0.564f to (r - y) * 0.713f
}

private fun ChromaKey.near() = 0.04f + tolerance * 0.3f
private fun ChromaKey.far() = near() + 0.01f + softness * 0.2f

/** The key on a still picture, matching the shader, for the settings screen. */
fun keyed(frame: Bitmap, key: ChromaKey, backdrop: Bitmap): Bitmap {
    val w = frame.width
    val h = frame.height
    val pixels = IntArray(w * h).also { frame.getPixels(it, 0, w, 0, 0, w, h) }
    val behind = IntArray(w * h).also { backdrop.getPixels(it, 0, w, 0, 0, w, h) }
    val (kb, kr) = chroma(Color.red(key.color) / 255f, Color.green(key.color) / 255f, Color.blue(key.color) / 255f)
    val green = Color.green(key.color) >= Color.blue(key.color)
    val near = key.near()
    val far = key.far()
    for (i in pixels.indices) {
        val c = pixels[i]
        var r = Color.red(c) / 255f
        var g = Color.green(c) / 255f
        var b = Color.blue(c) / 255f
        val (cb, cr) = chroma(r, g, b)
        val t = ((hypot(cb - kb, cr - kr) - near) / (far - near)).coerceIn(0f, 1f)
        val alpha = t * t * (3 - 2 * t)
        if (green) g -= maxOf(0f, g - maxOf(r, b)) * key.spill else b -= maxOf(0f, b - maxOf(r, g)) * key.spill
        val under = behind[i]
        fun mix(top: Float, bottom: Int) = (top * 255 * alpha + bottom * (1 - alpha)).toInt().coerceIn(0, 255)
        pixels[i] = Color.rgb(mix(r, Color.red(under)), mix(g, Color.green(under)), mix(b, Color.blue(under)))
    }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}

/** The colour most common around the top and sides, which is usually the screen. */
fun screenColor(frame: Bitmap): Int? {
    var r = 0L
    var g = 0L
    var b = 0L
    var n = 0
    for (i in 0 until 60) {
        val t = i / 59f
        for ((x, y) in listOf(t to 0.02f, 0.03f to t * 0.7f, 0.97f to t * 0.7f)) {
            val c = frame.getPixel((x * (frame.width - 1)).toInt(), (y * (frame.height - 1)).toInt())
            val cr = Color.red(c)
            val cg = Color.green(c)
            val cb = Color.blue(c)
            // Only vivid green or blue counts: a screen, not a painted wall or a pale sky.
            fun vivid(main: Int, one: Int, two: Int) =
                main > 90 && main - maxOf(one, two) > 50 && minOf(one, two) < main * 0.55f
            if (vivid(cg, cr, cb) || vivid(cb, cr, cg)) {
                r += cr
                g += cg
                b += cb
                n++
            }
        }
    }
    // It has to fill a good part of the edges.
    return if (n < 60) null else Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
}

/** A backdrop cut to cover a [width] by [height] picture. For video, the frame at [atUs]. */
class BackdropFrames(private val context: Context, private val backdrop: Backdrop, val width: Int, val height: Int) {
    private var retriever: MediaMetadataRetriever? = null
    private var lengthUs = 0L
    private var step = -1L
    private var frame: Bitmap? = null

    private fun cover(source: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val scale = maxOf(width.toFloat() / source.width, height.toFloat() / source.height)
        Canvas(out).apply {
            translate(width / 2f, height / 2f)
            scale(scale, scale)
            drawBitmap(source, -source.width / 2f, -source.height / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return out
    }

    fun at(atUs: Long): Bitmap {
        val old = frame
        if (old != null && backdrop !is Backdrop.Video) return old
        val fresh = when (backdrop) {
            is Backdrop.Blurred -> error("A blurred background is made from the video itself")
            is Backdrop.Plain -> Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                .apply { eraseColor(backdrop.color) }
            is Backdrop.Picture -> {
                // Decoded a little larger than needed, so that covering the frame never enlarges it much.
                val picture = loadBitmap(context, backdrop.uri, maxOf(width, height))
                    ?: error("The background picture could not be read")
                cover(picture)
            }
            is Backdrop.Video -> {
                val source = retriever ?: MediaMetadataRetriever().also {
                    it.setDataSource(context, backdrop.uri)
                    lengthUs = (it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0) * 1000
                    retriever = it
                }
                // Twenty a second is enough for a background, and it repeats if it is short.
                val wanted = if (lengthUs > 0) atUs % lengthUs / 50_000 else 0
                if (wanted == step && old != null) return old
                step = wanted
                val side = maxOf(width, height)
                source.getScaledFrameAtTime(wanted * 50_000, MediaMetadataRetriever.OPTION_CLOSEST, side, side)
                    ?.let(::cover) ?: old ?: error("The background video could not be read")
            }
        }
        frame = fresh
        return fresh
    }

    fun release() {
        retriever?.release()
        retriever = null
    }
}

private const val VERTEX = """
attribute vec4 aFramePosition;
varying vec2 vTex;
void main() {
  gl_Position = aFramePosition;
  vTex = aFramePosition.xy * 0.5 + 0.5;
}
"""

private const val FRAGMENT = """
precision mediump float;
uniform sampler2D uTex;
uniform sampler2D uBack;
uniform vec2 uKey;
uniform float uNear;
uniform float uFar;
uniform float uSpill;
uniform int uGreen;
varying vec2 vTex;
void main() {
  vec4 c = texture2D(uTex, vTex);
  float y = dot(c.rgb, vec3(0.299, 0.587, 0.114));
  vec2 chroma = vec2((c.b - y) * 0.564, (c.r - y) * 0.713);
  float alpha = smoothstep(uNear, uFar, distance(chroma, uKey));
  vec3 top = c.rgb;
  if (uGreen == 1) top.g -= max(0.0, top.g - max(top.r, top.b)) * uSpill;
  else top.b -= max(0.0, top.b - max(top.r, top.g)) * uSpill;
  // Bitmaps are uploaded top row first, the other way up from video frames.
  vec3 back = texture2D(uBack, vec2(vTex.x, 1.0 - vTex.y)).rgb;
  gl_FragColor = vec4(mix(back, top, alpha), 1.0);
}
"""

private class KeyEffect(
    private val context: Context, private val key: ChromaKey, private val backdrop: Backdrop,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): BaseGlShaderProgram =
        KeyProgram(useHdr, this.context, key, backdrop)
}

private class KeyProgram(
    useHdr: Boolean, private val context: Context, private val key: ChromaKey, private val backdrop: Backdrop,
) : BaseGlShaderProgram(useHdr, 1) {
    private val program: GlProgram = try {
        GlProgram(VERTEX, FRAGMENT).apply {
            setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
        }
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }
    private var frames: BackdropFrames? = null
    private var texture = 0
    private var uploaded: Bitmap? = null
    private var first = -1L

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        // The background never needs more than 1280 pixels, which keeps memory in check.
        val scale = minOf(1f, 1280f / maxOf(inputWidth, inputHeight))
        frames?.release()
        frames = BackdropFrames(
            context, backdrop, (inputWidth * scale).toInt().coerceAtLeast(2), (inputHeight * scale).toInt().coerceAtLeast(2)
        )
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            if (first < 0) first = presentationTimeUs
            val behind = frames!!.at(presentationTimeUs - first)
            if (texture == 0) texture = GlUtil.createTexture(behind)
            else if (behind !== uploaded) GlUtil.setTexture(texture, behind)
            uploaded = behind
            val r = Color.red(key.color) / 255f
            val g = Color.green(key.color) / 255f
            val b = Color.blue(key.color) / 255f
            val (kb, kr) = chroma(r, g, b)
            program.use()
            program.setSamplerTexIdUniform("uTex", inputTexId, 0)
            program.setSamplerTexIdUniform("uBack", texture, 1)
            program.setFloatsUniform("uKey", floatArrayOf(kb, kr))
            program.setFloatUniform("uNear", key.near())
            program.setFloatUniform("uFar", key.far())
            program.setFloatUniform("uSpill", key.spill)
            program.setIntUniform("uGreen", if (g >= b) 1 else 0)
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        frames?.release()
        try {
            if (texture != 0) GlUtil.deleteTexture(texture)
            program.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}

/**
 * Writes a copy of part of a video with the key colour replaced, so that the result is an ordinary
 * clip that previews and exports like any other.
 */
class Keyer(private val context: Context) {
    val folder: File get() = File(context.filesDir, "keyed").apply { mkdirs() }

    /** Call from the main thread. [onProgress] gets 0..100. */
    suspend fun run(source: Clip, key: ChromaKey?, backdrop: Backdrop, onProgress: (Int) -> Unit): File {
        val output = File(folder, "keyed_${System.currentTimeMillis()}.mp4")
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
            val item = EditedMediaItem.Builder(clippedItem(source))
                // Without a colour to key out, the person is found instead.
                .setEffects(
                    Effects(emptyList(), listOf<Effect>(if (key != null) KeyEffect(context, key, backdrop) else PersonEffect(context, backdrop)))
                )
                .build()
            val composition = Composition.Builder(listOf(EditedMediaItemSequence.Builder(item).build()))
                .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                .build()
            transformer.start(composition, output.absolutePath)
            val holder = ProgressHolder()
            while (!done.isCompleted) {
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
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
}
