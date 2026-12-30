package com.baker.clipforge

import kotlin.math.log10
import kotlin.math.max

private const val WINDOW = SAMPLE_RATE / 50 // 20 ms
private const val WINDOW_MS = 20L

/**
 * The stretches of [samples] worth keeping once pauses of at least [minPauseMs] are taken out, with a
 * little air left either side of each. Null if talking and pausing cannot be told apart.
 */
fun spokenStretches(samples: FloatArray, minPauseMs: Long, padMs: Long = 150): List<LongRange>? {
    val count = samples.size / WINDOW
    if (count < 25) return null
    val level = FloatArray(count) { w ->
        var sum = 0f
        for (i in w * WINDOW until (w + 1) * WINDOW) sum += samples[i] * samples[i]
        10 * log10(sum / WINDOW + 1e-10f)
    }
    val sorted = level.sortedArray()
    val quiet = sorted[count / 10]
    val loud = sorted[count * 9 / 10]
    if (loud < -50f || loud - quiet < 12f) return null
    val threshold = max(quiet + (loud - quiet) * 0.3f, loud - 35f)

    val total = samples.size * 1000L / SAMPLE_RATE
    val kept = mutableListOf<LongRange>()
    var from = 0L
    var w = 0
    while (w < count) {
        if (level[w] > threshold) {
            w++
            continue
        }
        var end = w
        while (end < count && level[end] <= threshold) end++
        if ((end - w) * WINDOW_MS >= minPauseMs) {
            // No air is needed at the very start or end, where there is nothing on the other side.
            val cutFrom = if (w == 0) 0 else w * WINDOW_MS + padMs
            val cutTo = if (end == count) total else end * WINDOW_MS - padMs
            if (cutFrom > from) kept += from..cutFrom
            from = max(from, cutTo)
        }
        w = end
    }
    if (total > from) kept += from..total
    return kept
}

/** [clip] as one piece for each of [stretches], which are measured from the start of the clip. */
fun cutPauses(clip: Clip, stretches: List<LongRange>, newId: () -> Long): List<Clip> {
    val ranges = mutableListOf<LongRange>()
    for (stretch in stretches) {
        var start = clip.startMs + stretch.first
        var end = clip.startMs + stretch.last
        // Sound often stops a moment before the picture does.
        if (clip.endMs - end < 100) end = clip.endMs
        // A very short word still needs a clip long enough to be handled.
        if (end - start < MIN_CLIP_MS) {
            end = (start + MIN_CLIP_MS).coerceAtMost(clip.endMs)
            start = (end - MIN_CLIP_MS).coerceAtLeast(clip.startMs)
        }
        val last = ranges.lastOrNull()
        if (last != null && start <= last.last) ranges[ranges.lastIndex] = last.first..max(last.last, end)
        else ranges += start..end
    }
    if (ranges.isEmpty() || (ranges.size == 1 && ranges[0] == clip.startMs..clip.endMs)) return listOf(clip)
    return ranges.mapIndexed { i, r ->
        if (i == 0) clip.copy(startMs = r.first, endMs = r.last)
        else clip.copy(id = newId(), startMs = r.first, endMs = r.last, transition = Transition.NONE)
    }
}
