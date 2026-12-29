package com.baker.clipforge

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

private const val HOP = 256
private const val HOP_MS = HOP * 1000.0 / SAMPLE_RATE

/**
 * Finds the beat in a piece of music: how sharply the sound gets louder at each moment, then the
 * most regular spacing of those jumps, then one beat per spacing, pulled onto the nearest jump.
 * Returns times in milliseconds, or nothing for sound without a steady pulse.
 */
fun findBeats(samples: FloatArray): List<Long> {
    val frames = samples.size / HOP
    if (frames < 120) return emptyList()
    val onset = FloatArray(frames)
    var low = 0f
    var lastAll = 0.0
    var lastLow = 0.0
    for (f in 0 until frames) {
        var all = 0f
        var bass = 0f
        for (i in f * HOP until (f + 1) * HOP) {
            val s = samples[i]
            // A simple low pass, so that drums count even under busy music.
            low += 0.06f * (s - low)
            all += s * s
            bass += low * low
        }
        val a = ln(1.0 + 1000.0 * all / HOP)
        val b = ln(1.0 + 1000.0 * bass / HOP)
        if (f > 0) onset[f] = (max(0.0, a - lastAll) + max(0.0, b - lastLow)).toFloat()
        lastAll = a
        lastLow = b
    }
    val mean = onset.average().toFloat()
    if (mean < 1e-4f) return emptyList()
    val level = FloatArray(frames) { onset[it] - mean }

    // 60 to 200 beats a minute, gently preferring the middle of that range.
    val shortest = (300 / HOP_MS).toInt()
    val longest = (1000 / HOP_MS).toInt()
    val score = FloatArray(longest + 2)
    for (lag in shortest - 1..longest + 1) {
        var sum = 0f
        for (i in lag until frames) sum += level[i] * level[i - lag]
        score[lag] = sum / (frames - lag)
    }
    fun weighted(lag: Int): Double {
        val octaves = ln(lag * HOP_MS / 500.0) / ln(2.0)
        // The neighbours count too, as a beat rarely falls on a whole number of steps.
        return (score[lag] + 0.5 * (score[lag - 1] + score[lag + 1])) * kotlin.math.exp(-0.5 * octaves * octaves)
    }
    val best = (shortest..longest).maxByOrNull(::weighted) ?: return emptyList()
    if (weighted(best) <= 0) return emptyList()
    val curve = score[best - 1] - 2 * score[best] + score[best + 1]
    val period = best + if (curve < 0) (0.5f * (score[best - 1] - score[best + 1]) / curve).coerceIn(-0.5f, 0.5f) else 0f

    // Where the first beat sits: the starting point whose beats gather the most onsets.
    val start = (0 until best).maxByOrNull { from ->
        var at = from.toFloat()
        var sum = 0f
        while (at < frames) {
            sum += onset[at.toInt()]
            at += period
        }
        sum
    } ?: 0

    val beats = ArrayList<Long>()
    var at = start.toFloat()
    val reach = max(1, (period * 0.12f).roundToInt())
    while (at < frames) {
        val centre = at.roundToInt()
        var peak = centre.coerceIn(0, frames - 1)
        for (i in max(0, centre - reach)..minOf(frames - 1, centre + reach)) {
            if (onset[i] - abs(i - centre) * 0.01f > onset[peak] - abs(peak - centre) * 0.01f) peak = i
        }
        // Follow the music when there is a clear hit, otherwise keep time.
        if (onset[peak] > mean * 2) at = peak.toFloat()
        beats += (at * HOP_MS).toLong()
        at += period
    }
    return beats
}

/** Beats a minute, from the middle gap between beats. */
fun tempo(beats: List<Long>): Int {
    if (beats.size < 2) return 0
    val gaps = beats.zipWithNext { a, b -> b - a }.sorted()
    return (60_000.0 / gaps[gaps.size / 2]).roundToInt()
}

/** Where the beats fall on the video's timeline up to [untilMs], with the song starting and looping as it plays. */
fun Project.beatTimes(untilMs: Long = durationMs): List<Long> {
    if (music == null) return emptyList()
    val loop = songMs - musicStartMs
    if (loop <= 0) return emptyList()
    val inLoop = beats.filter { it >= musicStartMs }.map { it - musicStartMs }
    if (inLoop.isEmpty()) return emptyList()
    val times = ArrayList<Long>()
    var base = 0L
    while (base <= untilMs) {
        for (t in inLoop) if (base + t <= untilMs) times += base + t
        base += loop
    }
    return times
}

/**
 * Changes clip lengths so that the cuts land on beats. With [every] null each cut moves to the
 * nearest beat; otherwise each clip lasts that many beats. A clip with no video to spare for the
 * next beat is left as it is.
 */
fun syncToBeats(project: Project, every: Int?): List<Clip> {
    fun room(clip: Clip) = ((clip.sourceMs - clip.startMs) / clip.speed).toLong()
    val beats = project.beatTimes(project.clips.sumOf(::room))
    var at = 0L
    return project.clips.map { clip ->
        val fits = beats.filter { it - at >= MIN_CLIP_MS && it - at <= room(clip) }
        val end = if (every == null) {
            fits.minByOrNull { abs(it - at - clip.outputMs) }
        } else {
            beats.filter { it > at + 60 }.getOrNull(every - 1)?.takeIf { it in fits } ?: fits.lastOrNull()
        }
        val synced = if (end == null) clip else {
            val length = kotlin.math.ceil((end - at) * clip.speed.toDouble()).toLong()
            clip.copy(endMs = (clip.startMs + length).coerceAtMost(clip.sourceMs))
        }
        at += synced.outputMs
        synced
    }
}
