package com.mek.carmusic

import java.util.Locale
import kotlin.math.abs

/** Positive offsets delay lyrics; negative offsets advance them. */
data class LyricsSettings(
    val fontSizePercent: Int = 100,
    val timeOffsetMs: Int = 0
) {
    companion object {
        const val FONT_MIN = 70
        const val FONT_MAX = 160
        const val FONT_STEP = 10
        const val OFFSET_MIN = -30_000
        const val OFFSET_MAX = 30_000
        const val OFFSET_STEP = 500
    }

    fun normalized(): LyricsSettings = copy(
        fontSizePercent = fontSizePercent.coerceIn(FONT_MIN, FONT_MAX),
        timeOffsetMs = timeOffsetMs.coerceIn(OFFSET_MIN, OFFSET_MAX)
    )

    val fontScale: Float
        get() = fontSizePercent.coerceIn(FONT_MIN, FONT_MAX) / 100f

    val offsetLabel: String
        get() {
            val offset = boundedOffset
            val sign = when {
                offset > 0 -> "+"
                offset < 0 -> "−"
                else -> ""
            }
            return String.format(Locale.ROOT, "%s%.1f 秒", sign, abs(offset) / 1_000.0)
        }

    /** Keep negative positions so a delayed first line stays inactive until its time. */
    fun lyricPosition(playbackPositionMs: Long): Long = addSaturated(playbackPositionMs, -boundedOffset.toLong())

    /** Reverse the display offset when seeking to a lyric line. */
    fun playbackPosition(lyricTimeMs: Long): Long = addSaturated(lyricTimeMs, boundedOffset.toLong()).coerceAtLeast(0)

    private val boundedOffset: Int
        get() = timeOffsetMs.coerceIn(OFFSET_MIN, OFFSET_MAX)

    private fun addSaturated(value: Long, delta: Long): Long = when {
        delta > 0 && value > Long.MAX_VALUE - delta -> Long.MAX_VALUE
        delta < 0 && value < Long.MIN_VALUE - delta -> Long.MIN_VALUE
        else -> value + delta
    }
}
