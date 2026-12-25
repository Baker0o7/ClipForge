@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import androidx.media3.common.Effect
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.ScaleAndRotateTransformation

/** Shared by preview and export so both look the same. */
enum class Filter(val label: String) {
    NONE("Original"), MONO("Mono"), WARM("Warm"), COOL("Cool"),
    VIVID("Vivid"), BRIGHT("Bright"), PUNCH("Punch"), FADE("Fade");

    fun effects(): List<Effect> = when (this) {
        NONE -> emptyList()
        MONO -> listOf(RgbFilter.createGrayscaleFilter())
        WARM -> listOf(rgb(1.15f, 1.03f, 0.88f))
        COOL -> listOf(rgb(0.9f, 1.0f, 1.15f))
        VIVID -> listOf(HslAdjustment.Builder().adjustSaturation(35f).build())
        BRIGHT -> listOf(Brightness(0.1f))
        PUNCH -> listOf(Contrast(0.25f))
        FADE -> listOf(Contrast(-0.2f), Brightness(0.05f))
    }

    private fun rgb(r: Float, g: Float, b: Float): Effect =
        RgbAdjustment.Builder().setRedScale(r).setGreenScale(g).setBlueScale(b).build()
}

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
fun Project.colorEffects(): List<Effect> = buildList {
    addAll(filter.effects())
    if (brightness != 0f) add(Brightness(brightness))
    if (contrast != 0f) add(Contrast(contrast))
    if (saturation != 0f) add(HslAdjustment.Builder().adjustSaturation(saturation).build())
}

/** How a clip's picture is placed in the output frame. */
val Clip.layout: Int
    get() = if (fill) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP else Presentation.LAYOUT_SCALE_TO_FIT
