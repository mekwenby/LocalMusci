package com.mek.carmusic

/** Online lyric source ids; experimental sources stay off until enabled in settings. */
internal enum class LyricProviderId(val label: String, val experimental: Boolean) {
    NETEASE("网易云", false),
    KUGOU("酷狗", false),
    LRCLIB("LRCLIB", false),
    QQ("QQ 音乐", true),
    KUWO("酷我", true);

    val defaultEnabled: Boolean get() = !experimental
}

internal data class LyricSearchQuery(
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val fileName: String = "",
    val overrideKeyword: String = "",
) {
    /** Free-text query for providers that take a keyword; ignores placeholder metadata. */
    val keyword: String get() {
        overrideKeyword.trim().takeIf { it.isNotEmpty() }?.let { return it }
        val known = listOf(title, artist, album)
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in unknown }
        if (known.isNotEmpty()) return known.joinToString(" ")
        return fileName.substringBeforeLast('.').trim()
    }

    companion object {
        private val unknown = setOf("未知歌手", "未知专辑", "未知曲目", "未知")

        fun from(track: Track, keyword: String = ""): LyricSearchQuery =
            LyricSearchQuery(track.title, track.artist, track.album, track.durationMs, track.fileName, keyword)
    }
}

internal data class LyricCandidate(
    val provider: LyricProviderId,
    val remoteId: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val hasSynced: Boolean? = null,
    val hasWordTiming: Boolean? = null,
    val hasTranslation: Boolean? = null,
    val score: Int = 0,
) {
    val key: String get() = "${provider.name}:$remoteId"
}

internal data class LyricSearchOutcome(
    val candidates: List<LyricCandidate> = emptyList(),
    val failures: Map<LyricProviderId, String> = emptyMap(),
)

internal data class LyricFetchResult(
    val lrc: String,
    val hasTranslation: Boolean = false,
    val hasWordTiming: Boolean = false,
)

internal data class MatchedLyrics(
    val identity: String,
    val provider: String,
    val remoteId: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val lrc: String,
    val hasTranslation: Boolean,
    val hasWordTiming: Boolean,
    val updatedAt: Long,
    val embeddedAt: Long = 0L,
) {
    val providerLabel: String
        get() = LyricProviderId.entries.firstOrNull { it.name == provider }?.label ?: provider
}

internal data class LyricApplyResult(
    val record: MatchedLyrics,
    val embedded: Boolean = false,
    val embedMessage: String? = null,
)

internal class LyricSourceException(message: String) : Exception(message)
