package com.mek.carmusic

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pure ranking and normalization helpers for lyric search results. */
internal object LyricMatchLogic {
    private val bracketed = Regex("""[\(（\[【][^)）\]】]*[\)）\]】]""")
    private val leadingTrack = Regex("""^\s*\d{1,3}\s*[.\-、_]\s*""")
    private val trailingDecoration = Regex(
        """(?i)(?:\s*[-–—_]\s*|\s+)(?:live|remix|cover|伴奏|纯音乐|翻唱|现场|伴奏版|重制版|完整版|电视版|电影版)\s*$""",
    )
    private val artistSplit = Regex("""\s*(?:/|、|&|,|，|;|；|×|＆|\bfeat\.?|\bft\.?|\bwith\b)\s*""", RegexOption.IGNORE_CASE)
    private val wordTags = Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>""")
    private val instrumentalWords = listOf("伴奏", "纯音乐", "instrumental", "karaoke", "卡拉ok", "演奏", "钢琴版", "吉他版")
    private val coverWords = listOf(
        "原唱", "翻唱", "cover", "女声版", "男声版", "女生版", "男生版", "dj", "钢琴版", "吉他版",
        "remix", "伴奏", "纯音乐", "片段", "试听", "live版",
    )
    private val unknownTitles = setOf("未知曲目", "未知")
    private val unknownArtists = setOf("未知歌手", "未知艺术家", "未知")
    private val unknownAlbums = setOf("未知专辑", "未知")

    fun isInstrumentalTitle(title: String): Boolean {
        val value = nfkc(title).lowercase(Locale.ROOT)
        return instrumentalWords.any { it in value }
    }

    private fun hasCoverDecoration(title: String): Boolean {
        val value = nfkc(title).lowercase(Locale.ROOT)
        return coverWords.any { it in value }
    }

    private fun nfkc(raw: String): String = try {
        Normalizer.normalize(raw, Normalizer.Form.NFKC)
    } catch (_: Exception) {
        raw
    }

    fun canonical(raw: String): String {
        val value = nfkc(raw).lowercase(Locale.ROOT)
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val cp = value.codePointAt(i)
            if (Character.isLetterOrDigit(cp)) out.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    fun normalizeTitle(raw: String): String {
        var value = nfkc(raw).lowercase(Locale.ROOT)
        value = bracketed.replace(value, " ")
        value = leadingTrack.replace(value, "")
        value = trailingDecoration.replace(value, "")
        return canonical(value)
    }

    private fun queryTitle(query: LyricSearchQuery): String {
        val title = query.title.trim()
        return if (title.isNotEmpty() && title !in unknownTitles) normalizeTitle(title)
        else normalizeTitle(query.fileName.substringBeforeLast('.'))
    }

    fun similarity(left: String, right: String): Double {
        if (left.isEmpty() || right.isEmpty()) return 0.0
        if (left == right) return 1.0
        val shorter = min(left.length, right.length)
        val longer = max(left.length, right.length)
        if (shorter >= 2 && (left.contains(right) || right.contains(left))) {
            return (0.80 + 0.12 * shorter / longer).coerceAtMost(0.95)
        }
        return (1.0 - levenshtein(left, right).toDouble() / longer).coerceIn(0.0, 1.0)
    }

    private fun levenshtein(left: String, right: String): Int {
        if (left.isEmpty()) return right.length
        if (right.isEmpty()) return left.length
        var previous = IntArray(right.length + 1) { it }
        var current = IntArray(right.length + 1)
        for (i in 1..left.length) {
            current[0] = i
            val lc = left[i - 1]
            for (j in 1..right.length) {
                val cost = if (lc == right[j - 1]) 0 else 1
                current[j] = minOf(current[j - 1] + 1, previous[j] + 1, previous[j - 1] + cost)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[right.length]
    }

    private fun artistSimilarity(queryArtist: String, candidateArtist: String): Double {
        val query = nfkc(queryArtist).lowercase(Locale.ROOT).trim()
        val candidate = nfkc(candidateArtist).lowercase(Locale.ROOT).trim()
        if (query.isEmpty() || candidate.isEmpty() || query in unknownArtists || candidate in unknownArtists) return 0.5
        val queryCanonical = canonical(query)
        val candidateCanonical = canonical(candidate)
        if (queryCanonical == candidateCanonical) return 1.0
        var best = similarity(queryCanonical, candidateCanonical)
        val queryParts = artistSplit.split(query).map(::canonical).filter { it.isNotEmpty() }
        val candidateParts = artistSplit.split(candidate).map(::canonical).filter { it.isNotEmpty() }
        val exactParts = queryParts.size == 1 && candidateParts.size == 1
        for (q in queryParts) for (c in candidateParts) {
            val partScore = similarity(q, c) * (if (exactParts) 1.0 else 0.96)
            best = max(best, partScore)
        }
        return best
    }

    private fun albumSimilarity(queryAlbum: String, candidateAlbum: String): Double {
        val query = nfkc(queryAlbum).lowercase(Locale.ROOT).trim()
        val candidate = nfkc(candidateAlbum).lowercase(Locale.ROOT).trim()
        if (query.isEmpty() || candidate.isEmpty() || query in unknownAlbums || candidate in unknownAlbums) return 0.5
        return similarity(normalizeTitle(query), normalizeTitle(candidate))
    }

    private fun durationScore(queryMs: Long, candidateMs: Long): Double {
        if (queryMs <= 0L || candidateMs <= 0L) return 0.5
        val diff = abs(queryMs - candidateMs)
        return when {
            diff <= 1_500L -> 1.0
            diff <= 3_000L -> 0.92
            diff <= 5_000L -> 0.78
            diff <= 10_000L -> 0.5
            diff <= 20_000L -> 0.2
            else -> 0.0
        }
    }

    fun score(query: LyricSearchQuery, candidate: LyricCandidate): Int {
        val title = similarity(queryTitle(query), normalizeTitle(candidate.title))
        val artist = artistSimilarity(query.artist, candidate.artist)
        val album = albumSimilarity(query.album, candidate.album)
        val duration = durationScore(query.durationMs, candidate.durationMs)
        var total = title * 43.0 + artist * 24.0 + album * 5.0 + duration * 23.0
        val queryDecorated = hasCoverDecoration(query.title) || hasCoverDecoration(query.fileName)
        if (!queryDecorated && hasCoverDecoration(candidate.title)) total -= 12.0
        if (candidate.hasSynced == true) total += 3.0
        if (candidate.hasWordTiming == true) total += 2.0
        return total.roundToInt().coerceIn(0, 100)
    }

    fun rank(query: LyricSearchQuery, candidates: List<LyricCandidate>): List<LyricCandidate> {
        val queryInstrumental = isInstrumentalTitle(query.title) || isInstrumentalTitle(query.fileName)
        return candidates
            .filter { it.remoteId.isNotBlank() && it.title.isNotBlank() }
            .filter { queryInstrumental || !isInstrumentalTitle(it.title) }
            .distinctBy { it.key }
            .map { it.copy(score = score(query, it)) }
            .sortedWith(
                compareByDescending<LyricCandidate> { it.score }
                    .thenBy { it.provider.ordinal }
                    .thenBy { it.title },
            )
    }

    /** Plain lyric text preview, without LRC timestamps or enhanced word tags. */
    fun plainPreview(text: String, maxLines: Int = 12): String {
        val noTags = wordTags.replace(text, "")
        return noTags.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(maxLines)
            .joinToString("\n")
    }
}
