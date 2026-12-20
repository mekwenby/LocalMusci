package com.mek.carmusic

enum class SourceKind { LOCAL, REMOTE }
enum class SourceStatus { READY, SCANNING, OFFLINE, PERMISSION_REQUIRED, AUTH_REQUIRED, ERROR }
enum class PlayMode { SEQUENTIAL, SHUFFLE, REPEAT_ONE }

data class MusicSource(
    val id: Long,
    val treeUri: String,
    val name: String,
    val path: String,
    val removable: Boolean,
    val status: SourceStatus = SourceStatus.READY,
    val songCount: Int = 0,
    val scanProgress: Int = -1,
    val detail: String = "",
    val scannedAt: Long = 0L,
    val available: Boolean = status != SourceStatus.OFFLINE && status != SourceStatus.PERMISSION_REQUIRED && status != SourceStatus.AUTH_REQUIRED,
    val kind: SourceKind = SourceKind.LOCAL,
)

data class Track(
    val id: Long,
    val identity: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val fileName: String,
    val contentUri: String,
    val sourceLabel: String,
    val available: Boolean,
    val coverPath: String? = null,
    val lyricsUri: String? = null,
    val mimeType: String = "",
    val addedAtMs: Long = 0,
    val playCount: Long = 0,
    val modifiedMs: Long = 0,
    val matchedLyricsAt: Long = 0,
)

data class UserPlaylist(
    val id: Long, val name: String, val count: Int, val coverPath: String? = null,
    val updatedAtMs: Long = 0L, val coverPaths: List<String> = emptyList(),
)
data class LibrarySnapshot(
    val sources: List<MusicSource> = emptyList(),
    val tracks: List<Track> = emptyList(),
    val playlists: List<UserPlaylist> = emptyList(),
)

enum class LyricSinger { A, B, BOTH }

/** [start, end) are UTF-16 indices into LyricLine.text. Times are absolute playback milliseconds. */
data class LyricWord(val start: Int, val end: Int, val timeMs: Long, val endMs: Long? = null)
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val singer: LyricSinger? = null,
    val translation: String = "",
    val romanization: String = "",
)
data class Lyrics(val lines: List<LyricLine> = emptyList(), val plainText: String = "") {
    val synced: Boolean get() = lines.isNotEmpty()
    fun currentIndex(positionMs: Long): Int {
        var low = 0
        var high = lines.lastIndex
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) { found = mid; low = mid + 1 } else high = mid - 1
        }
        return found
    }
}

data class SavedQueue(
    val trackIds: List<Long> = emptyList(),
    val index: Int = 0,
    val positionMs: Long = 0,
    val mode: PlayMode = PlayMode.SEQUENTIAL,
)

data class PlaybackState(
    val track: Track? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val queue: List<Track> = emptyList(),
    val queueIndex: Int = 0,
    val mode: PlayMode = PlayMode.SEQUENTIAL,
    val connected: Boolean = false,
    val errorMessage: String? = null,
)
