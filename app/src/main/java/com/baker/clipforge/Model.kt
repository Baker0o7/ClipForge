package com.baker.clipforge

import android.net.Uri

const val OUT_WIDTH = 720
const val OUT_HEIGHT = 1280
const val MIN_CLIP_MS = 300L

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
) {
    val durationMs: Long get() = clips.sumOf { it.outputMs }
    fun offsetOf(index: Int): Long = clips.take(index).sumOf { it.outputMs }
}
