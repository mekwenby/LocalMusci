package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackCountTrackerTest {
    @Test fun restoredPausedSongCountsOnlyWhenItFirstActuallyPlays() {
        val tracker = PlaybackCountTracker()
        tracker.begin(12L)
        assertNull(tracker.onPlaying(12L, false))
        assertNull(tracker.onPlaying(12L, false)) // Idle/preparing is not playback.
        assertEquals(12L, tracker.onPlaying(12L, true))
        assertNull(tracker.onPlaying(12L, true))
    }

    @Test fun pauseSeekBufferingAndFocusRecoveryDoNotCountAnotherPlay() {
        val tracker = PlaybackCountTracker()
        tracker.begin(1L)
        assertEquals(1L, tracker.onPlaying(1L, true))
        repeat(4) {
            assertNull(tracker.onPlaying(1L, false))
            assertNull(tracker.onPlaying(1L, true))
        }
        assertNull(tracker.onPlaying(1L, true)) // A seek may keep isPlaying true throughout.
    }

    @Test fun explicitSelectionCountsSameSongAgainWithoutRequiringAFalsePlayingEvent() {
        val tracker = PlaybackCountTracker()
        tracker.begin(3L)
        assertEquals(3L, tracker.onPlaying(3L, true))
        tracker.begin(3L)
        assertEquals(3L, tracker.onPlaying(3L, true))
        assertNull(tracker.onPlaying(3L, true))
    }

    @Test fun automaticNextAndGaplessRepeatEachCountOnce() {
        val tracker = PlaybackCountTracker()
        tracker.begin(1L)
        assertEquals(1L, tracker.onPlaying(1L, true))
        tracker.begin(2L) // Automatic transition can keep isPlaying true.
        assertEquals(2L, tracker.onPlaying(2L, true))
        tracker.begin(2L) // Repeat-one opens a new cycle with the same media ID.
        assertEquals(2L, tracker.onPlaying(2L, true))
        assertNull(tracker.onPlaying(2L, true))
    }

    @Test fun prepareFailureDoesNotCountAndNewSelectionReplacesThePendingSong() {
        val tracker = PlaybackCountTracker()
        tracker.begin(4L)
        assertNull(tracker.onPlaying(4L, false))
        tracker.begin(5L)
        assertNull(tracker.onPlaying(4L, true)) // A stale callback cannot count the prior item.
        assertEquals(5L, tracker.onPlaying(5L, true))
    }

    @Test fun pausedSelectionWaitsForPlaybackAndIgnoresMismatchedCallbacks() {
        val tracker = PlaybackCountTracker()
        tracker.begin(8L)
        assertNull(tracker.onPlaying(7L, true))
        assertNull(tracker.onPlaying(8L, false))
        assertEquals(8L, tracker.onPlaying(8L, true))
    }

    @Test fun metadataReplacementOrSameItemSeekDoesNotReopenCountedCycle() {
        val tracker = PlaybackCountTracker()
        tracker.begin(6L)
        assertEquals(6L, tracker.onPlaying(6L, true))
        repeat(3) {
            tracker.begin(6L, forceNewCycle = false)
            assertNull(tracker.onPlaying(6L, true))
        }
        tracker.begin(7L, forceNewCycle = false)
        assertEquals(7L, tracker.onPlaying(7L, true))
    }

    @Test fun missingZeroAndNegativeIdsNeverCount() {
        val tracker = PlaybackCountTracker()
        assertNull(tracker.onPlaying(1L, true))
        for (id in listOf(null, 0L, -1L, Long.MIN_VALUE)) {
            tracker.begin(id)
            assertNull(tracker.onPlaying(id, true))
            assertNull(tracker.onPlaying(1L, true))
        }
        tracker.begin(Long.MAX_VALUE)
        assertEquals(Long.MAX_VALUE, tracker.onPlaying(Long.MAX_VALUE, true))
    }
}
