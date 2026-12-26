package com.baker.clipforge

import kotlin.math.abs
import kotlin.math.exp

/** A shrunken greyscale copy of one video frame. */
class Gray(val width: Int, val height: Int, val pixels: ByteArray) {
    operator fun get(x: Int, y: Int): Int = pixels[y * width + x].toInt() and 255
}

private const val BLOCK = 24
private const val RADIUS = 12

/**
 * How far the picture moved from [a] to [b], in pixels of the small frames. Nine patches are
 * matched separately and the median taken, so something moving through the shot is outvoted.
 */
fun shift(a: Gray, b: Gray): Pair<Float, Float> {
    if (a.width != b.width || a.height != b.height) return 0f to 0f
    val xs = mutableListOf<Float>()
    val ys = mutableListOf<Float>()
    val spanX = a.width - BLOCK - 2 * RADIUS
    val spanY = a.height - BLOCK - 2 * RADIUS
    if (spanX <= 0 || spanY <= 0) return 0f to 0f
    for (row in 0..2) for (col in 0..2) {
        val left = RADIUS + spanX * col / 2
        val top = RADIUS + spanY * row / 2
        if (flat(a, left, top)) continue
        val size = 2 * RADIUS + 1
        val cost = IntArray(size * size)
        var best = 0
        for (dy in -RADIUS..RADIUS) for (dx in -RADIUS..RADIUS) {
            var sum = 0
            for (y in top until top + BLOCK step 2) for (x in left until left + BLOCK step 2) {
                sum += abs(a[x, y] - b[x + dx, y + dy])
            }
            val i = (dy + RADIUS) * size + dx + RADIUS
            cost[i] = sum
            if (sum < cost[best]) best = i
        }
        val bx = best % size
        val by = best / size
        // A match on the edge of the search area is probably not a real match.
        if (bx == 0 || by == 0 || bx == size - 1 || by == size - 1) continue
        xs += bx - RADIUS + peak(cost[best - 1], cost[best], cost[best + 1])
        ys += by - RADIUS + peak(cost[best - size], cost[best], cost[best + size])
    }
    if (xs.size < 3) return 0f to 0f
    return xs.sorted()[xs.size / 2] to ys.sorted()[ys.size / 2]
}

/** Plain areas such as sky match anywhere, so they are left out. */
private fun flat(g: Gray, left: Int, top: Int): Boolean {
    var min = 255
    var max = 0
    for (y in top until top + BLOCK step 3) for (x in left until left + BLOCK step 3) {
        val v = g[x, y]
        if (v < min) min = v
        if (v > max) max = v
    }
    return max - min < 24
}

/** Fits a curve through three costs to place the minimum between pixels. */
private fun peak(before: Int, at: Int, after: Int): Float {
    val curve = before - 2 * at + after
    return if (curve <= 0) 0f else (0.5f * (before - after) / curve).coerceIn(-0.5f, 0.5f)
}

/**
 * Turns the camera's path into the correction for each frame: the gap between a smoothed path
 * and the real one, never larger than [limit].
 */
fun corrections(path: FloatArray, timesUs: LongArray, limit: Float): FloatArray =
    FloatArray(path.size) { i ->
        var sum = 0f
        var weight = 0f
        var j = i
        while (j >= 0 && timesUs[i] - timesUs[j] <= 1_000_000) {
            val w = gauss(timesUs[i] - timesUs[j])
            sum += path[j] * w
            weight += w
            j--
        }
        j = i + 1
        while (j < path.size && timesUs[j] - timesUs[i] <= 1_000_000) {
            val w = gauss(timesUs[j] - timesUs[i])
            sum += path[j] * w
            weight += w
            j++
        }
        (sum / weight - path[i]).coerceIn(-limit, limit)
    }

private fun gauss(deltaUs: Long): Float {
    val s = deltaUs / 400_000f
    return exp(-0.5f * s * s)
}
