package com.baker.clipforge

import android.net.Uri

const val OUT_WIDTH = 720
const val OUT_HEIGHT = 1280
const val MIN_CLIP_MS = 300L
const val FADE_MS = 250L

/** A recorded take, placed at [startMs] on the output timeline. */
data class Voice(val id: Long, val path: String, val startMs: Long, val durationMs: Long) {
    val endMs: Long get() = startMs + durationMs
}

data class Clip(
    val id: Long,
    val uri: Uri,
    val sourceMs: Long,
    val startMs: Long = 0,
    val endMs: Long = sourceMs,
    val speed: Float = 1f,
) {
    /** Length on the output timeline, after speed. */
    val outputMs: Long get() = ((endMs - startMs) / speed).toLong()
}

/** x/y are the centre of the text as a fraction of the frame; size is a fraction of frame width. */
data class TextItem(
    val id: Long,
    val text: String,
    val color: Int,
    val size: Float,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val startMs: Long = 0,
    val endMs: Long = Long.MAX_VALUE,
)

data class Project(
    val clips: List<Clip> = emptyList(),
    val texts: List<TextItem> = emptyList(),
    val filter: Filter = Filter.NONE,
    val music: Uri? = null,
    val originalMuted: Boolean = false,
    val musicVolume: Float = 0.8f,
    val voices: List<Voice> = emptyList(),
    val fades: Boolean = false,
) {
    val durationMs: Long get() = clips.sumOf { it.outputMs }
    fun offsetOf(index: Int): Long = clips.take(index).sumOf { it.outputMs }

    /** Picture brightness at [ms]: dips to 0 at the start, the end and every cut when fades are on. */
    fun brightnessAt(ms: Long): Float {
        if (!fades) return 1f
        var boundary = 0L
        var nearest = kotlin.math.abs(ms)
        for (clip in clips) {
            boundary += clip.outputMs
            nearest = minOf(nearest, kotlin.math.abs(ms - boundary))
        }
        return (nearest.toFloat() / FADE_MS).coerceIn(0f, 1f)
    }
}
