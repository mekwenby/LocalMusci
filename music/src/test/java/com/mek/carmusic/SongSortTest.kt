package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongSortTest {
    private fun track(
        id: Long,
        title: String,
        artist: String = "歌手",
        addedAtMs: Long = 0,
        playCount: Long = 0,
    ) = Track(
        id = id,
        identity = "song-$id",
        title = title,
        artist = artist,
        album = "专辑",
        durationMs = 60_000,
        fileName = "$id.mp3",
        contentUri = "file:///music/$id.mp3",
        sourceLabel = "本机",
        available = true,
        addedAtMs = addedAtMs,
        playCount = playCount,
    )

    private fun SongSortSettings.ids(tracks: List<Track>) = sorted(tracks).map { it.id }

    @Test fun defaultsAndPersistedSortsUseTheirExpectedDirections() {
        assertEquals(SongSortSettings(SongSort.NAME, true), SongSortSettings())
        assertEquals(SongSortSettings(), SongSortSettings.fromPersisted(null, null))
        assertEquals(SongSortSettings(), SongSortSettings.fromPersisted("removed-sort", null))
        assertEquals(SongSortSettings(SongSort.ADDED_TIME, false), SongSortSettings.fromPersisted("ADDED_TIME", null))
        assertEquals(SongSortSettings(SongSort.PLAY_COUNT, false), SongSortSettings.fromPersisted("PLAY_COUNT", null))
        assertEquals(SongSortSettings(SongSort.PLAY_COUNT, true), SongSortSettings.fromPersisted("PLAY_COUNT", true))
        assertEquals(SongSortSettings(SongSort.NAME, false), SongSortSettings.fromPersisted("NAME", false))
        assertEquals(SongSortSettings(SongSort.NAME, false), SongSortSettings.fromPersisted("removed-sort", false))
    }

    @Test fun selectingAnotherSortUsesItsDefaultAndReselectingPreservesDirection() {
        val descendingNames = SongSortSettings(SongSort.NAME, false)
        assertEquals(descendingNames, descendingNames.selectedSort(SongSort.NAME))
        val added = descendingNames.selectedSort(SongSort.ADDED_TIME)
        assertFalse(added.ascending)
        assertEquals(SongSortSettings(SongSort.ADDED_TIME, false), added)
        assertEquals(SongSortSettings(SongSort.NAME, true), added.selectedSort(SongSort.NAME))
        assertEquals(SongSortSettings(SongSort.PLAY_COUNT, false), added.selectedSort(SongSort.PLAY_COUNT))
        assertTrue(SongSort.NAME.defaultAscending)
        assertFalse(SongSort.ADDED_TIME.defaultAscending)
        assertFalse(SongSort.PLAY_COUNT.defaultAscending)
    }

    @Test fun namesSortChineseAndAsciiWithoutTreatingLetterCaseAsDifferentNames() {
        val tracks = listOf(track(3, "八"), track(6, "Alpha"), track(5, "中"), track(2, "BETA"), track(4, "阿"), track(1, "alpha"))
        assertEquals(listOf(1L, 6L, 2L, 4L, 3L, 5L), SongSortSettings().ids(tracks))
        assertEquals(listOf(5L, 3L, 4L, 2L, 1L, 6L), SongSortSettings(SongSort.NAME, false).ids(tracks))
    }

    @Test fun equalNamesUseArtistThenIdInBothDirections() {
        val tracks = listOf(track(4, "Same", "B"), track(3, "same", "A"), track(1, "SAME", "A"), track(2, "same", "B"))
        val expected = listOf(1L, 3L, 2L, 4L)
        assertEquals(expected, SongSortSettings(SongSort.NAME, true).ids(tracks))
        assertEquals(expected, SongSortSettings(SongSort.NAME, false).ids(tracks))
        assertEquals(expected, SongSortSettings(SongSort.NAME, false).ids(tracks.reversed()))
    }

    @Test fun addedTimeSortsNewestOrOldestFirst() {
        val tracks = listOf(track(1, "A", addedAtMs = 2_000), track(2, "B", addedAtMs = 1_000), track(3, "C", addedAtMs = 3_000))
        assertEquals(listOf(2L, 1L, 3L), SongSortSettings(SongSort.ADDED_TIME, true).ids(tracks))
        assertEquals(listOf(3L, 1L, 2L), SongSortSettings(SongSort.ADDED_TIME, false).ids(tracks))
    }

    @Test fun legacyMissingAddedTimesFallBackToImportIdsInSelectedDirection() {
        val tracks = listOf(track(2, "A"), track(3, "B"), track(1, "Z"))
        assertEquals(listOf(1L, 2L, 3L), SongSortSettings(SongSort.ADDED_TIME, true).ids(tracks))
        assertEquals(listOf(3L, 2L, 1L), SongSortSettings(SongSort.ADDED_TIME, false).ids(tracks))
    }

    @Test fun knownAddedTimesFollowLegacyItemsOnlyWhenSortingOldestFirst() {
        val tracks = listOf(track(1, "Z"), track(3, "A", addedAtMs = 1_000), track(2, "B"))
        assertEquals(listOf(1L, 2L, 3L), SongSortSettings(SongSort.ADDED_TIME, true).ids(tracks))
        assertEquals(listOf(3L, 2L, 1L), SongSortSettings(SongSort.ADDED_TIME, false).ids(tracks))
    }

    @Test fun equalKnownAddedTimesUseImportIdsInSelectedDirection() {
        val tracks = listOf(track(3, "A", addedAtMs = 1_000), track(2, "Z", addedAtMs = 1_000), track(1, "M", addedAtMs = 1_000))
        assertEquals(listOf(1L, 2L, 3L), SongSortSettings(SongSort.ADDED_TIME, true).ids(tracks))
        assertEquals(listOf(3L, 2L, 1L), SongSortSettings(SongSort.ADDED_TIME, false).ids(tracks))
    }

    @Test fun equalAddedTimesAndIdsUseStableNameArtistFallback() {
        val tracks = listOf(track(1, "Z", addedAtMs = 1_000), track(1, "A", "B", addedAtMs = 1_000), track(1, "A", "A", addedAtMs = 1_000))
        val expected = listOf("A" to "A", "A" to "B", "Z" to "歌手")
        listOf(true, false).forEach { ascending ->
            assertEquals(expected, SongSortSettings(SongSort.ADDED_TIME, ascending).sorted(tracks).map { it.title to it.artist })
        }
    }

    @Test fun playCountsSortMostOrLeastPlayedFirst() {
        val tracks = listOf(track(1, "A", playCount = 2), track(2, "B", playCount = 0), track(3, "C", playCount = 9))
        assertEquals(listOf(2L, 1L, 3L), SongSortSettings(SongSort.PLAY_COUNT, true).ids(tracks))
        assertEquals(listOf(3L, 1L, 2L), SongSortSettings(SongSort.PLAY_COUNT, false).ids(tracks))
    }

    @Test fun playCountTiesAlwaysUseAscendingNameArtistAndId() {
        val tracks = listOf(track(4, "Z", playCount = 2), track(3, "A", "B", playCount = 2), track(2, "a", "A", playCount = 2), track(1, "A", "A", playCount = 2))
        val expected = listOf(1L, 2L, 3L, 4L)
        assertEquals(expected, SongSortSettings(SongSort.PLAY_COUNT, true).ids(tracks))
        assertEquals(expected, SongSortSettings(SongSort.PLAY_COUNT, false).ids(tracks))
        assertEquals(expected, SongSortSettings(SongSort.PLAY_COUNT, false).ids(tracks.reversed()))
    }

    @Test fun timestampAndCountComparisonsDoNotOverflow() {
        val tracks = listOf(track(1, "A", addedAtMs = Long.MAX_VALUE, playCount = Long.MAX_VALUE), track(2, "B", addedAtMs = Long.MIN_VALUE, playCount = Long.MIN_VALUE), track(3, "C", addedAtMs = 0, playCount = 0))
        listOf(SongSort.ADDED_TIME, SongSort.PLAY_COUNT).forEach { sort ->
            assertEquals(listOf(2L, 3L, 1L), SongSortSettings(sort, true).ids(tracks))
            assertEquals(listOf(1L, 3L, 2L), SongSortSettings(sort, false).ids(tracks))
        }
    }

    @Test fun legacyIdComparisonsDoNotOverflow() {
        val tracks = listOf(track(Long.MIN_VALUE, "A"), track(Long.MAX_VALUE, "B"), track(0, "C"))
        assertEquals(listOf(Long.MIN_VALUE, 0L, Long.MAX_VALUE), SongSortSettings(SongSort.ADDED_TIME, true).ids(tracks))
        assertEquals(listOf(Long.MAX_VALUE, 0L, Long.MIN_VALUE), SongSortSettings(SongSort.ADDED_TIME, false).ids(tracks))
    }

    @Test fun sortingDoesNotModifyTheInputOrTrackValues() {
        val tracks = listOf(track(3, "C", addedAtMs = 300, playCount = 3), track(1, "A", addedAtMs = 100, playCount = 1), track(2, "B", addedAtMs = 200, playCount = 2))
        val original = tracks.toList()
        SongSort.entries.forEach { sort ->
            listOf(true, false).forEach { ascending ->
                val result = SongSortSettings(sort, ascending).sorted(tracks)
                assertEquals(original, tracks)
                assertEquals(original.toSet(), result.toSet())
            }
        }
    }

    @Test fun emptyAndSingleItemLibrariesAreSupported() {
        val single = listOf(track(1, "第一首"))
        SongSort.entries.forEach { sort ->
            listOf(true, false).forEach { ascending ->
                assertEquals(emptyList<Track>(), SongSortSettings(sort, ascending).sorted(emptyList()))
                assertEquals(single, SongSortSettings(sort, ascending).sorted(single))
            }
        }
    }
}
