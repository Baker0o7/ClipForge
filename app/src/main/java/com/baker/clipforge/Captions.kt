package com.baker.clipforge

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import kotlin.math.ceil

/** [fixed] words came from a voiceover, which stays put when clips are edited. */
data class Word(val text: String, val startMs: Long, val endMs: Long, val fixed: Boolean = false)

/** One subtitle line on the output timeline. */
data class Caption(val id: Long, val words: List<Word>) {
    val startMs: Long get() = words.first().startMs
    val endMs: Long get() = words.last().endMs
    val text: String get() = words.joinToString(" ") { it.text }

    /** The word being spoken at [ms]; it stays lit until the next one starts. */
    fun wordAt(ms: Long): Int = words.indexOfLast { it.startMs <= ms }.coerceAtLeast(0)

    /** Replaces the wording, sharing the line's time between the new words by their length. */
    fun reworded(to: String): Caption? {
        val parts = to.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        if (parts == words.map { it.text }) return this
        if (parts.size == words.size) return copy(words = words.mapIndexed { i, w -> w.copy(text = parts[i]) })
        val total = parts.sumOf { it.length + 1 }
        var used = 0
        return copy(words = parts.map { part ->
            val from = startMs + (endMs - startMs) * used / total
            used += part.length + 1
            Word(part, from, startMs + (endMs - startMs) * used / total)
        })
    }
}

fun List<Caption>.at(ms: Long): Caption? = find { ms >= it.startMs && ms < it.endMs }

private const val MAX_WORDS = 4
private const val MAX_LETTERS = 28
private const val PAUSE_MS = 600L

/** Groups words into short lines, breaking at pauses and at the end of sentences. */
fun toCaptions(words: List<Word>, newId: () -> Long): List<Caption> {
    val lines = mutableListOf<MutableList<Word>>()
    for (word in words.sortedBy { it.startMs }) {
        val line = lines.lastOrNull()
        val last = line?.last()
        if (line == null || last == null || line.size >= MAX_WORDS ||
            line.sumOf { it.text.length + 1 } + word.text.length > MAX_LETTERS ||
            word.startMs - last.endMs > PAUSE_MS || last.text.last() in ".?!؟。"
        ) {
            lines += mutableListOf(word)
        } else {
            line += word
        }
    }
    return lines.map { Caption(newId(), it) }
}

/**
 * Moves captions to follow the video they belong to after the clips are cut, reordered or retimed.
 * Words whose part of the video has gone are dropped.
 */
fun retimeCaptions(before: Project, after: Project, newId: () -> Long): List<Caption> {
    fun offsets(p: Project): List<Pair<Clip, Long>> {
        var at = 0L
        return p.clips.map { clip -> (clip to at).also { at += clip.outputMs } }
    }
    val old = offsets(before)
    val new = offsets(after)

    fun move(word: Word): Word? {
        if (word.fixed) return word
        // The middle of the word decides which clip it belongs to.
        val middle = (word.startMs + word.endMs) / 2
        val (from, at) = old.lastOrNull { middle >= it.second } ?: return null
        val source = from.startMs + ((middle - at) * from.speed).toLong()
        // Stabilising and reframing swap in a new file that begins where the clip used to.
        val same = new.firstOrNull { it.first.id == from.id && it.first.uri != from.uri }
        val (to, offset, position) = if (same != null) {
            Triple(same.first, same.second, source - from.startMs + same.first.startMs)
        } else {
            val holding = new.filter { (c, _) -> c.uri == from.uri && source >= c.startMs && source < c.endMs }
            val (clip, start) = holding.firstOrNull { it.first.id == from.id } ?: holding.firstOrNull() ?: return null
            Triple(clip, start, source)
        }
        if (position < to.startMs || position >= to.endMs) return null
        val centre = offset + ((position - to.startMs) / to.speed).toLong()
        val half = ((word.endMs - word.startMs) * from.speed / to.speed / 2).toLong()
        val start = (centre - half).coerceAtLeast(offset)
        val end = (centre + half).coerceAtMost(offset + to.outputMs).coerceAtLeast(start + 1)
        return word.copy(startMs = start, endMs = end)
    }

    return before.captions.flatMap { caption ->
        // A line cut apart by the edit becomes separate lines.
        val runs = mutableListOf<MutableList<Word>>()
        for (word in caption.words.mapNotNull(::move)) {
            val last = runs.lastOrNull()?.last()
            if (last == null || word.startMs < last.startMs || word.startMs - last.endMs > 1000) {
                runs += mutableListOf(word)
            } else {
                runs.last() += word
            }
        }
        runs.mapIndexed { i, words -> Caption(if (i == 0) caption.id else newId(), words) }
    }.sortedBy { it.startMs }
}

fun srt(captions: List<Caption>): String {
    fun stamp(ms: Long) = "%02d:%02d:%02d,%03d".format(
        java.util.Locale.US, ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000,
    )
    return captions.sortedBy { it.startMs }.mapIndexed { i, c ->
        "${i + 1}\n${stamp(c.startMs)} --> ${stamp(c.endMs)}\n${c.text}\n"
    }.joinToString("\n")
}

/**
 * A caption line with one word picked out. Preview and export draw with this, so they match.
 * Android lays Arabic out right to left by itself.
 */
fun captionBitmap(caption: Caption, active: Int, textSize: Float, width: Int, highlight: Int): Bitmap {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        this.textSize = textSize
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setShadowLayer(textSize * 0.16f, 0f, textSize * 0.04f, android.graphics.Color.BLACK)
    }
    val span = SpannableString(caption.text)
    var from = 0
    caption.words.forEachIndexed { i, word ->
        if (i == active) {
            span.setSpan(
                ForegroundColorSpan(highlight), from, from + word.text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        from += word.text.length + 1
    }
    val pad = ceil(textSize * 0.25f).toInt()
    val room = (width - 2 * pad).coerceAtLeast(1)
    val wide = ceil(Layout.getDesiredWidth(span, paint)).toInt().coerceIn(1, room)
    val layout = StaticLayout.Builder.obtain(span, 0, span.length, paint, wide)
        .setAlignment(Layout.Alignment.ALIGN_CENTER)
        .build()
    val bitmap = Bitmap.createBitmap(wide + 2 * pad, layout.height + 2 * pad, Bitmap.Config.ARGB_8888)
    Canvas(bitmap).apply { translate(pad.toFloat(), pad.toFloat()); layout.draw(this) }
    return bitmap
}
