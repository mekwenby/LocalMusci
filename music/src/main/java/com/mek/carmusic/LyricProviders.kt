package com.mek.carmusic

import org.json.JSONObject
import java.net.URLEncoder

internal interface LyricProvider {
    val id: LyricProviderId
    fun search(query: LyricSearchQuery, limit: Int): List<LyricCandidate>
    fun fetch(candidate: LyricCandidate, includeTranslation: Boolean): LyricFetchResult
}

private fun enc(value: String): String = try {
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")
} catch (_: Exception) {
    value
}

private inline fun <T> LyricProviderId.parseSource(block: () -> T): T = try {
    block()
} catch (e: LyricSourceException) {
    throw e
} catch (_: Exception) {
    throw LyricSourceException("$label 返回格式异常")
}

private class NetEaseProvider(private val http: LyricHttpClient) : LyricProvider {
    override val id = LyricProviderId.NETEASE
    private val headers = mapOf("Referer" to "https://music.163.com/")

    override fun search(query: LyricSearchQuery, limit: Int): List<LyricCandidate> {
        val keyword = query.keyword
        if (keyword.isBlank()) return emptyList()
        return id.parseSource {
            val url = "https://music.163.com/api/search/get/web?s=${enc(keyword)}&type=1&limit=${limit.coerceIn(1, 30)}&offset=0"
            val body = http.get(url, headers).bodyOrThrow(id.label)
            NetEaseLyrics.parseSearch(body).take(limit)
        }
    }

    override fun fetch(candidate: LyricCandidate, includeTranslation: Boolean): LyricFetchResult {
        return id.parseSource {
            val encodedId = enc(candidate.remoteId)
            val url = "https://music.163.com/api/song/lyric/v1?id=$encodedId&cp=false&lv=0&kv=0&tv=0&yv=1&ytv=1&yrv=1"
            val body = http.get(url, headers).bodyOrThrow(id.label)
            NetEaseLyrics.parseFetch(body, includeTranslation)
        }
    }
}

private class KugouProvider(private val http: LyricHttpClient) : LyricProvider {
    override val id = LyricProviderId.KUGOU

    override fun search(query: LyricSearchQuery, limit: Int): List<LyricCandidate> {
        val keyword = query.keyword
        if (keyword.isBlank()) return emptyList()
        return id.parseSource {
            val url = "https://mobiles.kugou.com/api/v3/search/song?format=json&keyword=${enc(keyword)}" +
                "&page=1&pagesize=${limit.coerceIn(1, 30)}&showtype=1"
            val body = http.get(url).bodyOrThrow(id.label)
            KugouLyrics.parseSearch(body).take(limit)
        }
    }

    override fun fetch(candidate: LyricCandidate, includeTranslation: Boolean): LyricFetchResult {
        return id.parseSource {
            val hash = enc(candidate.remoteId)
            val length = candidate.durationMs.coerceAtLeast(0L)
            val url = "https://m3ws.kugou.com/api/v1/krc/get_krc?keyword=&hash=$hash&timelength=$length"
            val body = http.get(url).bodyOrThrow(id.label)
            KugouLyrics.parseFetch(body)
        }
    }
}

private class LrclibProvider(private val http: LyricHttpClient) : LyricProvider {
    override val id = LyricProviderId.LRCLIB

    override fun search(query: LyricSearchQuery, limit: Int): List<LyricCandidate> {
        val title = query.title.trim().takeUnless { it in UNKNOWN }
        val artist = query.artist.trim().takeUnless { it in UNKNOWN }
        val params = buildList {
            if (!title.isNullOrEmpty()) add("track_name=${enc(title)}")
            if (!artist.isNullOrEmpty()) add("artist_name=${enc(artist)}")
            if (title.isNullOrEmpty() && artist.isNullOrEmpty()) {
                val keyword = query.keyword
                if (keyword.isNotBlank()) add("q=${enc(keyword)}")
            }
        }
        if (params.isEmpty()) return emptyList()
        return id.parseSource {
            val body = http.get("https://lrclib.net/api/search?${params.joinToString("&")}").bodyOrThrow(id.label)
            LrclibLyrics.parseSearch(body).take(limit)
        }
    }

    override fun fetch(candidate: LyricCandidate, includeTranslation: Boolean): LyricFetchResult {
        return id.parseSource {
            val body = http.get("https://lrclib.net/api/get/${enc(candidate.remoteId)}").bodyOrThrow(id.label)
            LrclibLyrics.parseFetch(body)
        }
    }

    private companion object {
        val UNKNOWN = setOf("未知歌手", "未知专辑", "未知曲目", "未知")
    }
}

private class QqProvider(private val http: LyricHttpClient) : LyricProvider {
    override val id = LyricProviderId.QQ
    private val headers = mapOf("Referer" to "https://y.qq.com/")

    override fun search(query: LyricSearchQuery, limit: Int): List<LyricCandidate> {
        val keyword = query.keyword
        if (keyword.isBlank()) return emptyList()
        return id.parseSource {
            val request = JSONObject().apply {
                put(
                    "comm",
                    JSONObject().apply {
                        put("uin", "0"); put("format", "json"); put("ct", 24); put("cv", 0)
                        put("inCharset", "utf-8"); put("outCharset", "utf-8")
                    },
                )
                put(
                    "req_0",
                    JSONObject().apply {
                        put("module", "music.search.SearchCgiService")
                        put("method", "DoSearchForQQMusicDesktop")
                        put(
                            "param",
                            JSONObject().apply {
                                put("grp", 1)
                                put("num_per_page", limit.coerceIn(1, 30))
                                put("page_num", 1)
                                put("query", keyword)
                                put("search_type", 0)
                            },
                        )
                    },
                )
            }.toString()
            val body = http.postJson("https://u.y.qq.com/cgi-bin/musicu.fcg", request, headers).bodyOrThrow(id.label)
            QqLyrics.parseSearch(body).take(limit)
        }
    }

    override fun fetch(candidate: LyricCandidate, includeTranslation: Boolean): LyricFetchResult {
        return id.parseSource {
            val mid = enc(candidate.remoteId)
            val url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=$mid&format=json&nobase64=0&g_tk=5381"
            val raw = http.get(url, headers).bodyOrThrow(id.label)
            QqLyrics.parseFetch(raw, includeTranslation)
        }
    }
}

private class KuwoProvider(private val http: LyricHttpClient) : LyricProvider {
    override val id = LyricProviderId.KUWO

    override fun search(query: LyricSearchQuery, limit: Int): List<LyricCandidate> {
        val keyword = query.keyword
        if (keyword.isBlank()) return emptyList()
        return id.parseSource {
            val url = "https://search.kuwo.cn/r.s?all=${enc(keyword)}&client=kt&pn=0&rn=${limit.coerceIn(1, 30)}" +
                "&ver=kwplayer_ar_9.2.3.2&vipver=1&show_copyright_off=1&newver=1&correct=1&ft=music" +
                "&cluster=0&strategy=2012&encoding=utf8&rformat=json&vermerge=1&mobi=1&issubtitle=1"
            val body = http.get(url).bodyOrThrow(id.label)
            KuwoLyrics.parseSearch(body).take(limit)
        }
    }

    override fun fetch(candidate: LyricCandidate, includeTranslation: Boolean): LyricFetchResult {
        return id.parseSource {
            val url = "https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=${enc(candidate.remoteId)}"
            val body = http.get(url).bodyOrThrow(id.label)
            KuwoLyrics.parseFetch(body)
        }
    }
}

internal class LyricProviderRegistry(http: LyricHttpClient = LyricHttpClient()) {
    private val providers: Map<LyricProviderId, LyricProvider> = listOf(
        NetEaseProvider(http),
        KugouProvider(http),
        LrclibProvider(http),
        QqProvider(http),
        KuwoProvider(http),
    ).associateBy { it.id }

    fun provider(id: LyricProviderId): LyricProvider = providers.getValue(id)

    fun fetch(candidate: LyricCandidate, includeTranslation: Boolean): LyricFetchResult =
        provider(candidate.provider).fetch(candidate, includeTranslation)
}
