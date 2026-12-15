package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SpectrumStyleTest {
    @Test fun themeHasNoFixedPalette() {
        assertNull(SpectrumStyle.THEME.fixedPalette)
    }

    @Test fun sixteenFixedStylesHaveDistinctPalettes() {
        val fixed = SpectrumStyle.entries.filter { it != SpectrumStyle.THEME }
        assertEquals(16, fixed.size)
        fixed.forEach { assertNotNull("${it.name} needs a palette", it.fixedPalette) }
        assertEquals(fixed.size, fixed.map { it.fixedPalette!! }.toSet().size)
    }

    @Test fun fixedAccentsMatchTheDesign() {
        val expected = mapOf(
            SpectrumStyle.LED_EQUALIZER to 0xFF32E6BE.toInt(),
            SpectrumStyle.RADIAL_CORONA to 0xFFFFB703.toInt(),
            SpectrumStyle.SIDE_COLUMNS to 0xFFFFBE72.toInt(),
            SpectrumStyle.PHOSPHOR_SCOPE to 0xFF39FF14.toInt(),
            SpectrumStyle.STARDUST to 0xFF9BF6FF.toInt(),
            SpectrumStyle.TIME_TUNNEL to 0xFF00E5FF.toInt(),
            SpectrumStyle.SPECTRUM_RIBBON to 0xFFAF8CFF.toInt(),
            SpectrumStyle.BEAT_GRID to 0xFF94E85E.toInt(),
        )
        expected.forEach { (style, accent) ->
            assertEquals(style.name, accent, style.fixedPalette!!.accent)
        }
    }

    @Test fun persistedNamesRoundTripAndFallBack() {
        SpectrumStyle.entries.forEach { assertEquals(it, SpectrumStyle.fromPersisted(it.name)) }
        assertEquals(SpectrumStyle.THEME, SpectrumStyle.fromPersisted(null))
        assertEquals(SpectrumStyle.THEME, SpectrumStyle.fromPersisted("bogus"))
        listOf("MIRROR_WINGS", "LIQUID_AURORA", "WATERFALL", "VINYL_GROOVES").forEach {
            assertEquals("removed style $it", SpectrumStyle.THEME, SpectrumStyle.fromPersisted(it))
        }
        listOf("THEME", "RADIAL_CORONA", "PHOSPHOR_SCOPE", "STARDUST", "TIME_TUNNEL", "SIDE_COLUMNS", "SPECTRUM_RIBBON", "BEAT_GRID").forEach {
            assertEquals(it, SpectrumStyle.fromPersisted(it).name)
        }
    }
}