@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import android.graphics.Matrix
import androidx.media3.effect.MatrixTransformation

import androidx.media3.common.Effect
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.ScaleAndRotateTransformation

/** Shared by preview and export so both look the same. */
enum class Filter(val label: String) {
    NONE("Original"), MONO("Mono"), WARM("Warm"), COOL("Cool"),
    VIVID("Vivid"), BRIGHT("Bright"), PUNCH("Punch"), FADE("Fade"),
    NOIR("Noir"), SEPIA("Sepia"), VINTAGE("Vintage"), GOLDEN("Golden"), SUNSET("Sunset"),
    ROSE("Rose"), MINT("Mint"), TEAL("Teal"), ARCTIC("Arctic"), NIGHT("Night"),
    NEON("Neon"), SOFT("Soft"), MUTED("Muted"), DRAMA("Drama"), NEGATIVE("Negative");

    fun effects(): List<Effect> = when (this) {
        NONE -> emptyList()
        MONO -> listOf(RgbFilter.createGrayscaleFilter())
        WARM -> listOf(rgb(1.15f, 1.03f, 0.88f))
        COOL -> listOf(rgb(0.9f, 1.0f, 1.15f))
        VIVID -> listOf(HslAdjustment.Builder().adjustSaturation(35f).build())
        BRIGHT -> listOf(Brightness(0.1f))
        PUNCH -> listOf(Contrast(0.25f))
        FADE -> listOf(Contrast(-0.2f), Brightness(0.05f))
        NOIR -> listOf(RgbFilter.createGrayscaleFilter(), Contrast(0.35f))
        SEPIA -> listOf(sepia())
        VINTAGE -> listOf(sepia(0.55f), Contrast(-0.1f))
        GOLDEN -> listOf(rgb(1.2f, 1.08f, 0.8f), saturation(12f))
        SUNSET -> listOf(rgb(1.25f, 0.95f, 0.82f), Contrast(0.1f))
        ROSE -> listOf(rgb(1.15f, 0.93f, 1.03f), Brightness(0.03f))
        MINT -> listOf(rgb(0.92f, 1.12f, 1.02f))
        TEAL -> listOf(rgb(0.82f, 1.05f, 1.12f), Contrast(0.12f))
        ARCTIC -> listOf(rgb(0.9f, 1.02f, 1.22f), Brightness(0.06f), saturation(-15f))
        NIGHT -> listOf(rgb(0.75f, 0.85f, 1.15f), Brightness(-0.08f))
        NEON -> listOf(saturation(60f), Contrast(0.2f))
        SOFT -> listOf(Contrast(-0.12f), Brightness(0.08f), saturation(8f))
        MUTED -> listOf(saturation(-35f))
        DRAMA -> listOf(saturation(-20f), Contrast(0.4f), Brightness(-0.04f))
        NEGATIVE -> listOf(RgbFilter.createInvertedFilter())
    }

    private fun saturation(amount: Float): Effect =
        HslAdjustment.Builder().adjustSaturation(amount).build()

    /** Blends the classic sepia matrix with the original colours. Column-major, as OpenGL expects. */
    private fun sepia(amount: Float = 1f): Effect {
        fun mix(tone: Float, identity: Float) = identity + (tone - identity) * amount
        val matrix = floatArrayOf(
            mix(0.393f, 1f), mix(0.349f, 0f), mix(0.272f, 0f), 0f,
            mix(0.769f, 0f), mix(0.686f, 1f), mix(0.534f, 0f), 0f,
            mix(0.189f, 0f), mix(0.168f, 0f), mix(0.131f, 1f), 0f,
            0f, 0f, 0f, 1f,
        )
        return RgbMatrix { _, _ -> matrix }
    }

    private fun rgb(r: Float, g: Float, b: Float): Effect =
        RgbAdjustment.Builder().setRedScale(r).setGreenScale(g).setBlueScale(b).build()
}

/** Zoom and reframing, applied once the clip has been fitted to the output frame. */
fun Clip.framing(): List<Effect> =
    if (zoom <= 1f) emptyList()
    else listOf(
        MatrixTransformation {
            Matrix().apply {
                postScale(zoom, zoom)
                // Frame coordinates run -1..1 with y pointing up.
                postTranslate(-panX * (zoom - 1), panY * (zoom - 1))
            }
        }
    )

/** Rotation and mirroring of one clip. Empty when the clip is untouched. */
fun Clip.transform(): List<Effect> =
    if (turns == 0 && !mirrored) emptyList()
    else listOf(
        ScaleAndRotateTransformation.Builder()
            .setScale(if (mirrored) -1f else 1f, 1f)
            .setRotationDegrees(((4 - turns) % 4) * 90f) // Media3 turns counter-clockwise
            .build()
    )

/** The chosen filter followed by any manual adjustments. */
fun Project.colorEffects(graded: Boolean = true): List<Effect> = buildList {
    addAll(filter.effects())
    if (brightness != 0f) add(Brightness(brightness))
    if (contrast != 0f) add(Contrast(contrast))
    if (saturation != 0f) add(HslAdjustment.Builder().adjustSaturation(saturation).build())
    if (graded) grade.effect()?.let(::add)
    if (enhance) {
        add(Contrast(0.06f))
        add(HslAdjustment.Builder().adjustSaturation(8f).build())
        add(Sharpen(0.6f))
    }
}

/** How a clip's picture is placed in the output frame. */
val Clip.layout: Int
    get() = if (fill) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP else Presentation.LAYOUT_SCALE_TO_FIT
