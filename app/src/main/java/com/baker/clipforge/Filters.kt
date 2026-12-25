@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.baker.clipforge

import androidx.media3.common.Effect
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter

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
