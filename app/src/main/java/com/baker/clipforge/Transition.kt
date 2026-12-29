package com.baker.clipforge

import kotlin.math.abs

/** How long a transition takes on each side of its cut. */
const val TRANSITION_MS = 300L
/** How long the outgoing picture stays for the transitions that mix two pictures. */
const val MIX_MS = 600L

/** [mixes] transitions show the last frame of the outgoing clip over the start of the next one. */
enum class Transition(val label: String, val mixes: Boolean = false) {
    NONE("None"),
    CROSSFADE("Crossfade", true),
    SMOOTH_ZOOM("Smooth zoom", true),
    SWIPE("Swipe", true),
    BLUR("Blur"),
    WHIP("Whip pan"),
    ZOOM("Zoom"),
    SPIN("Spin"),
    SLIDE("Slide"),
    DIP("Dip to black"),
    FLASH("Flash"),
}

/**
 * How the whole picture sits at one instant. [shift] is a fraction of the frame width, [turn] is in
 * clockwise degrees, [cover] is how strongly black or white lies over the picture, and [blur] runs
 * 0..1, sideways only when [sideways].
 */
data class Look(
    val scale: Float = 1f,
    val shift: Float = 0f,
    val turn: Float = 0f,
    val cover: Float = 0f,
    val white: Boolean = false,
    val blur: Float = 0f,
    val sideways: Boolean = false,
)

/** How the outgoing frame is drawn: [shift] is a fraction of the frame width. */
data class Outgoing(val alpha: Float = 1f, val shift: Float = 0f, val scale: Float = 1f)

private fun smooth(t: Float) = t * t * (3 - 2 * t)

/** [progress] runs 0..1 from the cut to the end of a mixing transition. */
fun Transition.outgoing(progress: Float): Outgoing {
    val e = smooth(progress.coerceIn(0f, 1f))
    return when (this) {
        Transition.CROSSFADE -> Outgoing(alpha = 1 - e)
        Transition.SMOOTH_ZOOM -> Outgoing(alpha = 1 - e, scale = 1 + 0.6f * e)
        Transition.SWIPE -> Outgoing(shift = -e)
        else -> Outgoing(alpha = 0f)
    }
}

/** How long the outgoing frame stays on clip [index], or 0 if that cut does not mix. */
fun Project.mixLength(index: Int): Long =
    if (index <= 0 || !clips[index].transition.mixes) 0
    else minOf(MIX_MS, clips[index].outputMs * 2 / 3)

/** Shared by preview and export so both move the same way. */
fun Project.lookAt(ms: Long): Look {
    var boundary = 0L
    for (i in 1 until clips.size) {
        boundary += clips[i - 1].outputMs
        val kind = clips[i].transition
        if (kind == Transition.NONE || kind.mixes) continue
        // Never longer than half of either neighbour, so two transitions cannot collide.
        val length = minOf(TRANSITION_MS, clips[i - 1].outputMs / 2, clips[i].outputMs / 2)
        val distance = ms - boundary
        if (abs(distance) >= length) continue
        val near = 1f - abs(distance).toFloat() / length
        val eased = near * near
        val side = if (distance < 0) 1f else -1f
        return when (kind) {
            Transition.BLUR -> Look(blur = smooth(near), scale = 1f + 0.08f * eased)
            Transition.WHIP -> Look(shift = -0.6f * eased * near * side, blur = smooth(near), sideways = true)
            Transition.DIP -> Look(cover = near)
            Transition.FLASH -> Look(cover = eased, white = true)
            Transition.ZOOM -> Look(scale = 1f + 0.8f * eased)
            Transition.SPIN -> Look(scale = 1f + 0.5f * eased, turn = 90f * eased * side)
            Transition.SLIDE -> Look(shift = -eased * side)
            else -> Look()
        }
    }
    return Look()
}
