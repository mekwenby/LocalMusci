package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricTimingTest {
    @Test fun instrumentalBreaksRequireEnoughSpaceForTheCountdown() {
        val lines = listOf(LyricLine(6000, "one"), LyricLine(10000, ""), LyricLine(15000, "two"))
        assertEquals(2000L, LyricTiming.rest(lines, 4000L, 19000L))
        assertEquals(null, LyricTiming.rest(lines, 7000L, 19000L))
        assertEquals(1200L, LyricTiming.rest(lines, 13800L, 19000L))
        assertEquals(null, LyricTiming.rest(lines, 17000L, 19000L))
        assertEquals(0L, LyricTiming.rest(lines, 29000L, 35000L))
    }
    private val lines = listOf(
        LyricLine(1_000L, "a"),
        LyricLine(3_000L, "b"),
        LyricLine(5_000L, "c"),
    )

    @Test fun lineEndUsesNextLine() {
        assertEquals(3_000L, LyricTiming.lineEndMs(lines, 0, 10_000L))
    }

    @Test fun lastLineUsesTrackDuration() {
        assertEquals(10_000L, LyricTiming.lineEndMs(lines, 2, 10_000L))
    }

    @Test fun lastLineFallsBackToFourSeconds() {
        assertEquals(9_000L, LyricTiming.lineEndMs(lines, 2, 0L))
        assertEquals(9_000L, LyricTiming.lineEndMs(lines, 2, 4_000L))
    }

    @Test fun invalidIndexFallsBack() {
        assertEquals(4_000L, LyricTiming.lineEndMs(lines, -1, 10_000L))
    }

    @Test fun fractionClampsAndHandlesZeroSpan() {
        assertEquals(0f, LyricTiming.fraction(500L, 1_000L, 3_000L), 0f)
        assertEquals(0.5f, LyricTiming.fraction(2_000L, 1_000L, 3_000L), 0.0001f)
        assertEquals(1f, LyricTiming.fraction(4_000L, 1_000L, 3_000L), 0f)
        assertEquals(1f, LyricTiming.fraction(3_000L, 3_000L, 3_000L), 0f)
        assertEquals(0f, LyricTiming.fraction(2_000L, 3_000L, 3_000L), 0f)
    }

    @Test fun lyricModePersists() {
        LyricMode.entries.forEach { assertEquals(it, LyricMode.fromPersisted(it.name)) }
        assertEquals(LyricMode.SCROLL, LyricMode.fromPersisted(null))
        assertEquals(LyricMode.SCROLL, LyricMode.fromPersisted("bogus"))
    }
}
