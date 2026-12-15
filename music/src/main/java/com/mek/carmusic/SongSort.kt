package com.mek.carmusic

import java.text.Collator
import java.util.Locale

enum class SongSort(val label: String, val defaultAscending: Boolean) {
    NAME("名称", true),
    ADDED_TIME("加入时间", false),
    PLAY_COUNT("播放次数", false),
}

data class SongSortSettings(
    val sort: SongSort = SongSort.NAME,
    val ascending: Boolean = true,
) {
    companion object {
        fun fromPersisted(sortName: String?, ascending: Boolean?): SongSortSettings {
            val sort = SongSort.entries.firstOrNull { it.name == sortName } ?: SongSort.NAME
            return SongSortSettings(sort, ascending ?: sort.defaultAscending)
        }
    }

    /** Preserve the current direction when the same sort is selected again. */
    fun selectedSort(value: SongSort): SongSortSettings =
        if (value == sort) this else SongSortSettings(value, value.defaultAscending)

    fun sorted(tracks: List<Track>): List<Track> {
        // Collator is mutable and not thread-safe, so keep it local to this sort operation.
        val names = Collator.getInstance(Locale.CHINA).apply { strength = Collator.PRIMARY }
        fun directed(result: Int): Int = if (ascending) result else -result.sign()
        fun byName(first: Track, second: Track): Int {
            val title = names.compare(first.title, second.title)
            if (title != 0) return title
            val artist = names.compare(first.artist, second.artist)
            return if (artist != 0) artist else first.id.compareTo(second.id)
        }
        return tracks.sortedWith { first, second ->
            when (sort) {
                SongSort.NAME -> {
                    val title = directed(names.compare(first.title, second.title))
                    if (title != 0) title else {
                        val artist = names.compare(first.artist, second.artist)
                        if (artist != 0) artist else first.id.compareTo(second.id)
                    }
                }
                SongSort.ADDED_TIME -> {
                    val time = directed(first.addedAtMs.compareTo(second.addedAtMs))
                    if (time != 0) time else {
                        // IDs preserve import order within a millisecond and in older libraries.
                        val id = directed(first.id.compareTo(second.id))
                        if (id != 0) id else byName(first, second)
                    }
                }
                SongSort.PLAY_COUNT -> {
                    val count = directed(first.playCount.compareTo(second.playCount))
                    if (count != 0) count else byName(first, second)
                }
            }
        }
    }

    private fun Int.sign(): Int = when {
        this < 0 -> -1
        this > 0 -> 1
        else -> 0
    }
}
