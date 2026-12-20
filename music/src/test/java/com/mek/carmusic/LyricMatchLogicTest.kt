package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricMatchLogicTest {
    private val query = LyricSearchQuery("晴天", "周杰伦", "叶惠美", 269_000L, "晴天.mp3")

    private fun candidate(
        id: String = "1",
        title: String = "晴天",
        artist: String = "周杰伦",
        album: String = "叶惠美",
        durationMs: Long = 269_000L,
        provider: LyricProviderId = LyricProviderId.NETEASE,
        synced: Boolean? = true,
        word: Boolean? = null,
    ) = LyricCandidate(provider, id, title, artist, album, durationMs, synced, word)

    @Test fun normalizesTitlesFullWidthCaseDecorationsAndTrackNumbers() {
        assertEquals("晴天", LyricMatchLogic.normalizeTitle("晴天 (Live)"))
        assertEquals("晴天", LyricMatchLogic.normalizeTitle("01. 晴天（原唱 周杰伦）"))
        assertEquals("lemon", LyricMatchLogic.normalizeTitle("ＬＥＭＯＮ"))
        assertEquals("晴天", LyricMatchLogic.normalizeTitle("  晴天 - Live  "))
        assertEquals("", LyricMatchLogic.canonical("《》！？"))
    }

    @Test fun originalBeatsCoverAndInstrumentalCandidatesAreFiltered() {
        val original = candidate(id = "1")
        val cover = candidate(id = "2", title = "晴天 (原唱 周杰伦)", artist = "RyaVocal")
        val instrumental = candidate(id = "3", title = "晴天 (伴奏)", artist = "周杰伦")
        val ranked = LyricMatchLogic.rank(query, listOf(cover, instrumental, original))
        assertEquals(listOf("1", "2"), ranked.map { it.remoteId })
        assertTrue(ranked[0].score > ranked[1].score)
        assertTrue(ranked[0].score >= 95)
    }

    @Test fun instrumentalQueryKeepsInstrumentalCandidates() {
        val instrumentalQuery = query.copy(title = "晴天 伴奏")
        val instrumental = candidate(id = "3", title = "晴天 (伴奏)")
        val ranked = LyricMatchLogic.rank(instrumentalQuery, listOf(instrumental, candidate(id = "1")))
        assertTrue(ranked.any { it.remoteId == "3" })
        assertFalse(LyricMatchLogic.rank(query, listOf(instrumental)).any { it.remoteId == "3" })
    }

    @Test fun durationDisambiguatesSameTitle() {
        val right = candidate(id = "1", durationMs = 269_000L)
        val wrong = candidate(id = "2", durationMs = 200_000L)
        val ranked = LyricMatchLogic.rank(query, listOf(wrong, right))
        assertEquals("1", ranked.first().remoteId)
        assertTrue(ranked.first().score > ranked.last().score + 10)
    }

    @Test fun artistVariantsAndSyncedPreferenceBreakTies() {
        val plain = candidate(id = "1", artist = "RyaVocal", synced = false)
        val combined = candidate(id = "2", artist = "周杰伦 / Jay Chou", synced = true)
        val exact = candidate(id = "3", artist = "周杰伦", synced = true)
        val ranked = LyricMatchLogic.rank(query, listOf(plain, combined, exact))
        assertEquals(listOf("3", "2", "1"), ranked.map { it.remoteId })
    }

    @Test fun keywordFallsBackToFileNameAndSupportsOverride() {
        assertEquals("晴天", LyricSearchQuery("未知曲目", "未知歌手", "未知专辑", fileName = "晴天.mp3").keyword)
        assertEquals("自定义关键词", query.copy(overrideKeyword = "自定义关键词").keyword)
        assertEquals("晴天 周杰伦 叶惠美", query.keyword)
    }

    @Test fun deduplicatesCandidatesAndPrefersSyncedWordTiming() {
        val duplicate = candidate(id = "1", synced = false)
        val word = candidate(id = "2", synced = true, word = true)
        val ranked = LyricMatchLogic.rank(query, listOf(duplicate, word, duplicate.copy(title = "晴天")))
        assertEquals(listOf("2", "1"), ranked.map { it.remoteId })
        assertEquals(2, ranked.size)
        assertEquals(100, ranked[0].score.coerceAtMost(100))
    }
}
