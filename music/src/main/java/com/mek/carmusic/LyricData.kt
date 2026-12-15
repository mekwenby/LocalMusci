package com.mek.carmusic

import java.text.BreakIterator
import java.util.Locale

private val bilingualDivider = Regex("""\||｜|\t+|\\n|\r?\n|\s/{1,2}\s""")
private const val PAIR_TOLERANCE_MS = 200L

private enum class Script { HAN, KANA, HANGUL, LATIN, OTHER, NONE }

/** Kana and Hangul distinguish mixed-script lyrics from their Han translations. */
private fun script(text: String): Script {
    var result = Script.NONE
    var i = 0
    while (i < text.length) {
        val c = text.codePointAt(i)
        i += Character.charCount(c)
        when (Character.UnicodeScript.of(c)) {
            Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> return Script.KANA
            Character.UnicodeScript.HANGUL -> return Script.HANGUL
            Character.UnicodeScript.HAN -> result = Script.HAN
            Character.UnicodeScript.LATIN -> if (result == Script.NONE) result = Script.LATIN
            else -> if (result == Script.NONE && Character.isLetter(c)) result = Script.OTHER
        }
    }
    return result
}

private fun LyricLine.withSubtitles(second: String, third: String = ""): LyricLine {
    // Both "original / translation / reading" and "original / reading / translation" occur.
    return if (third.isNotEmpty() && script(second) == Script.LATIN && script(third) == Script.HAN) {
        copy(translation = third, romanization = second)
    } else copy(translation = second, romanization = third)
}

private fun LyricLine.inlinePair(): LyricLine {
    if (translation.isNotEmpty() || romanization.isNotEmpty()) return this
    val pieces = bilingualDivider.split(text, limit = 3)
    if (pieces.size < 2 || pieces[0].isBlank() || pieces[1].isBlank()) return this
    val original = pieces[0].trimEnd()
    val kept = words.mapNotNull { word ->
        if (word.start >= original.length) null else word.copy(end = minOf(word.end, original.length))
    }
    return copy(text = original, words = kept)
        .withSubtitles(pieces[1].trim(), pieces.getOrNull(2).orEmpty().trim())
}

private fun LyricLine.canPair(next: LyricLine): Boolean {
    if (text.isBlank() || next.text.isBlank() || text == next.text) return false
    if (translation.isNotEmpty() || next.translation.isNotEmpty() ||
        romanization.isNotEmpty() || next.romanization.isNotEmpty()) return false
    if (singer != null && next.singer != null && singer != next.singer) return false
    val separation = next.timeMs - timeMs
    if (separation == 0L) return true
    if (separation !in 1..PAIR_TOLERANCE_MS) return false
    val a = script(text)
    val b = script(next.text)
    return a != Script.NONE && b != Script.NONE && (a == Script.HAN) != (b == Script.HAN)
}

/** Derive the bilingual timeline on mode change, leaving the original list intact for scrolling. */
fun Lyrics.paired(): Lyrics {
    if (!synced) return this
    val source = lines.map { it.inlinePair() }
    val result = ArrayList<LyricLine>(source.size)
    var i = 0
    while (i < source.size) {
        val original = source[i++]
        val next = source.getOrNull(i)
        val third = source.getOrNull(i + 1)
        // Do not steal the first half of an exact pair to make an approximate one.
        if (next == null || !original.canPair(next) ||
            (original.timeMs != next.timeMs && next.timeMs == third?.timeMs)) {
            result.add(original)
            continue
        }
        i++
        val reading = if (third != null && third.timeMs == original.timeMs &&
            original.canPair(third) && script(next.text) != script(third.text) &&
            (script(next.text) == Script.LATIN || script(third.text) == Script.LATIN)) {
            i++
            third.text
        } else ""
        result.add(original.withSubtitles(next.text, reading))
    }
    return copy(lines = result)
}

/**
 * Return measured spans when available. Otherwise distribute the line duration over visible
 * graphemes. Spaces and punctuation add a pause to the preceding sound instead of flashing.
 */
fun LyricLine.estimatedWordTimings(lineEndMs: Long): List<LyricWord> {
    if (text.isBlank()) return emptyList()
    if (words.isNotEmpty()) {
        return words.mapIndexed { index, w ->
            val end = w.endMs ?: words.getOrNull(index + 1)?.timeMs ?: lineEndMs
            w.copy(endMs = end.coerceAtLeast(w.timeMs))
        }
    }
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(text)
    val starts = ArrayList<Int>()
    val weights = ArrayList<Int>()
    var total = 0
    var i = iterator.first()
    while (i != BreakIterator.DONE) {
        val end = iterator.next()
        if (end == BreakIterator.DONE) break
        val c = text.codePointAt(i)
        // Older character iterators may expose a boundary inside a joined emoji.
        val flagPair = c in 0x1F1E6..0x1F1FF && starts.isNotEmpty() && i - starts.last() == 2 &&
            text.codePointAt(starts.last()) in 0x1F1E6..0x1F1FF
        val continuation = i > 0 && (c == 0x200D || text.codePointBefore(i) == 0x200D ||
            c in 0x1F3FB..0x1F3FF || c in 0xFE00..0xFE0F || flagPair)
        if (!continuation) {
            val sung = Character.isLetterOrDigit(c) || Character.getType(c) == Character.OTHER_SYMBOL.toInt()
            val weight = when {
                Character.isWhitespace(c) -> 2
                sung -> if (c < 128) 5 else 10
                else -> 6
            }
            if (starts.isEmpty() || sung) {
                starts.add(i)
                weights.add(weight)
            } else weights[weights.lastIndex] += weight
            total += weight
        }
        i = end
    }
    val duration = (lineEndMs - timeMs).coerceAtLeast(0L)
    var elapsed = 0
    var from = timeMs
    return List(starts.size) { j ->
        elapsed += weights[j]
        val to = timeMs + (duration / total) * elapsed + (duration % total) * elapsed / total
        LyricWord(starts[j], starts.getOrNull(j + 1) ?: text.length, from, to).also { from = to }
    }
}
