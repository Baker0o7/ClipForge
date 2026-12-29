@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect

/** A blur whose strength is asked for frame by frame. [look] supplies the blur and its direction. */
class TransitionBlur(private val look: (Long) -> Look) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): BaseGlShaderProgram =
        BlurProgram(useHdr, look)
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
uniform float uRadius;
uniform float uAspect;
uniform int uSideways;
varying vec2 vTex;
void main() {
  if (uRadius <= 0.0) {
    gl_FragColor = texture2D(uTex, vTex);
    return;
  }
  vec3 sum = vec3(0.0);
  for (int i = 0; i < 32; i++) {
    float f = float(i);
    vec2 offset;
    if (uSideways == 1) {
      offset = vec2((f / 31.0 - 0.5) * 6.0 * uRadius, 0.0);
    } else {
      // Points spread evenly over a disc.
      float r = sqrt((f + 0.5) / 32.0) * uRadius;
      float a = f * 2.39996;
      offset = vec2(cos(a) * r, sin(a) * r / uAspect);
    }
    sum += texture2D(uTex, clamp(vTex + offset, 0.0, 1.0)).rgb;
  }
  gl_FragColor = vec4(sum / 32.0, 1.0);
}
"""

private class BlurProgram(useHdr: Boolean, private val look: (Long) -> Look) : BaseGlShaderProgram(useHdr, 1) {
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
    private var aspect = 1f

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        aspect = inputHeight.toFloat() / inputWidth
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val now = look(presentationTimeUs)
            program.use()
            program.setSamplerTexIdUniform("uTex", inputTexId, 0)
            program.setFloatUniform("uRadius", now.blur * 0.045f)
            program.setFloatUniform("uAspect", aspect)
            program.setIntUniform("uSideways", if (now.sideways) 1 else 0)
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            program.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}
