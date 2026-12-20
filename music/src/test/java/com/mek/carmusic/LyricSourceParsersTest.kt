package com.mek.carmusic

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class LyricSourceParsersTest {
    @Test fun parsesNetEaseSearchAndRelativeUrlsStayOutOfTheModel() {
        val json = JSONObject().put(
            "result",
            JSONObject().put(
                "songs",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", 260499608L)
                            .put("name", "晴天")
                            .put("duration", 269738L)
                            .put("artists", JSONArray().put(JSONObject().put("name", "周杰伦")))
                            .put("album", JSONObject().put("name", "叶惠美")),
                    )
                    .put(JSONObject().put("id", 0).put("name", "无效")),
            ),
        ).toString()
        val result = NetEaseLyrics.parseSearch(json)
        assertEquals(1, result.size)
        val song = result.single()
        assertEquals(LyricProviderId.NETEASE, song.provider)
        assertEquals("260499608", song.remoteId)
        assertEquals("晴天", song.title)
        assertEquals("周杰伦", song.artist)
        assertEquals("叶惠美", song.album)
        assertEquals(269738L, song.durationMs)
        assertTrue(song.hasSynced == true)
    }

    @Test fun mergesNetEaseTranslationAtSameTimestampForBilingualModes() {
        val lrc = "[00:01.00]夢ならば\n[00:05.50]まだ夢にみる"
        val translation = "[00:01.05]如果那是梦\n[00:05.50]仍在梦中"
        val json = JSONObject()
            .put("lrc", JSONObject().put("lyric", lrc))
            .put("tlyric", JSONObject().put("lyric", translation))
            .toString()
        val result = NetEaseLyrics.parseFetch(json, includeTranslation = true)
        assertTrue(result.hasTranslation)
        assertFalse(result.hasWordTiming)
        val parsed = LyricsReader.parse(result.lrc)
        assertEquals(listOf("夢ならば", "如果那是梦", "まだ夢にみる", "仍在梦中"), parsed.lines.map { it.text })
        assertEquals(listOf(1_000L, 1_000L, 5_500L, 5_500L), parsed.lines.map { it.timeMs })
        val paired = parsed.paired()
        assertEquals("如果那是梦", paired.lines[0].translation)
        assertEquals("仍在梦中", paired.lines[1].translation)

        val withoutTranslation = NetEaseLyrics.parseFetch(json, includeTranslation = false)
        assertFalse(withoutTranslation.hasTranslation)
        assertEquals(2, LyricsReader.parse(withoutTranslation.lrc).lines.size)
    }

    @Test fun convertsNetEaseJsonLinesToStandardLrc() {
        val jsonLines = """
            {"t":-1000,"c":[{"tx":"作词: "},{"tx":"周杰伦"}]}
            {"t":850,"c":[{"tx":"夢"},{"tx":"なら"}]}
        """.trimIndent()
        val json = JSONObject().put("lrc", JSONObject().put("lyric", jsonLines)).toString()
        val result = NetEaseLyrics.parseFetch(json, includeTranslation = false)
        assertEquals("[00:00.85]夢なら", result.lrc)
        assertEquals(listOf("夢なら"), LyricsReader.parse(result.lrc).lines.map { it.text })
    }

    @Test fun parsesMixedNetEaseJsonCreditsAndClassicLrcLines() {
        val mixed = """
            {"t":0,"c":[{"tx":"作词: "},{"tx":"周杰伦"}]}
            {"t":1000,"c":[{"tx":"作曲: 周杰伦"}]}
            [00:28.95]故事的小黄花
            [00:32.38]从出生那年就飘着
        """.trimIndent()
        val json = JSONObject().put("lrc", JSONObject().put("lyric", mixed)).toString()
        val result = NetEaseLyrics.parseFetch(json, includeTranslation = false)
        val parsed = LyricsReader.parse(result.lrc)
        assertEquals(
            listOf("作词: 周杰伦", "作曲: 周杰伦", "故事的小黄花", "从出生那年就飘着"),
            parsed.lines.map { it.text },
        )
        assertEquals(listOf(0L, 1000L, 28950L, 32380L), parsed.lines.map { it.timeMs })
    }

    @Test fun convertsNetEaseYrcWordTimingsToEnhancedLrc() {
        val yrc = "[830,4980](830,380,0)夢(1210,330,0)な(1540,200,0)ら"
        val json = JSONObject().put("yrc", JSONObject().put("lyric", yrc)).toString()
        val result = NetEaseLyrics.parseFetch(json, includeTranslation = false)
        assertTrue(result.hasWordTiming)
        assertTrue(result.lrc.contains("[00:00.83]<00:00.83>夢<00:01.21>な<00:01.54>ら"))
        val parsed = LyricsReader.parse(result.lrc)
        assertEquals(1, parsed.lines.size)
        assertEquals("夢なら", parsed.lines[0].text)
        assertEquals(830L, parsed.lines[0].timeMs)
        assertEquals(listOf(830L, 1210L, 1540L), parsed.lines[0].words.map { it.timeMs })
    }

    @Test fun yrcUsesYtlrcTranslationAndFallsBackWhenMissing() {
        val json = JSONObject()
            .put("yrc", JSONObject().put("lyric", "[830,4980](830,380,0)夢(1210,330,0)なら"))
            .put("lrc", JSONObject().put("lyric", "[00:00.83]夢なら"))
            .put("ytlrc", JSONObject().put("lyric", "[00:00.83]如果那是梦"))
            .toString()
        val result = NetEaseLyrics.parseFetch(json, includeTranslation = true)
        assertTrue(result.hasWordTiming)
        assertTrue(result.hasTranslation)
        assertEquals("如果那是梦", LyricsReader.parse(result.lrc).paired().lines[0].translation)
    }

    @Test fun rejectsEmptyOrMalformedNetEaseLyrics() {
        assertTrue(runCatching { NetEaseLyrics.parseFetch("{}", true) }.isFailure)
        assertTrue(runCatching { NetEaseLyrics.parseSearch("not json") }.isFailure)
    }

    @Test fun parsesKugouSearchAndPlainLrc() {
        val search = JSONObject().put(
            "data",
            JSONObject().put(
                "info",
                JSONArray().put(
                    JSONObject()
                        .put("hash", "b3a52a7a958bf0aed0ebfba2e9a818b7")
                        .put("duration", 269L)
                        .put("songname", "晴天")
                        .put("singername", "周杰伦")
                        .put("album_name", "叶惠美")
                        .put("filename", "周杰伦 - 晴天"),
                ),
            ),
        ).toString()
        val candidate = KugouLyrics.parseSearch(search).single()
        assertEquals(LyricProviderId.KUGOU, candidate.provider)
        assertEquals("b3a52a7a958bf0aed0ebfba2e9a818b7", candidate.remoteId)
        assertEquals("晴天", candidate.title)
        assertEquals("周杰伦", candidate.artist)
        assertEquals(269_000L, candidate.durationMs)

        val fetched = KugouLyrics.parseFetch("""{"data":{"lrc":"[00:01.00]晴天\r\n[00:02.00]第二句\r\n"}}""")
        assertEquals("[00:01.00]晴天\n[00:02.00]第二句", fetched.lrc)
        assertFalse(fetched.hasWordTiming)
        assertTrue(runCatching { KugouLyrics.parseFetch("{}") }.isFailure)
    }

    @Test fun treatsNullJsonLyricFieldsAsEmpty() {
        val array = JSONArray().put(
            JSONObject()
                .put("id", 3L)
                .put("trackName", "无歌词")
                .put("syncedLyrics", JSONObject.NULL)
                .put("plainLyrics", JSONObject.NULL),
        )
        assertTrue(LrclibLyrics.parseSearch(array.toString()).isEmpty())
    }

    @Test fun parsesLrclibSearchAndFetch() {
        val search = JSONArray()
            .put(
                JSONObject()
                    .put("id", 7920568L)
                    .put("trackName", "晴天")
                    .put("artistName", "周杰伦")
                    .put("albumName", "叶惠美")
                    .put("duration", 270.5)
                    .put("instrumental", false)
                    .put("syncedLyrics", "[00:01.00]晴天")
                    .put("plainLyrics", "晴天"),
            )
            .put(JSONObject().put("id", 2L).put("trackName", "纯音乐").put("instrumental", true))
            .toString()
        val candidate = LrclibLyrics.parseSearch(search).single()
        assertEquals(LyricProviderId.LRCLIB, candidate.provider)
        assertEquals("7920568", candidate.remoteId)
        assertEquals(270_500L, candidate.durationMs)
        assertTrue(candidate.hasSynced == true)

        val fetched = LrclibLyrics.parseFetch(
            JSONObject().put("id", 7920568L).put("syncedLyrics", "[00:01.00]晴天").put("plainLyrics", "晴天").toString(),
        )
        assertEquals("[00:01.00]晴天", fetched.lrc)
        assertTrue(runCatching { LrclibLyrics.parseFetch("{}") }.isFailure)
    }

    @Test fun parsesQqSearchAndJsonpBase64Lyrics() {
        val search = JSONObject().put(
            "req_0",
            JSONObject().put(
                "data",
                JSONObject().put(
                    "body",
                    JSONObject().put(
                        "song",
                        JSONObject().put(
                            "list",
                            JSONArray().put(
                                JSONObject()
                                    .put("mid", "0039MnYb0qxYhV")
                                    .put("name", "晴天")
                                    .put("interval", 269)
                                    .put("singer", JSONArray().put(JSONObject().put("name", "周杰伦")))
                                    .put("album", JSONObject().put("name", "叶惠美")),
                            ),
                        ),
                    ),
                ),
            ),
        ).toString()
        val candidate = QqLyrics.parseSearch(search).single()
        assertEquals("0039MnYb0qxYhV", candidate.remoteId)
        assertEquals("周杰伦", candidate.artist)

        val lyric = "[00:01.00]晴天\n[00:02.00]第二句"
        val trans = "[00:01.00]Sunny day"
        val payload = JSONObject()
            .put("lyric", Base64.getEncoder().encodeToString(lyric.toByteArray(Charsets.UTF_8)))
            .put("trans", Base64.getEncoder().encodeToString(trans.toByteArray(Charsets.UTF_8)))
            .toString()
        val fetched = QqLyrics.parseFetch("MusicJsonCallback123($payload);", includeTranslation = true)
        assertEquals("[00:01.00]晴天\n[00:01.00]Sunny day\n[00:02.00]第二句", fetched.lrc)
        assertTrue(fetched.hasTranslation)
        val originalOnly = QqLyrics.parseFetch("MusicJsonCallback123($payload);", includeTranslation = false)
        assertEquals(lyric, originalOnly.lrc)
        assertFalse(originalOnly.hasTranslation)
        assertTrue(runCatching { QqLyrics.parseFetch("not json", false) }.isFailure)
    }

    @Test fun parsesKuwoSearchAndLrcList() {
        val search = """{"abslist":[{"SONGNAME":"晴天","ARTIST":"周杰伦","ALBUM":"叶惠美","DURATION":"269","DC_TARGETID":"228908"}]}"""
        val candidate = KuwoLyrics.parseSearch(search).single()
        assertEquals(LyricProviderId.KUWO, candidate.provider)
        assertEquals("228908", candidate.remoteId)
        assertEquals(269_000L, candidate.durationMs)

        val fetched = KuwoLyrics.parseFetch(
            """{"status":200,"data":{"lrclist":[{"time":"1.25","lineLyric":"晴天"},{"time":"2.5","lineLyric":"第二句"}]}}""",
        )
        assertEquals("[00:01.25]晴天\n[00:02.50]第二句", fetched.lrc)
        assertTrue(runCatching { KuwoLyrics.parseFetch("""{"status":301,"data":null}""") }.isFailure)
    }
}
