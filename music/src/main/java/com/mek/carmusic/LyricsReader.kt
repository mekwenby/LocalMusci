package com.mek.carmusic

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Parses local lyrics without changing the original file or guessing lossy encodings. */
object LyricsReader {
    const val MAX_BYTES = 2 * 1024 * 1024
    private const val CLOCK = """(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?"""
    private val timestamp = Regex("""\[$CLOCK]""")
    private val wordTime = Regex("""<$CLOCK>""")
    private const val SINGER = "男声|女生|男生|女声|合唱|男女合唱|男女合|男|女|合|male|female|both|duet|all|[mfab]"
    private val singerTag = Regex(
        """^\s*(?:[\[【(（]\s*($SINGER)\s*[\]】)）]\s*[:：]?|($SINGER)\s*[:：])\s*""",
        RegexOption.IGNORE_CASE,
    )
    private val offset = Regex("\\[offset:([+-]?\\d+)]", RegexOption.IGNORE_CASE)
    private val metadata = Regex("^\\[(?:ar|ti|al|by|re|ve|length|offset):.*]$", RegexOption.IGNORE_CASE)

    fun decode(bytes: ByteArray): String {
        require(bytes.size <= MAX_BYTES) { "歌词文件过大" }
        val (charset, skip) = when {
            bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> Charsets.UTF_8 to 3
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
            else -> null to 0
        }
        fun strict(cs: Charset): String = cs.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, skip, bytes.size - skip)).toString()
        return if (charset != null) strict(charset) else try { strict(Charsets.UTF_8) }
        catch (_: CharacterCodingException) { strict(Charset.forName("GB18030")) }
    }

    fun parse(bytes: ByteArray): Lyrics = parse(decode(bytes))

    fun parse(text: String): Lyrics {
        val clean = text.trim('\uFEFF', '\u0000', ' ', '\r', '\n')
        // Even a repeated enhanced timestamp cannot span more than two 999:59.999 clocks.
        val shift = (offset.find(clean)?.groupValues?.get(1)?.toLongOrNull() ?: 0L)
            .coerceIn(-120_000_000L, Long.MAX_VALUE - 120_000_000L)
        val lines = mutableListOf<LyricLine>()
        val plain = mutableListOf<String>()
        clean.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (timestamp.containsMatchIn(line)) {
                val times = timestamp.findAll(line).mapNotNull { clockMs(it) }.toList()
                if (times.isEmpty()) return@forEach
                val body = timestamp.replace(line, "").trim()
                val base = parseLine(body, times.first())
                // Repeated line tags reuse the first occurrence's relative word timing.
                // Bound expansion when a malformed line contains thousands of both types of tag.
                val useWords = base.words.size.toLong() * times.size <= MAX_BYTES / 8
                for (time in times) {
                    val delta = time - base.timeMs + shift
                    val words = when {
                        !useWords -> emptyList()
                        delta == 0L || base.words.isEmpty() -> base.words
                        else -> base.words.map { word ->
                            word.copy(timeMs = (word.timeMs + delta).coerceAtLeast(0L),
                                endMs = word.endMs?.let { (it + delta).coerceAtLeast(0L) })
                        }
                    }
                    lines.add(base.copy(timeMs = (time + shift).coerceAtLeast(0L), words = words))
                }
            } else if (line.isNotEmpty() && !metadata.matches(line)) plain.add(line)
        }
        return if (lines.isNotEmpty()) Lyrics(lines.sortedBy { it.timeMs }) else Lyrics(plainText = plain.joinToString("\n"))
    }

    private fun clockMs(tag: MatchResult): Long? {
        val seconds = tag.groupValues[2].toInt()
        if (seconds >= 60) return null
        val fraction = tag.groupValues[3].padEnd(3, '0').toLong()
        return tag.groupValues[1].toLong() * 60_000 + seconds * 1_000 + fraction
    }

    private fun parseLine(body: String, time: Long): LyricLine {
        val markers = mutableListOf<Pair<Int, Long>>()
        var removed = 0
        val visible = wordTime.replace(body) { tag ->
            val ms = clockMs(tag) ?: return@replace tag.value
            markers.add((tag.range.first - removed) to ms)
            removed += tag.value.length
            ""
        }
        val prefix = singerTag.find(visible)
        val singer = prefix?.let {
            when ((it.groups[1] ?: it.groups[2])!!.value.lowercase()) {
                "男", "男声", "男生", "m", "male", "a" -> LyricSinger.A
                "女", "女声", "女生", "f", "female", "b" -> LyricSinger.B
                else -> LyricSinger.BOTH
            }
        }
        val skip = prefix?.value?.length ?: visible.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val text = visible.substring(skip).trimEnd()
        val line = LyricLine(time, text, singer = singer)
        if (markers.isEmpty() || text.isEmpty()) return line

        val words = mutableListOf<LyricWord>()
        var start = 0
        var startMs = time
        fun addUntil(end: Int, endMs: Long?) {
            while (start < end && text[start].isWhitespace()) start++
            var stop = end
            while (stop > start && text[stop - 1].isWhitespace()) stop--
            if (stop > start) words.add(LyricWord(start, stop, startMs, endMs))
        }
        for ((position, ms) in markers) {
            val end = (position - skip).coerceIn(0, text.length)
            // Keep the readable lyric even if an enhanced LRC contains broken word timing.
            if (ms < startMs && end > 0) return line
            addUntil(end, ms)
            start = end
            startMs = maxOf(time, ms)
        }
        addUntil(text.length, null)
        return line.copy(words = words)
    }
}
