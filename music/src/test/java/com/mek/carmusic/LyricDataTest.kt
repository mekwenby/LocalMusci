package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricDataTest {
    @Test fun repeatedEnhancedLinesShiftAllTimesAndKeepUtf16Ranges() {
        val lines = LyricsReader.parse(
            "[offset:-100]\n[00:01.00][00:10.00]男：<00:01.20>星✨ <00:01.75>🌙光<00:02.450>"
        ).lines
        assertEquals(listOf(900L, 9900L), lines.map { it.timeMs })
        assertEquals("星✨ 🌙光", lines.first().text)
        assertEquals(LyricSinger.A, lines.first().singer)
        assertEquals(listOf(LyricWord(0, 2, 1100, 1650), LyricWord(3, 6, 1650, 2350)), lines.first().words)
        assertEquals(10_650L, lines.last().words.last().timeMs)
        assertEquals(11_350L, lines.last().words.last().endMs)
    }

    @Test fun explicitWordEndsAndPausesSurviveFallback() {
        val line = LyricsReader.parse("[00:02]雨<00:02.6><00:03>停").lines.single()
        assertNull(line.words.last().endMs)
        assertEquals(listOf(LyricWord(0, 1, 2000, 2600), LyricWord(1, 2, 3000, 4300)),
            line.estimatedWordTimings(4300))
    }

    @Test fun invalidSequenceFallsBackToTheReadableLine() {
        val line = LyricsReader.parse("[00:02]<00:03>走<00:02>吧").lines.single()
        assertEquals("走吧", line.text)
        assertTrue(line.words.isEmpty())
        assertEquals(2, line.estimatedWordTimings(3000).size)
    }

    @Test fun singerPrefixesAreExplicitAndOnlyParsedAtTheStart() {
        val tags = listOf("M:", "女：", "合唱：", "[男]", "【F】", "（合）", "A：", "B:", "duet:")
        tags.forEachIndexed { i, prefix ->
            val line = LyricsReader.parse("[00:01]<00:01>$prefix 光<00:02>").lines.single()
            assertEquals(prefix, LyricSinger.entries[i % 3], line.singer)
            assertEquals("光", line.text)
            assertEquals(LyricWord(0, 1, 1000, 2000), line.words.single())
        }
        val plain = LyricsReader.parse("[00:01]合上双眼\n[00:02]Maybe: a dream")
        assertTrue(plain.lines.all { it.singer == null })
        assertEquals("合上双眼", plain.lines.first().text)
    }

    @Test fun bilingualTimelineIsSeparateAndPreservesAReadingInEitherOrder() {
        val lyrics = LyricsReader.parse(
            "[00:02]星の音\n[00:02]hoshi no oto\n[00:02]星星的声音\n" +
                "[00:04]やさしい風\n[00:04]温柔的风\n[00:04]yasashii kaze"
        )
        val paired = lyrics.paired()
        assertEquals(6, lyrics.lines.size)
        assertTrue(lyrics.lines.all { it.translation.isEmpty() })
        assertEquals(listOf("星の音", "やさしい風"), paired.lines.map { it.text })
        assertEquals(listOf("星星的声音", "温柔的风"), paired.lines.map { it.translation })
        assertEquals(listOf("hoshi no oto", "yasashii kaze"), paired.lines.map { it.romanization })
        assertEquals(0, paired.currentIndex(3999))
        assertEquals(1, paired.currentIndex(4000))
        assertEquals(paired, paired.paired())
    }

    @Test fun nearPairingAvoidsDuetsRapidLinesAndTheNextExactPair() {
        val lyrics = LyricsReader.parse(
            "[00:01]With you\n[00:01.08]与你\n[00:02]男：我\n[00:02]女：你\n" +
                "[00:03]风\n[00:03.1]雨\n[00:03.2]Wind\n[00:03.2]微风\n[00:04]Solo"
        ).paired()
        assertEquals(listOf("With you", "我", "你", "风", "雨", "Wind", "Solo"), lyrics.lines.map { it.text })
        assertEquals("与你", lyrics.lines.first().translation)
        assertEquals("微风", lyrics.lines[5].translation)
        assertTrue(lyrics.lines.last().translation.isEmpty())
    }

    @Test fun inlineTranslationsClipOnlyTheDerivedWordRanges() {
        val lines = LyricsReader.parse("[00:01]<00:01>空へ<00:02> | 向天空 | sora e\n[00:03]Rain / 雨")
        val paired = lines.paired()
        assertEquals("空へ | 向天空 | sora e", lines.lines.first().text)
        assertEquals(LyricLine(1000, "空へ", listOf(LyricWord(0, 2, 1000, 2000)),
            translation = "向天空", romanization = "sora e"), paired.lines.first())
        assertEquals("雨", paired.lines.last().translation)
        val plain = Lyrics(plainText = "Only text")
        assertSame(plain, plain.paired())
    }

    @Test fun inferredTimingKeepsJoinedGraphemesAndAccentsWhole() {
        val line = LyricLine(1_000, "灯，光👩🏽‍🚀e\u0301🇨🇳")
        val spans = line.estimatedWordTimings(5_000)
        assertEquals(listOf("灯，", "光", "👩🏽‍🚀", "e\u0301", "🇨🇳"), spans.map { line.text.substring(it.start, it.end) })
        assertEquals(1_000L, spans.first().timeMs)
        assertEquals(5_000L, spans.last().endMs)
        assertTrue(spans[0].endMs!! - spans[0].timeMs > spans[1].endMs!! - spans[1].timeMs)
        assertTrue(spans.zipWithNext().all { (a, b) -> a.endMs == b.timeMs })
        assertTrue(LyricLine(0, "  ").estimatedWordTimings(0).isEmpty())
    }
}
