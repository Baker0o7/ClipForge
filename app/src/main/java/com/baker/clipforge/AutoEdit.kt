package com.baker.clipforge

import android.content.Context
import android.graphics.Color
import android.media.MediaMetadataRetriever
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

enum class EditStyle(val label: String, val about: String) {
    TALKING("Talking", "Cuts pauses, punches in on every other cut, adds captions"),
    HIGHLIGHTS("Highlights", "Picks the liveliest, sharpest moments and cuts them to your music"),
    CINEMATIC("Cinematic", "Keeps your story, with soft crossfades and a film look"),
}

data class AutoOptions(
    val style: EditStyle,
    val captions: Boolean,
    val vertical: Boolean,
    /** How long a highlights video should be. */
    val lengthMs: Long = 30_000,
)

/** How good the picture is at moments through a clip, [stepMs] apart. */
class Scores(val stepMs: Long, val values: FloatArray)

/**
 * Looks at frames of [clip] and marks each for detail (in focus), movement and being well lit.
 * Not for the main thread.
 */
fun scoreClip(context: Context, clip: Clip, onFrame: () -> Unit): Scores {
    val length = clip.endMs - clip.startMs
    val step = maxOf(500L, length / 60)
    val count = (length / step).toInt().coerceAtLeast(1)
    val values = FloatArray(count)
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, clip.uri)
        var last: IntArray? = null
        for (i in 0 until count) {
            onFrame()
            val at = clip.startMs + i * step + step / 2
            val frame = retriever.getScaledFrameAtTime(
                at.coerceAtMost(clip.endMs - 50) * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 96, 96
            ) ?: continue
            val w = frame.width
            val h = frame.height
            val pixels = IntArray(w * h).also { frame.getPixels(it, 0, w, 0, 0, w, h) }
            val luma = IntArray(w * h) {
                val c = pixels[it]
                (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            }
            var detail = 0L
            var lost = 0
            for (y in 0 until h - 1) for (x in 0 until w - 1) {
                val p = y * w + x
                detail += abs(luma[p] - luma[p + 1]) + abs(luma[p] - luma[p + w])
                if (luma[p] < 16 || luma[p] > 240) lost++
            }
            val before = last
            var motion = 0L
            if (before != null && before.size == luma.size) for (p in luma.indices) motion += abs(luma[p] - before[p])
            last = luma
            val area = (w * h).toFloat()
            // Some movement is good; a wild swing of the camera is not better still.
            values[i] = minOf(detail / area / 20f, 1.5f) + minOf(motion / area / 20f, 1f) - 1.5f * lost / area
        }
    } catch (e: Exception) {
        // With nothing to judge by, every moment counts the same.
    } finally {
        retriever.release()
    }
    return Scores(step, values)
}

/** Up to [count] stretches of [shotMs] that do not overlap, the best first, as offsets into the clip. */
fun bestShots(scores: Scores, clipMs: Long, shotMs: Long, count: Int): List<LongRange> {
    if (clipMs <= shotMs) return listOf(0L..clipMs)
    val starts = 0..((clipMs - shotMs) / 250).toInt()
    fun worth(start: Long): Float {
        var sum = 0f
        var n = 0
        var t = start
        while (t < start + shotMs) {
            sum += scores.values[(t / scores.stepMs).toInt().coerceIn(0, scores.values.size - 1)]
            n++
            t += 250
        }
        // The very start and end of a recording are usually someone reaching for the button.
        val edge = if (start < 500 || start + shotMs > clipMs - 500) 0.15f else 0f
        return sum / n - edge
    }
    val ranked = starts.map { it * 250L }.sortedByDescending(::worth)
    val taken = mutableListOf<LongRange>()
    for (start in ranked) {
        if (taken.size == count) break
        if (taken.none { start < it.last && it.first < start + shotMs }) taken += start..(start + shotMs)
    }
    return taken
}

/** Shots from across [clips], in the order they were filmed, adding up to about [lengthMs]. */
fun highlights(clips: List<Clip>, scores: List<Scores>, lengthMs: Long, shotMs: Long, newId: () -> Long): List<Clip> {
    val total = clips.sumOf { it.outputMs }.coerceAtLeast(1)
    val wanted = ceil(lengthMs.toDouble() / shotMs).toInt().coerceAtLeast(1)
    return clips.flatMapIndexed { i, clip ->
        // Longer clips give more shots, and every clip gives at least one.
        val share = (wanted * clip.outputMs.toDouble() / total).roundToInt().coerceAtLeast(1)
        val length = clip.endMs - clip.startMs
        val source = (shotMs * clip.speed).toLong()
        bestShots(scores[i], length, source, share).sortedBy { it.first }.mapIndexed { n, range ->
            clip.copy(
                id = if (n == 0) clip.id else newId(),
                startMs = clip.startMs + range.first,
                endMs = (clip.startMs + range.last).coerceAtMost(clip.endMs),
                transition = Transition.NONE,
            )
        }
    }
}

/** A transition on every other cut, taking turns, so that it does not grow tiresome. */
fun withTransitions(clips: List<Clip>): List<Clip> {
    val kinds = listOf(Transition.CROSSFADE, Transition.SMOOTH_ZOOM, Transition.SWIPE, Transition.BLUR)
    return clips.mapIndexed { i, c -> c.copy(transition = if (i > 0 && i % 2 == 0) kinds[(i / 2 - 1) % kinds.size] else Transition.NONE) }
}

/** Moves closer on every other piece, which hides a jump cut. */
fun withPunchIns(clips: List<Clip>): List<Clip> =
    clips.mapIndexed { i, c -> if (i % 2 == 1 && c.zoom <= 1f) c.copy(zoom = 1.18f, panX = 0f, panY = -0.15f) else c }
