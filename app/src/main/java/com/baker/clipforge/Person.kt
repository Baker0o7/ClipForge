@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** ML Kit's person segmentation, which runs on the phone. [video] smooths between frames. */
fun personSegmenter(video: Boolean): Segmenter = Segmentation.getClient(
    SelfieSegmenterOptions.Builder()
        .setDetectorMode(if (video) SelfieSegmenterOptions.STREAM_MODE else SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
        .build()
)

/** How much of each point of [frame] is a person, as a grey picture. Not for the main thread. */
fun Segmenter.mask(frame: Bitmap): Bitmap {
    val found = Tasks.await(process(InputImage.fromBitmap(frame, 0)), 20, TimeUnit.SECONDS)
    val values = found.buffer.apply { rewind() }
    val pixels = IntArray(found.width * found.height) {
        val v = (values.float * 255).toInt().coerceIn(0, 255)
        Color.rgb(v, v, v)
    }
    return Bitmap.createBitmap(pixels, found.width, found.height, Bitmap.Config.ARGB_8888)
}

/** The person in [frame] over [backdrop], or over a blurred copy of the frame, for the settings screen. */
fun cutOut(frame: Bitmap, mask: Bitmap, backdrop: Bitmap?): Bitmap {
    val w = frame.width
    val h = frame.height
    val behindPicture = backdrop ?: Bitmap.createScaledBitmap(
        Bitmap.createScaledBitmap(frame, maxOf(1, w / 24), maxOf(1, h / 24), true), w, h, true
    )
    fun read(b: Bitmap) = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
    val top = read(frame)
    val behind = read(behindPicture)
    val person = read(Bitmap.createScaledBitmap(mask, w, h, true))
    for (i in top.indices) {
        val t = ((Color.red(person[i]) / 255f - 0.3f) / 0.4f).coerceIn(0f, 1f)
        val a = t * t * (3 - 2 * t)
        fun mix(x: Int, y: Int) = (x * a + y * (1 - a)).toInt()
        top[i] = Color.rgb(
            mix(Color.red(top[i]), Color.red(behind[i])),
            mix(Color.green(top[i]), Color.green(behind[i])),
            mix(Color.blue(top[i]), Color.blue(behind[i])),
        )
    }
    return Bitmap.createBitmap(top, w, h, Bitmap.Config.ARGB_8888)
}

/** Replaces whatever is behind a person, with no green screen needed. */
class PersonEffect(private val context: Context, private val backdrop: Backdrop) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): BaseGlShaderProgram =
        PersonProgram(useHdr, this.context, backdrop)
}

private const val VERTEX = """
attribute vec4 aFramePosition;
uniform float uFlip;
varying vec2 vTex;
void main() {
  gl_Position = aFramePosition;
  vTex = aFramePosition.xy * 0.5 * vec2(1.0, uFlip) + 0.5;
}
"""

private const val COPY = """
precision mediump float;
uniform sampler2D uTex;
varying vec2 vTex;
void main() {
  gl_FragColor = texture2D(uTex, vTex);
}
"""

private const val FRAGMENT = """
precision mediump float;
uniform sampler2D uTex;
uniform sampler2D uMask;
uniform sampler2D uBack;
uniform int uBlur;
uniform float uAspect;
varying vec2 vTex;
// Bitmaps are uploaded top row first, the other way up from video frames.
float person(vec2 at) {
  return texture2D(uMask, vec2(at.x, 1.0 - at.y)).r;
}
void main() {
  vec3 top = texture2D(uTex, vTex).rgb;
  vec3 back;
  if (uBlur == 1) {
    vec3 sum = vec3(0.0);
    float total = 0.0;
    for (int i = 0; i < 32; i++) {
      float f = float(i);
      float r = sqrt((f + 0.5) / 32.0) * 0.035;
      float a = f * 2.39996;
      vec2 at = clamp(vTex + vec2(cos(a) * r, sin(a) * r / uAspect), 0.0, 1.0);
      // The person is left out of the blur, so that no halo forms around them.
      float w = 1.02 - person(at);
      sum += texture2D(uTex, at).rgb * w;
      total += w;
    }
    back = sum / total;
  } else {
    back = texture2D(uBack, vec2(vTex.x, 1.0 - vTex.y)).rgb;
  }
  gl_FragColor = vec4(mix(back, top, smoothstep(0.3, 0.7, person(vTex))), 1.0);
}
"""

private class PersonProgram(
    useHdr: Boolean, private val context: Context, private val backdrop: Backdrop,
) : BaseGlShaderProgram(useHdr, 1) {
    private fun program(fragment: String): GlProgram = try {
        GlProgram(VERTEX, fragment).apply {
            setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
        }
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }

    private val copy = program(COPY)
    private val blend = program(FRAGMENT)
    private val segmenter = personSegmenter(video = true)
    private var frames: BackdropFrames? = null
    private var smallWidth = 0
    private var smallHeight = 0
    private var smallTexture = 0
    private var smallBuffer = 0
    private lateinit var bytes: ByteBuffer
    private lateinit var small: Bitmap
    private var maskTexture = 0
    private var backTexture = 0
    private var uploaded: Bitmap? = null
    private var aspect = 1f
    private var first = -1L

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        aspect = inputHeight.toFloat() / inputWidth
        // The model works on a small picture; more pixels only slow it down.
        val scale = 384f / maxOf(inputWidth, inputHeight)
        smallWidth = (inputWidth * scale).toInt().coerceAtLeast(32)
        smallHeight = (inputHeight * scale).toInt().coerceAtLeast(32)
        try {
            deleteSmall()
            smallTexture = GlUtil.createTexture(smallWidth, smallHeight, false)
            smallBuffer = GlUtil.createFboForTexture(smallTexture)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        bytes = ByteBuffer.allocateDirect(smallWidth * smallHeight * 4).order(ByteOrder.nativeOrder())
        small = Bitmap.createBitmap(smallWidth, smallHeight, Bitmap.Config.ARGB_8888)
        frames?.release()
        if (backdrop != Backdrop.Blurred) {
            val fit = minOf(1f, 1280f / maxOf(inputWidth, inputHeight))
            frames = BackdropFrames(
                context, backdrop, (inputWidth * fit).toInt().coerceAtLeast(2), (inputHeight * fit).toInt().coerceAtLeast(2)
            )
        }
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            if (first < 0) first = presentationTimeUs
            // Draws a small copy of the frame and reads it back, then returns to the real output.
            val output = IntArray(1)
            val viewport = IntArray(4)
            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, output, 0)
            GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewport, 0)
            GlUtil.focusFramebufferUsingCurrentContext(smallBuffer, smallWidth, smallHeight)
            copy.use()
            copy.setSamplerTexIdUniform("uTex", inputTexId, 0)
            // Upside down, so that the first row read back is the top of the picture.
            copy.setFloatUniform("uFlip", -1f)
            copy.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            bytes.rewind()
            GLES20.glReadPixels(0, 0, smallWidth, smallHeight, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
            bytes.rewind()
            small.copyPixelsFromBuffer(bytes)
            GlUtil.focusFramebufferUsingCurrentContext(output[0], viewport[2], viewport[3])

            val mask = segmenter.mask(small)
            if (maskTexture == 0) maskTexture = GlUtil.createTexture(mask) else GlUtil.setTexture(maskTexture, mask)

            val behind = frames?.at(presentationTimeUs - first)
            if (behind != null) {
                if (backTexture == 0) backTexture = GlUtil.createTexture(behind)
                else if (behind !== uploaded) GlUtil.setTexture(backTexture, behind)
                uploaded = behind
            }
            blend.use()
            blend.setSamplerTexIdUniform("uTex", inputTexId, 0)
            blend.setSamplerTexIdUniform("uMask", maskTexture, 1)
            blend.setSamplerTexIdUniform("uBack", if (behind != null) backTexture else maskTexture, 2)
            blend.setIntUniform("uBlur", if (behind == null) 1 else 0)
            blend.setFloatUniform("uAspect", aspect)
            blend.setFloatUniform("uFlip", 1f)
            blend.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    private fun deleteSmall() {
        if (smallBuffer != 0) GlUtil.deleteFbo(smallBuffer)
        if (smallTexture != 0) GlUtil.deleteTexture(smallTexture)
    }

    override fun release() {
        super.release()
        frames?.release()
        segmenter.close()
        try {
            deleteSmall()
            if (maskTexture != 0) GlUtil.deleteTexture(maskTexture)
            if (backTexture != 0) GlUtil.deleteTexture(backTexture)
            copy.delete()
            blend.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}
