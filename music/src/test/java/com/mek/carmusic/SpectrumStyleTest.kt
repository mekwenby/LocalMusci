package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Test

class SpectrumStyleTest {
    @Test fun distinctPalettesAndPreviewGroups() {
        val styles = SpectrumStyle.entries
        assertEquals(28, styles.size)
        assertEquals(listOf("春", "夏", "秋", "冬"), styles.take(4).map { it.label })
        assertEquals(styles.size, styles.map { it.fixedPalette }.toSet().size)
        val bladeScenes = listOf(SpectrumStyle.BLADE_RIDGE, SpectrumStyle.BLADE_GEAR,
            SpectrumStyle.BLADE_PROJECTION, SpectrumStyle.BLADE_FIELD)
        val treasuryScenes = listOf(SpectrumStyle.TREASURY_GATES, SpectrumStyle.TREASURY_CHAIN,
            SpectrumStyle.TREASURY_RIFT)
        val saberScenes = listOf(SpectrumStyle.SABER_LIGHT, SpectrumStyle.SABER_WIND,
            SpectrumStyle.SABER_AVALON)
        val scenes = bladeScenes + treasuryScenes + saberScenes
        assertEquals(scenes, styles.takeLast(scenes.size))
        assertEquals(bladeScenes, styles.filter { it.isBladeScene })
        assertEquals(treasuryScenes, styles.filter { it.isTreasuryScene })
        assertEquals(saberScenes, styles.filter { it.isSaberScene })
        assertEquals(scenes, styles.filter { it.edgeToEdge })
        assertEquals("无限剑制 · 剑之丘", SpectrumStyle.BLADE_FIELD.label)
        assertEquals(listOf("王之财宝 · 千门齐射", "王之财宝 · 天之锁", "王之财宝 · 天地乖离"),
            treasuryScenes.map { it.label })
        assertEquals(listOf("誓约胜利 · 圣剑解放", "誓约胜利 · 风王结界", "誓约胜利 · 遥远理想乡"),
            saberScenes.map { it.label })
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
            SpectrumStyle.BLADE_RIDGE to 0xFFFF9B47.toInt(),
            SpectrumStyle.BLADE_GEAR to 0xFFFFBA52.toInt(),
            SpectrumStyle.BLADE_PROJECTION to 0xFF4CEFFF.toInt(),
            SpectrumStyle.BLADE_FIELD to 0xFFFF6038.toInt(),
            SpectrumStyle.TREASURY_GATES to 0xFFFFDA88.toInt(),
            SpectrumStyle.TREASURY_CHAIN to 0xFF7FEFDB.toInt(),
            SpectrumStyle.TREASURY_RIFT to 0xFFFF9174.toInt(),
            SpectrumStyle.SABER_LIGHT to 0xFFFFDA83.toInt(),
            SpectrumStyle.SABER_WIND to 0xFF75F5DF.toInt(),
            SpectrumStyle.SABER_AVALON to 0xFFD2BBFF.toInt(),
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
