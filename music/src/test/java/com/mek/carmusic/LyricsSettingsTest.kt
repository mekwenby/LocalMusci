package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class LyricsSettingsTest {
    @Test fun defaultsPreserveOriginalSizeAndTiming() {
        val settings = LyricsSettings()
        assertEquals(1f, settings.fontScale, 0f)
        assertEquals("0.0 秒", settings.offsetLabel)
        assertEquals(12_345L, settings.lyricPosition(12_345))
        assertEquals(12_345L, settings.playbackPosition(12_345))
    }

    @Test fun persistedValuesAreClampedToSupportedRanges() {
        assertEquals(LyricsSettings(70, -30_000), LyricsSettings(Int.MIN_VALUE, Int.MIN_VALUE).normalized())
        assertEquals(LyricsSettings(160, 30_000), LyricsSettings(Int.MAX_VALUE, Int.MAX_VALUE).normalized())
        assertEquals(LyricsSettings(130, 1_500), LyricsSettings(130, 1_500).normalized())
        assertEquals(0.7f, LyricsSettings(Int.MIN_VALUE).fontScale, 0f)
        assertEquals(1.6f, LyricsSettings(Int.MAX_VALUE).fontScale, 0f)
    }

    @Test fun positiveOffsetDelaysLineTransition() {
        val lyrics = LyricsReader.parse("[00:01.000]第一句\n[00:02.000]第二句")
        val settings = LyricsSettings(timeOffsetMs = 500)
        assertEquals(-1, lyrics.currentIndex(settings.lyricPosition(1_499)))
        assertEquals(0, lyrics.currentIndex(settings.lyricPosition(1_500)))
        assertEquals(0, lyrics.currentIndex(settings.lyricPosition(2_499)))
        assertEquals(1, lyrics.currentIndex(settings.lyricPosition(2_500)))
    }

    @Test fun negativeOffsetAdvancesLineTransition() {
        val lyrics = LyricsReader.parse("[00:01.000]第一句\n[00:02.000]第二句")
        val settings = LyricsSettings(timeOffsetMs = -500)
        assertEquals(-1, lyrics.currentIndex(settings.lyricPosition(499)))
        assertEquals(0, lyrics.currentIndex(settings.lyricPosition(500)))
        assertEquals(0, lyrics.currentIndex(settings.lyricPosition(1_499)))
        assertEquals(1, lyrics.currentIndex(settings.lyricPosition(1_500)))
    }

    @Test fun delayedLineAtZeroRemainsInactiveBeforeItsAdjustedStart() {
        val lyrics = LyricsReader.parse("[00:00.000]开场")
        val settings = LyricsSettings(timeOffsetMs = 500)
        assertEquals(-500L, settings.lyricPosition(0))
        assertEquals(-1, lyrics.currentIndex(settings.lyricPosition(0)))
        assertEquals(-1, lyrics.currentIndex(settings.lyricPosition(499)))
        assertEquals(0, lyrics.currentIndex(settings.lyricPosition(500)))
    }

    @Test fun lyricSeekReversesPositiveAndNegativeOffsets() {
        listOf(-30_000, -500, 0, 500, 30_000).forEach { offset ->
            val settings = LyricsSettings(timeOffsetMs = offset)
            val playback = settings.playbackPosition(60_000)
            assertEquals(60_000L + offset, playback)
            assertEquals(60_000L, settings.lyricPosition(playback))
        }
    }

    @Test fun advancedEarlyLineSeeksToBeginningOfTrack() {
        assertEquals(0L, LyricsSettings(timeOffsetMs = -1_500).playbackPosition(1_000))
        assertEquals(0L, LyricsSettings(timeOffsetMs = -1_500).playbackPosition(1_500))
        assertEquals(1L, LyricsSettings(timeOffsetMs = -1_500).playbackPosition(1_501))
    }

    @Test fun userOffsetCombinesWithExistingLrcOffsetExactlyOnce() {
        val lyrics = LyricsReader.parse("[offset:-250]\n[00:01.000]第一句")
        assertEquals(750L, lyrics.lines.single().timeMs)
        val delayed = LyricsSettings(timeOffsetMs = 500)
        assertEquals(1_250L, delayed.playbackPosition(lyrics.lines.single().timeMs))
        assertEquals(-1, lyrics.currentIndex(delayed.lyricPosition(1_249)))
        assertEquals(0, lyrics.currentIndex(delayed.lyricPosition(1_250)))
        val advanced = LyricsSettings(timeOffsetMs = -500)
        assertEquals(250L, advanced.playbackPosition(lyrics.lines.single().timeMs))
        assertEquals(-1, lyrics.currentIndex(advanced.lyricPosition(249)))
        assertEquals(0, lyrics.currentIndex(advanced.lyricPosition(250)))
    }

    @Test fun timingUsesSupportedBoundariesEvenForInvalidStoredOffsets() {
        assertEquals(-30_000L, LyricsSettings(timeOffsetMs = Int.MAX_VALUE).lyricPosition(0))
        assertEquals(30_000L, LyricsSettings(timeOffsetMs = Int.MIN_VALUE).lyricPosition(0))
        assertEquals(30_000L, LyricsSettings(timeOffsetMs = Int.MAX_VALUE).playbackPosition(0))
    }

    @Test fun timingDoesNotWrapAtLongBoundaries() {
        assertEquals(Long.MAX_VALUE, LyricsSettings(timeOffsetMs = -500).lyricPosition(Long.MAX_VALUE))
        assertEquals(Long.MIN_VALUE, LyricsSettings(timeOffsetMs = 500).lyricPosition(Long.MIN_VALUE))
        assertEquals(Long.MAX_VALUE, LyricsSettings(timeOffsetMs = 500).playbackPosition(Long.MAX_VALUE))
        assertEquals(0L, LyricsSettings(timeOffsetMs = -500).playbackPosition(Long.MIN_VALUE))
    }

    @Test fun labelsShowDirectionAndDecimalSecondsRegardlessOfDeviceLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("0.0 秒", LyricsSettings().offsetLabel)
            assertEquals("+0.5 秒", LyricsSettings(timeOffsetMs = 500).offsetLabel)
            assertEquals("−0.5 秒", LyricsSettings(timeOffsetMs = -500).offsetLabel)
            assertEquals("+30.0 秒", LyricsSettings(timeOffsetMs = Int.MAX_VALUE).offsetLabel)
            assertEquals("−30.0 秒", LyricsSettings(timeOffsetMs = Int.MIN_VALUE).offsetLabel)
        } finally {
            Locale.setDefault(original)
        }
    }
}
