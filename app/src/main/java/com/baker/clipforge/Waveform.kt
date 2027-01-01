package com.baker.clipforge

import android.content.Context
import android.net.Uri
import android.util.LruCache
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** How much of a file each loudness value covers. */
const val PEAK_MS = 50L

/** The sound is decoded whole, so longer files are left without a waveform rather than risk memory. */
private const val LONGEST_MS = 5 * 60_000L

private val cache = object : LruCache<Uri, FloatArray>(200_000) {
    override fun sizeOf(key: Uri, value: FloatArray) = value.size.coerceAtLeast(1)
}

/** One file at a time: each needs a decoder and a fair amount of memory. */
private val turn = Mutex()

/**
 * The loudness of the whole of [uri], from 0 to 1 against its loudest moment, one value every
 * [PEAK_MS]. Empty if it is silent, has no sound, or is too long.
 */
suspend fun peaks(context: Context, uri: Uri, sourceMs: Long): FloatArray {
    cache.get(uri)?.let { return it }
    if (sourceMs > LONGEST_MS) return FloatArray(0)
    return turn.withLock {
        cache.get(uri) ?: withContext(Dispatchers.Default) {
            val result = try {
                decodeMono(context, uri, 0, sourceMs)?.let(::loudness) ?: FloatArray(0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // The timeline works just as well without it.
                FloatArray(0)
            }
            result.also { cache.put(uri, it) }
        }
    }
}

private fun loudness(samples: FloatArray): FloatArray {
    val window = (SAMPLE_RATE * PEAK_MS / 1000).toInt()
    val peaks = FloatArray(samples.size / window) { w ->
        var peak = 0f
        for (i in w * window until (w + 1) * window) peak = maxOf(peak, abs(samples[i]))
        peak
    }
    val top = peaks.maxOrNull() ?: 0f
    if (top < 0.01f) return FloatArray(0)
    // The square root lifts quiet speech so that it can still be seen.
    return FloatArray(peaks.size) { sqrt(peaks[it] / top) }
}
