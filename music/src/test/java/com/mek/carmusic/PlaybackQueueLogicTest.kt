package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQueueLogicTest {
    @Test fun removedSongBeforeCurrentPreservesSelectedSongAndPosition() {
        val restored = PlaybackQueueLogic.restore(SavedQueue(listOf(1, 2, 3), 2, 12_345, PlayMode.SHUFFLE)) { it != 1L }
        assertEquals(listOf(2L, 3L), restored.trackIds)
        assertEquals(1, restored.index)
        assertEquals(12_345L, restored.positionMs)
        assertEquals(PlayMode.SHUFFLE, restored.mode)
    }

    @Test fun deletedCurrentSelectsNearestLaterSongWithoutCarryingPosition() {
        val restored = PlaybackQueueLogic.restore(SavedQueue(listOf(1, 2, 3, 4), 1, 50_000)) { it != 2L && it != 3L }
        assertEquals(listOf(1L, 4L), restored.trackIds)
        assertEquals(1, restored.index)
        assertEquals(0L, restored.positionMs)
    }

    @Test fun noRemainingSongsRestoresEmptyPausedQueue() {
        val restored = PlaybackQueueLogic.restore(SavedQueue(listOf(1, 2), 5, 10_000)) { false }
        assertEquals(emptyList<Long>(), restored.trackIds)
        assertEquals(0, restored.index)
        assertEquals(0L, restored.positionMs)
    }

    @Test fun staleIndexAndNegativePositionAreClamped() {
        val restored = PlaybackQueueLogic.restore(SavedQueue(listOf(1, 2), 8, -1)) { true }
        assertEquals(1, restored.index)
        assertEquals(0L, restored.positionMs)
    }

    @Test fun manualNextAndPreviousCanLeaveSingleRepeatAndWrapQueue() {
        assertEquals(0, PlaybackQueueLogic.sequentialNeighbour(2, 3, true))
        assertEquals(2, PlaybackQueueLogic.sequentialNeighbour(0, 3, false))
        assertEquals(-1, PlaybackQueueLogic.sequentialNeighbour(0, 0, true))
    }

    @Test fun shuffleCycleWrapIsDetectedOnlyAfterTheLastSong() {
        // A five-song order whose first and last shuffled windows are 4 and 2.
        assertTrue(PlaybackQueueLogic.completedShuffleCycle(2, 4, 5, 4, 2))
        assertFalse(PlaybackQueueLogic.completedShuffleCycle(4, 1, 5, 4, 2))
        assertFalse(PlaybackQueueLogic.completedShuffleCycle(1, 2, 5, 4, 2))
    }

    @Test fun singleSongQueueNeverWrapsAShuffleCycle() {
        assertFalse(PlaybackQueueLogic.completedShuffleCycle(0, 0, 1, 0, 0))
        assertFalse(PlaybackQueueLogic.completedShuffleCycle(0, 0, 0, 0, 0))
    }

    @Test fun seekingNeverPassesKnownTrackDuration() {
        assertEquals(0L, PlaybackQueueLogic.boundPosition(-10, 20_000))
        assertEquals(20_000L, PlaybackQueueLogic.boundPosition(50_000, 20_000))
        assertEquals(50_000L, PlaybackQueueLogic.boundPosition(50_000, 0))
    }

    @Test fun preloadUpcomingIndicesFollowQueueBoundaries() {
        assertEquals(listOf(1, 2, 3), PlaybackQueueLogic.upcomingIndices(0, 5, PlayMode.SEQUENTIAL, 3))
        assertEquals(listOf(3, 4), PlaybackQueueLogic.upcomingIndices(2, 5, PlayMode.SEQUENTIAL, 3))
        assertEquals(emptyList<Int>(), PlaybackQueueLogic.upcomingIndices(4, 5, PlayMode.SEQUENTIAL, 3))
        assertEquals(listOf(1, 2, 3), PlaybackQueueLogic.upcomingIndices(0, 5, PlayMode.REPEAT_ONE, 3))
        assertEquals(emptyList<Int>(), PlaybackQueueLogic.upcomingIndices(0, 1, PlayMode.SEQUENTIAL, 3))
        assertEquals(emptyList<Int>(), PlaybackQueueLogic.upcomingIndices(0, 5, PlayMode.SEQUENTIAL, 0))
    }

    @Test fun preloadUpcomingIndicesFollowShuffleAndWrapOnce() {
        // Shuffled order [2, 0, 4, 1, 3]; getNextIndex returns -1 at the end.
        val next = mapOf(2 to 0, 0 to 4, 4 to 1, 1 to 3, 3 to -1)
        val shuffleNext: (Int) -> Int? = { next[it]?.takeIf { value -> value >= 0 } }
        assertEquals(listOf(0, 4, 1), PlaybackQueueLogic.upcomingIndices(2, 5, PlayMode.SHUFFLE, 3, shuffleNext, 2))
        assertEquals(listOf(2, 0, 4), PlaybackQueueLogic.upcomingIndices(3, 5, PlayMode.SHUFFLE, 3, shuffleNext, 2))
        assertEquals(listOf(3, 2, 0), PlaybackQueueLogic.upcomingIndices(1, 5, PlayMode.SHUFFLE, 3, shuffleNext, 2))
        assertEquals(emptyList<Int>(), PlaybackQueueLogic.upcomingIndices(2, 5, PlayMode.SHUFFLE, 3, { 2 }, 2))
    }
}
