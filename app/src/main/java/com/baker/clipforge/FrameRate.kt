package com.baker.clipforge

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.PassthroughShaderProgram
import kotlin.math.floor

/**
 * Keeps at most one frame in every 1/[fps] slot of time.
 *
 * Media3's own dropper measures from the last frame it kept, so going from 30 to 24 frames a second
 * it keeps every frame. Fixed slots drop one in five, as they should. Frames are never added.
 */
@UnstableApi
class FrameRateCap(private val fps: Float) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        object : PassthroughShaderProgram() {
            private var first = -1L
            private var lastSlot = -1L

            override fun queueInputFrame(glObjectsProvider: GlObjectsProvider, inputTexture: GlTextureInfo, presentationTimeUs: Long) {
                if (first < 0) first = presentationTimeUs
                // The small margin absorbs timestamps rounded to whole microseconds.
                val slot = floor((presentationTimeUs - first) * fps / 1_000_000.0 + 0.01).toLong()
                if (slot != lastSlot) {
                    lastSlot = slot
                    super.queueInputFrame(glObjectsProvider, inputTexture, presentationTimeUs)
                } else {
                    inputListener.onInputFrameProcessed(inputTexture)
                    inputListener.onReadyToAcceptInputFrame()
                }
            }

            override fun signalEndOfCurrentInputStream() {
                first = -1
                lastSlot = -1
                super.signalEndOfCurrentInputStream()
            }

            override fun flush() {
                first = -1
                lastSlot = -1
                super.flush()
            }
        }
}
