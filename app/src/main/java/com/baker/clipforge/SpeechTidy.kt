package com.baker.clipforge

private val FILLERS = setOf("um", "umm", "uhm", "uh", "uhh", "erm", "er", "hmm", "mm", "mmm", "ah", "eh", "امم", "اممم", "ممم")

/** Words that people double when they stumble. Others, such as "very very", are usually meant. */
private val STUMBLES = setOf("i", "a", "an", "the", "and", "but", "so", "to", "of", "we", "you", "it", "is", "in", "that")

private fun plain(word: Word) = word.text.lowercase().filter { it.isLetterOrDigit() }

/**
 * The stretches of the timeline taken up by filler words and by words said twice over, where the
 * first attempt is the one that goes.
 */
fun findStumbles(words: List<Word>): List<LongRange> {
    val said = words.filterNot { it.fixed }.sortedBy { it.startMs }
    val found = mutableListOf<LongRange>()
    val rest = said.filter { word ->
        val filler = plain(word) in FILLERS
        if (filler) found += word.startMs..word.endMs
        !filler
    }
    var i = 0
    while (i < rest.size) {
        // A phrase started again: up to four words, then the same ones straight after.
        val again = (4 downTo 1).firstOrNull { n ->
            i + 2 * n <= rest.size &&
                (0 until n).all { plain(rest[i + it]).isNotEmpty() && plain(rest[i + it]) == plain(rest[i + n + it]) } &&
                rest[i + n].startMs - rest[i + n - 1].endMs < 1500 &&
                (n > 1 || plain(rest[i]) in STUMBLES)
        }
        if (again != null) {
            found += rest[i].startMs..rest[i + again].startMs
            i += again
        } else {
            i++
        }
    }
    return found.sortedBy { it.first }
}

/** [clips] with those stretches of the timeline cut out. */
fun removeStretches(clips: List<Clip>, stretches: List<LongRange>, newId: () -> Long): List<Clip> {
    var at = 0L
    return clips.flatMap { clip ->
        val from = at
        val to = at + clip.outputMs
        at = to
        val kept = mutableListOf<LongRange>()
        var start = from
        for (cut in stretches.sortedBy { it.first }) {
            if (cut.last <= start || cut.first >= to) continue
            if (cut.first > start) kept += start..cut.first
            start = cut.last
        }
        if (start == from) return@flatMap listOf(clip)
        if (start < to) kept += start..to
        kept.mapNotNull { piece ->
            val begin = clip.startMs + ((piece.first - from) * clip.speed).toLong()
            val end = (clip.startMs + ((piece.last - from) * clip.speed).toLong()).coerceAtMost(clip.endMs)
            if (end - begin < MIN_CLIP_MS) null else clip.copy(startMs = begin, endMs = end)
        }.mapIndexed { i, piece ->
            if (i == 0) piece else piece.copy(id = newId(), transition = Transition.NONE)
        }
    }
}
