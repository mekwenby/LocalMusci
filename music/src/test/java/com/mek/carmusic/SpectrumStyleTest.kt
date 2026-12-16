package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Test

class SpectrumStyleTest {
    @Test fun nineteenDistinctPalettesAndSeasonPreviews() {
        val styles = SpectrumStyle.entries
        assertEquals(19, styles.size)
        assertEquals(listOf("春", "夏", "秋", "冬"), styles.take(4).map { it.label })
        assertEquals(styles.size, styles.map { it.fixedPalette }.toSet().size)
        assertEquals(SpectrumStyle.BLADE_FIELD, styles.last())
        assertEquals("无限剑制 · 剑之丘", SpectrumStyle.BLADE_FIELD.label)
    }

    @Test fun fixedAccentsMatchTheDesign() {
        val expected = mapOf(
            SpectrumStyle.SPRING to 0xFFFFA8C6.toInt(),
            SpectrumStyle.SUMMER to 0xFF42E7E4.toInt(),
            SpectrumStyle.AUTUMN to 0xFFFF9253.toInt(),
            SpectrumStyle.WINTER to 0xFF99E6FF.toInt(),
            SpectrumStyle.LED_EQUALIZER to 0xFF32E6BE.toInt(),
            SpectrumStyle.RADIAL_CORONA to 0xFFFFB703.toInt(),
            SpectrumStyle.SIDE_COLUMNS to 0xFFFFBE72.toInt(),
            SpectrumStyle.STARDUST to 0xFF9BF6FF.toInt(),
            SpectrumStyle.TIME_TUNNEL to 0xFF00E5FF.toInt(),
            SpectrumStyle.BEAT_GRID to 0xFF94E85E.toInt(),
            SpectrumStyle.BLADE_FIELD to 0xFFFF6038.toInt(),
        )
        expected.forEach { (style, accent) ->
            assertEquals(style.name, accent, style.fixedPalette.accent)
        }
        val blade = SpectrumStyle.BLADE_FIELD.fixedPalette
        assertEquals(0xFF100E12.toInt(), blade.background)
        assertEquals(0xFF68DFFF.toInt(), blade.secondary)
        assertEquals(0xFFFFE3AC.toInt(), blade.hot)
    }

    @Test fun persistedNamesRoundTripAndFallBack() {
        SpectrumStyle.entries.forEach { assertEquals(it, SpectrumStyle.fromPersisted(it.name)) }
        assertEquals(SpectrumStyle.SPRING, SpectrumStyle.fromPersisted(null))
        assertEquals(SpectrumStyle.SPRING, SpectrumStyle.fromPersisted("bogus"))
        listOf("THEME", "PHOSPHOR_SCOPE", "SPECTRUM_RIBBON", "MIRROR_WINGS", "LIQUID_AURORA", "WATERFALL", "VINYL_GROOVES").forEach {
            assertEquals("removed style $it", SpectrumStyle.SPRING, SpectrumStyle.fromPersisted(it))
        }
    }
}
