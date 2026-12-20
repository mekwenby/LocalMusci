package com.mek.carmusic

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

internal data class TimedLrcLine(val timeMs: Long, val body: String, val text: String)

/** Formats, converts and merges timed LRC text without network or Android dependencies. */
internal object LrcTextFormat {
    private val timestamp = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val wordTag = Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>""")

    fun formatTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val minutes = safe / 60_000L
        val seconds = (safe / 1_000L) % 60L
        val centis = (safe % 1_000L) / 10L
        return String.format(Locale.ROOT, "%02d:%02d.%02d", minutes, seconds, centis)
    }

    fun plainText(body: String): String = wordTag.replace(body, "")

    fun normalizeLineEndings(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n').trim()

    fun clockMs(match: MatchResult): Long? {
        val minutes = match.groupValues[1].toLongOrNull() ?: return null
        val seconds = match.groupValues[2].toLongOrNull() ?: return null
        if (seconds >= 60L) return null
        val fraction = match.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return minutes * 60_000L + seconds * 1_000L + fraction
    }

    private fun parseJsonLine(line: String): TimedLrcLine? {
        if (!line.startsWith("{")) return null
        val obj = runCatching { JSONObject(line) }.getOrNull() ?: return null
        val time = obj.optLong("t", Long.MIN_VALUE)
        if (time < 0) return null
        val content = obj.optJSONArray("c") ?: return null
        val text = buildString {
            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i) ?: continue
                append(item.text("tx"))
            }
        }.trim()
        if (text.isEmpty()) return null
        return TimedLrcLine(time, text, text)
    }

    private fun parseClassicLine(line: String): List<TimedLrcLine> {
        val matches = timestamp.findAll(line).toList()
        if (matches.isEmpty()) return emptyList()
        val body = timestamp.replace(line, "").trim()
        val text = plainText(body)
        if (body.isEmpty() || text.isBlank()) return emptyList()
        val out = ArrayList<TimedLrcLine>(matches.size)
        for (match in matches) {
            val time = clockMs(match) ?: continue
            out.add(TimedLrcLine(time, body, text))
        }
        return out
    }

    fun parseClassic(raw: String): List<TimedLrcLine> {
        val out = ArrayList<TimedLrcLine>()
        for (rawLine in raw.lineSequence()) out.addAll(parseClassicLine(rawLine.trim()))
        return out
    }

    fun parseJsonLines(raw: String): List<TimedLrcLine>? {
        var sawJson = false
        val out = ArrayList<TimedLrcLine>()
        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("{")) continue
            sawJson = true
            parseJsonLine(line)?.let(out::add)
        }
        return if (sawJson) out else null
    }

    /** NetEase may return JSON credit lines followed by classic LRC lines in one payload. */
    fun parseTimed(raw: String): List<TimedLrcLine>? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val out = ArrayList<TimedLrcLine>()
        for (rawLine in value.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("{")) {
                parseJsonLine(line)?.let(out::add)
            } else {
                out.addAll(parseClassicLine(line))
            }
        }
        return out.ifEmpty { null }
    }

    fun render(lines: List<TimedLrcLine>): String =
        lines.joinToString("\n") { "[${formatTime(it.timeMs)}]${it.body}" }

    /** Appends each translation at the same timestamp as the nearest original line (±250 ms). */
    fun merge(base: List<TimedLrcLine>, translation: List<TimedLrcLine>): Pair<String, Boolean> {
        val assigned = arrayOfNulls<String>(base.size)
        var matched = false
        for (line in translation) {
            if (line.text.isBlank()) continue
            var best = -1
            var bestDiff = 251L
            for ((index, origin) in base.withIndex()) {
                if (origin.text == line.text) continue
                val diff = abs(origin.timeMs - line.timeMs)
                if (diff < bestDiff) {
                    bestDiff = diff
                    best = index
                }
            }
            if (best >= 0 && bestDiff <= 250L) {
                val prior = assigned[best]
                assigned[best] = if (prior.isNullOrEmpty()) line.text else "$prior\n${line.text}"
                matched = true
            }
        }
        val text = buildString {
            for ((index, origin) in base.withIndex()) {
                if (isNotEmpty()) append('\n')
                append('[').append(formatTime(origin.timeMs)).append(']').append(origin.body)
                val extra = assigned[index]
                if (!extra.isNullOrEmpty()) {
                    for (line in extra.lineSequence()) {
                        if (line.isBlank()) continue
                        append('\n').append('[').append(formatTime(origin.timeMs)).append(']').append(line)
                    }
                }
            }
        }
        return text to matched
    }
}

/** Android's bundled org.json may stringify JSON null; always treat it as absent. */
private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

private fun joinJsonNames(array: JSONArray?, key: String): String {
    if (array == null) return ""
    val names = ArrayList<String>()
    for (i in 0 until array.length()) {
        val item = array.optJSONObject(i) ?: continue
        val value = item.text(key).trim()
        if (value.isNotEmpty()) names.add(value)
    }
    return names.joinToString(" / ")
}

private fun normalizeLineEndings(text: String): String = LrcTextFormat.normalizeLineEndings(text)

internal object NetEaseLyrics {
    fun parseSearch(json: String): List<LyricCandidate> {
        val root = JSONObject(json)
        val songs = root.optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
        val out = ArrayList<LyricCandidate>()
        for (i in 0 until songs.length()) {
            val song = songs.optJSONObject(i) ?: continue
            val id = song.optLong("id", 0L)
            if (id <= 0L) continue
            val title = song.text("name").trim()
            if (title.isEmpty()) continue
            val artist = joinJsonNames(song.optJSONArray("artists"), "name")
            val album = song.optJSONObject("album")?.text("name").orEmpty().trim()
            val duration = song.optLong("duration", 0L).coerceAtLeast(0L)
            out.add(
                LyricCandidate(
                    provider = LyricProviderId.NETEASE,
                    remoteId = id.toString(),
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = duration,
                    hasSynced = true,
                ),
            )
        }
        return out
    }

    private val yrcLine = Regex("""^\[(\d+),\d+](.*)$""")
    private val yrcWord = Regex("""\((\d+),(\d+),(-?\d+)\)([^(]*)""")

    fun parseYrc(raw: String): List<TimedLrcLine>? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val first = value.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        if (first.startsWith("{")) return LrcTextFormat.parseTimed(value)
        val out = ArrayList<TimedLrcLine>()
        value.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            val match = yrcLine.matchEntire(line) ?: return@forEach
            val lineStart = match.groupValues[1].toLongOrNull() ?: return@forEach
            val body = match.groupValues[2]
            val segments = yrcWord.findAll(body).toList()
            if (segments.isEmpty()) return@forEach
            val text = buildString { segments.forEach { append(it.groupValues[4]) } }
            if (text.isBlank()) return@forEach
            val enhanced = buildString {
                for (segment in segments) {
                    val start = segment.groupValues[1].toLongOrNull() ?: lineStart
                    append('<').append(LrcTextFormat.formatTime(start)).append('>').append(segment.groupValues[4])
                }
            }
            out.add(TimedLrcLine(lineStart, enhanced, text))
        }
        return out.ifEmpty { null }
    }

    fun parseFetch(json: String, includeTranslation: Boolean): LyricFetchResult {
        val root = JSONObject(json)
        val yrcRaw = root.optJSONObject("yrc")?.text("lyric").orEmpty()
        val lrcRaw = root.optJSONObject("lrc")?.text("lyric").orEmpty()
        val yrcLines = parseYrc(yrcRaw)
        val wordTiming = yrcLines?.any { it.body.contains('<') } == true
        val original = yrcLines?.takeIf { it.isNotEmpty() } ?: LrcTextFormat.parseTimed(lrcRaw)
        if (original.isNullOrEmpty()) {
            val plain = normalizeLineEndings(lrcRaw)
            if (plain.isNotEmpty() && !plain.startsWith("{")) {
                return LyricFetchResult(plain)
            }
            throw LyricSourceException("网易云未返回可用歌词")
        }
        var text = LrcTextFormat.render(original)
        var translated = false
        if (includeTranslation) {
            val ytlrc = root.optJSONObject("ytlrc")?.text("lyric").orEmpty()
            val tlyric = root.optJSONObject("tlyric")?.text("lyric").orEmpty()
            val translationRaw = if (wordTiming) ytlrc.ifBlank { tlyric } else tlyric.ifBlank { ytlrc }
            if (translationRaw.isNotBlank()) {
                val translation = LrcTextFormat.parseTimed(translationRaw).orEmpty()
                if (translation.isNotEmpty()) {
                    val merged = LrcTextFormat.merge(original, translation)
                    text = merged.first
                    translated = merged.second
                }
            }
        }
        return LyricFetchResult(text, hasTranslation = translated, hasWordTiming = wordTiming)
    }
}

internal object KugouLyrics {
    fun parseSearch(json: String): List<LyricCandidate> {
        val root = JSONObject(json)
        val info = root.optJSONObject("data")?.optJSONArray("info") ?: return emptyList()
        val out = ArrayList<LyricCandidate>()
        for (i in 0 until info.length()) {
            val item = info.optJSONObject(i) ?: continue
            val hash = item.text("hash").trim()
            if (hash.isEmpty()) continue
            val filename = item.text("filename").trim()
            val title = item.text("songname").trim().ifEmpty { filename.substringAfter(" - ", "").trim() }
            if (title.isEmpty()) continue
            val artist = item.text("singername").trim().ifEmpty { filename.substringBefore(" - ", "").trim() }
            val album = item.text("album_name").trim()
            val seconds = item.optLong("duration", 0L).coerceAtLeast(0L)
            out.add(
                LyricCandidate(
                    provider = LyricProviderId.KUGOU,
                    remoteId = hash,
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = seconds * 1000L,
                    hasSynced = true,
                    hasWordTiming = false,
                ),
            )
        }
        return out
    }

    fun parseFetch(json: String): LyricFetchResult {
        val root = JSONObject(json)
        val data = root.optJSONObject("data") ?: throw LyricSourceException("酷狗未返回可用歌词")
        val lrc = data.text("lrc").trim()
        if (lrc.isEmpty()) throw LyricSourceException("酷狗未返回可用歌词")
        return LyricFetchResult(normalizeLineEndings(lrc), hasTranslation = false, hasWordTiming = false)
    }
}

internal object LrclibLyrics {
    private val wordTag = Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>""")

    fun parseSearch(json: String): List<LyricCandidate> {
        val array = JSONArray(json)
        val out = ArrayList<LyricCandidate>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            if (item.optBoolean("instrumental", false)) continue
            val id = item.optLong("id", 0L).takeIf { it > 0L }?.toString()
                ?: item.text("id").trim().takeIf { it.isNotEmpty() } ?: continue
            val title = item.text("trackName").ifBlank { item.text("name") }.trim()
            if (title.isEmpty()) continue
            val artist = item.text("artistName").trim()
            val album = item.text("albumName").trim()
            val seconds = item.optDouble("duration", 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0
            val synced = item.text("syncedLyrics").trim()
            val plain = item.text("plainLyrics").trim()
            if (synced.isEmpty() && plain.isEmpty()) continue
            val wordTiming = item.optBoolean("hasWordSync", false) || (synced.isNotEmpty() && wordTag.containsMatchIn(synced))
            out.add(
                LyricCandidate(
                    provider = LyricProviderId.LRCLIB,
                    remoteId = id,
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = (seconds * 1000.0).roundToLong(),
                    hasSynced = synced.isNotEmpty(),
                    hasWordTiming = wordTiming,
                    hasTranslation = false,
                ),
            )
        }
        return out
    }

    fun parseFetch(json: String): LyricFetchResult {
        val item = JSONObject(json)
        if (item.optBoolean("instrumental", false)) throw LyricSourceException("LRCLIB 将该曲目标记为纯音乐")
        val synced = normalizeLineEndings(item.text("syncedLyrics"))
        val plain = normalizeLineEndings(item.text("plainLyrics"))
        val text = synced.ifEmpty { plain }
        if (text.isEmpty()) throw LyricSourceException("LRCLIB 未返回可用歌词")
        val wordTiming = item.optBoolean("hasWordSync", false) || (synced.isNotEmpty() && wordTag.containsMatchIn(synced))
        return LyricFetchResult(text, hasTranslation = false, hasWordTiming = wordTiming)
    }
}

internal object QqLyrics {
    private val wordTag = Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>""")

    fun parseSearch(json: String): List<LyricCandidate> {
        val root = JSONObject(json)
        val songs = findSongList(root) ?: return emptyList()
        val out = ArrayList<LyricCandidate>()
        for (i in 0 until songs.length()) {
            val song = songs.optJSONObject(i) ?: continue
            val mid = song.text("mid").trim().ifEmpty { song.text("songmid").trim() }
            if (mid.isEmpty()) continue
            val title = song.text("name").trim().ifEmpty { song.text("title").trim() }
            if (title.isEmpty()) continue
            val artist = joinJsonNames(song.optJSONArray("singer"), "name")
            val album = song.optJSONObject("album")?.text("name").orEmpty().trim()
            val seconds = song.optLong("interval", 0L).coerceAtLeast(0L)
            out.add(
                LyricCandidate(
                    provider = LyricProviderId.QQ,
                    remoteId = mid,
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = seconds * 1000L,
                    hasSynced = true,
                ),
            )
        }
        return out
    }

    private fun findSongList(root: JSONObject): JSONArray? {
        fun extract(node: JSONObject?): JSONArray? {
            if (node == null) return null
            val body = node.optJSONObject("data")?.optJSONObject("body") ?: return null
            return body.optJSONObject("song")?.optJSONArray("list")
        }
        for (name in listOf("req_0", "req_1", "req")) {
            extract(root.optJSONObject(name))?.let { return it }
        }
        val keys = root.keys()
        while (keys.hasNext()) {
            extract(root.optJSONObject(keys.next()))?.let { return it }
        }
        return null
    }

    fun parseFetch(raw: String, includeTranslation: Boolean): LyricFetchResult {
        val root = JSONObject(unwrapJsonp(raw))
        val lyric = decodeBase64(root.text("lyric").trim())
        if (lyric.isBlank()) throw LyricSourceException("QQ 音乐未返回可用歌词")
        var text = normalizeLineEndings(lyric)
        var translated = false
        if (includeTranslation) {
            val trans = normalizeLineEndings(decodeBase64(root.text("trans").trim()))
            if (trans.isNotEmpty()) {
                val baseLines = LrcTextFormat.parseTimed(text).orEmpty()
                val transLines = LrcTextFormat.parseTimed(trans).orEmpty()
                if (baseLines.isNotEmpty() && transLines.isNotEmpty()) {
                    val merged = LrcTextFormat.merge(baseLines, transLines)
                    text = merged.first
                    translated = merged.second
                }
            }
        }
        return LyricFetchResult(text, hasTranslation = translated, hasWordTiming = wordTag.containsMatchIn(text))
    }

    private fun unwrapJsonp(raw: String): String {
        val text = raw.trim()
        if (text.startsWith("{")) return text
        val first = text.indexOf('{')
        val last = text.lastIndexOf('}')
        return if (first >= 0 && last > first) text.substring(first, last + 1) else text
    }

    private fun decodeBase64(value: String): String {
        if (value.isEmpty()) return ""
        return try {
            String(Base64.getMimeDecoder().decode(value), Charsets.UTF_8)
        } catch (_: Exception) {
            value
        }
    }
}

internal object KuwoLyrics {
    fun parseSearch(json: String): List<LyricCandidate> {
        val root = JSONObject(json)
        val list = root.optJSONArray("abslist") ?: return emptyList()
        val out = ArrayList<LyricCandidate>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val title = item.text("SONGNAME").ifBlank { item.text("NAME") }.trim()
            if (title.isEmpty()) continue
            val rid = item.text("DC_TARGETID").trim()
                .ifEmpty { item.text("MUSICRID").removePrefix("MUSIC_").trim() }
            if (rid.isEmpty()) continue
            val artist = item.text("ARTIST").ifBlank { item.text("AARTIST") }.trim()
            val album = item.text("ALBUM").trim()
            val seconds = item.text("DURATION").toLongOrNull()?.coerceAtLeast(0L)
                ?: item.optLong("DURATION", 0L).coerceAtLeast(0L)
            out.add(
                LyricCandidate(
                    provider = LyricProviderId.KUWO,
                    remoteId = rid,
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = seconds * 1000L,
                    hasSynced = true,
                ),
            )
        }
        return out
    }

    fun parseFetch(json: String): LyricFetchResult {
        val root = JSONObject(json)
        val status = root.optInt("status", 200)
        val list = root.optJSONObject("data")?.optJSONArray("lrclist")
        if (status != 200 || list == null || list.length() == 0) {
            throw LyricSourceException("酷我未返回可用歌词")
        }
        val lines = ArrayList<TimedLrcLine>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val seconds = item.text("time").toDoubleOrNull()?.takeIf { it.isFinite() } ?: continue
            val text = item.text("lineLyric").trim()
            if (text.isEmpty()) continue
            lines.add(TimedLrcLine((seconds * 1000.0).roundToLong().coerceAtLeast(0L), text, text))
        }
        if (lines.isEmpty()) throw LyricSourceException("酷我未返回可用歌词")
        return LyricFetchResult(LrcTextFormat.render(lines.sortedBy { it.timeMs }))
    }
}
