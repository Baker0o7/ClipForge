package com.baker.clipforge

import kotlin.math.abs

/** How long a transition takes on each side of its cut. */
const val TRANSITION_MS = 300L

enum class Transition(val label: String) {
    NONE("None"),
    DIP("Dip to black"),
    FLASH("Flash"),
    ZOOM("Zoom"),
    SPIN("Spin"),
    SLIDE("Slide"),
}

/**
 * How the whole picture sits at one instant. [shift] is a fraction of the frame width, [turn] is in
 * clockwise degrees, and [cover] is how strongly black or white lies over the picture.
 */
data class Look(
    val scale: Float = 1f,
    val shift: Float = 0f,
    val turn: Float = 0f,
    val cover: Float = 0f,
    val white: Boolean = false,
)

/** Shared by preview and export so both move the same way. */
fun Project.lookAt(ms: Long): Look {
    var boundary = 0L
    for (i in 1 until clips.size) {
        boundary += clips[i - 1].outputMs
        val kind = clips[i].transition
        if (kind == Transition.NONE) continue
        // Never longer than half of either neighbour, so two transitions cannot collide.
        val length = minOf(TRANSITION_MS, clips[i - 1].outputMs / 2, clips[i].outputMs / 2)
        val distance = ms - boundary
        if (abs(distance) >= length) continue
        val near = 1f - abs(distance).toFloat() / length
        val eased = near * near
        val side = if (distance < 0) 1f else -1f
        return when (kind) {
            Transition.NONE -> Look()
            Transition.DIP -> Look(cover = near)
            Transition.FLASH -> Look(cover = eased, white = true)
            Transition.ZOOM -> Look(scale = 1f + 0.8f * eased)
            Transition.SPIN -> Look(scale = 1f + 0.5f * eased, turn = 90f * eased * side)
            Transition.SLIDE -> Look(shift = -eased * side)
        }
    }
    return Look()
}
