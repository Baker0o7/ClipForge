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

/** Animated effects for a clip. [mode] selects the branch in the shader. */
enum class VideoFx(val label: String, val mode: Int) {
    NONE("None", 0),
    ZOOM("Zoom beat", 1),
    SHAKE("Shake", 2),
    FLASH("Flash", 3),
    GLITCH("Glitch", 4),
    VHS("VHS", 5),
    MIRROR("Mirror split", 6),
    GRID("Four screens", 7),
    VIGNETTE("Vignette", 8),
    PIXEL("Pixelate", 9),
    WAVE("Wave", 10),
    FISHEYE("Fisheye", 11),
    KALEIDO("Kaleidoscope", 12),
    STRIPS("Three screens", 13),
    RAINBOW("Rainbow", 14),
    OUTLINE("Neon outline", 15),
    OLDFILM("Old film", 16),
    SWIRL("Swirl", 17),
}

class FxEffect(private val fx: VideoFx) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): BaseGlShaderProgram =
        FxProgram(useHdr, fx.mode)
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
uniform float uTime;
uniform float uAspect;
uniform int uMode;
varying vec2 vTex;

float noise(float n) { return fract(sin(n) * 43.758); }

void main() {
  vec2 uv = vTex;
  float split = 0.0;
  if (uMode == 1) {
    uv = (uv - 0.5) / (1.0 + 0.09 * abs(sin(uTime * 6.2832))) + 0.5;
  } else if (uMode == 2) {
    uv = (uv - 0.5) / 1.05 + 0.5 + 0.015 * vec2(sin(uTime * 75.4), cos(uTime * 94.2));
  } else if (uMode == 4) {
    if (fract(uTime * 1.5) < 0.25) {
      float band = floor(uv.y * 18.0) + floor(uTime * 12.0);
      uv.x += (noise(band) - 0.5) * 0.12;
      split = 0.015;
    }
  } else if (uMode == 5) {
    uv.x += 0.002 * sin(uv.y * 40.0 + uTime * 12.566);
    split = 0.005;
  } else if (uMode == 6) {
    if (uv.x > 0.5) uv.x = 1.0 - uv.x;
  } else if (uMode == 7) {
    uv = fract(uv * 2.0);
  } else if (uMode == 9) {
    vec2 blocks = vec2(64.0, 64.0 * uAspect);
    uv = (floor(uv * blocks) + 0.5) / blocks;
  } else if (uMode == 10) {
    uv.x += 0.025 * sin(uv.y * 18.0 + uTime * 6.2832);
  } else if (uMode == 11) {
    vec2 d = uv - 0.5;
    uv = 0.5 + d * (0.55 + 1.3 * dot(d, d));
  } else if (uMode == 12) {
    uv = abs(fract(uv + 0.5) - 0.5) * 1.4 + 0.15;
  } else if (uMode == 13) {
    uv.y = fract(uv.y * 3.0) / 3.0 + 0.3333;
  } else if (uMode == 16) {
    uv.y += 0.004 * (noise(floor(uTime * 12.0)) - 0.5);
  } else if (uMode == 17) {
    vec2 d = (uv - 0.5) * vec2(1.0, uAspect);
    float a = 2.5 * max(0.0, 0.5 - length(d)) * sin(uTime * 3.14159);
    d = mat2(cos(a), sin(a), -sin(a), cos(a)) * d;
    uv = d / vec2(1.0, uAspect) + 0.5;
  }
  vec4 color = texture2D(uTex, uv);
  if (split > 0.0) {
    color.r = texture2D(uTex, uv + vec2(split, 0.0)).r;
    color.b = texture2D(uTex, uv - vec2(split, 0.0)).b;
  }
  if (uMode == 3) {
    color.rgb += 0.8 * max(0.0, 1.0 - fract(uTime) * 6.0);
  } else if (uMode == 5) {
    color.rgb *= 0.92 + 0.08 * sin(uv.y * 800.0);
  } else if (uMode == 8) {
    color.rgb *= 1.0 - smoothstep(0.35, 0.75, distance(vTex, vec2(0.5)));
  } else if (uMode == 14) {
    vec3 tint = 0.5 + 0.5 * cos(6.2832 * (vTex.y + uTime * 0.5 + vec3(0.0, 0.33, 0.67)));
    color.rgb = mix(color.rgb, color.rgb * tint * 1.6, 0.7);
  } else if (uMode == 15) {
    vec2 px = vec2(0.004, 0.004 / uAspect);
    vec3 dx = texture2D(uTex, uv + vec2(px.x, 0.0)).rgb - texture2D(uTex, uv - vec2(px.x, 0.0)).rgb;
    vec3 dy = texture2D(uTex, uv + vec2(0.0, px.y)).rgb - texture2D(uTex, uv - vec2(0.0, px.y)).rgb;
    color.rgb = (abs(dx) + abs(dy)) * 1.8;
  } else if (uMode == 16) {
    float g = dot(color.rgb, vec3(0.299, 0.587, 0.114));
    float flicker = 0.9 + 0.1 * noise(floor(uTime * 16.0));
    float scratch = step(0.997, 1.0 - abs(vTex.x - noise(floor(uTime * 8.0))));
    color.rgb = vec3(g * 1.1, g * 0.95, g * 0.72) * flicker + scratch * 0.4;
  }
  gl_FragColor = vec4(clamp(color.rgb, 0.0, 1.0), color.a);
}
"""

private class FxProgram(useHdr: Boolean, private val mode: Int) : BaseGlShaderProgram(useHdr, 1) {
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
            program.use()
            program.setSamplerTexIdUniform("uTex", inputTexId, 0)
            // Wrapped to keep precision; every effect repeats evenly within ten seconds.
            program.setFloatsUniform("uTime", floatArrayOf((presentationTimeUs % 10_000_000) / 1_000_000f))
            program.setFloatsUniform("uAspect", floatArrayOf(aspect))
            program.setIntUniform("uMode", mode)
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
