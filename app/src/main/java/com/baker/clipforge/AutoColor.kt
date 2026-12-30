package com.baker.clipforge

import android.content.Context
import android.graphics.Color
import android.media.MediaMetadataRetriever
import kotlin.math.ln
import kotlin.math.pow

/**
 * Tone curves that bring out the range of the footage, ease a colour cast and lift or calm the
 * middle tones. Worked out from a handful of frames. Null if no frame could be read.
 */
fun autoCurves(context: Context, clips: List<Clip>): List<List<Float>>? {
    val brightness = IntArray(256)
    val totals = LongArray(3)
    var pixels = 0L
    val each = (16 / clips.size.coerceAtLeast(1)).coerceIn(1, 6)
    for (clip in clips.take(16)) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, clip.uri)
            for (i in 0 until each) {
                val at = clip.startMs + (clip.endMs - clip.startMs) * (2 * i + 1) / (2 * each)
                val frame = r.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 160, 160) ?: continue
                val data = IntArray(frame.width * frame.height)
                frame.getPixels(data, 0, frame.width, 0, 0, frame.width, frame.height)
                for (c in data) {
                    val red = Color.red(c)
                    val green = Color.green(c)
                    val blue = Color.blue(c)
                    totals[0] += red.toLong()
                    totals[1] += green.toLong()
                    totals[2] += blue.toLong()
                    brightness[(red * 299 + green * 587 + blue * 114) / 1000]++
                }
                pixels += data.size
            }
        } catch (e: Exception) {
            // This clip is left out of the measurement.
        } finally {
            r.release()
        }
    }
    if (pixels == 0L) return null

    fun level(share: Double): Float {
        var seen = 0L
        for (v in 0..255) {
            seen += brightness[v]
            if (seen >= pixels * share) return v / 255f
        }
        return 1f
    }
    // Limited, so that a night shot is not turned into day.
    val black = level(0.01).coerceAtMost(0.12f)
    val white = level(0.99).coerceAtLeast(0.82f)
    val means = totals.map { (it.toFloat() / pixels / 255f).coerceAtLeast(0.02f) }
    val grey = 0.299f * means[0] + 0.587f * means[1] + 0.114f * means[2]
    val middle = ((grey - black) / (white - black)).coerceIn(0.05f, 0.95f)
    val target = middle + (0.45f - middle) * 0.35f
    val gamma = (ln(target) / ln(middle)).coerceIn(0.75f, 1.3f)

    val all = STRAIGHT.map { ((it - black) / (white - black)).coerceIn(0f, 1f).pow(gamma) }
    val channels = means.map { mean ->
        val gain = 1 + ((grey / mean).coerceIn(0.85f, 1.15f) - 1) * 0.5f
        STRAIGHT.map { (it * gain).coerceIn(0f, 1f) }
    }
    return listOf(all) + channels
}
