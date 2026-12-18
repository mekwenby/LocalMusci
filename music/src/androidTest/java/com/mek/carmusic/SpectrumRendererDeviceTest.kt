package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class SpectrumRendererDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val bladeStyles = listOf(SpectrumStyle.BLADE_RIDGE, SpectrumStyle.BLADE_GEAR, SpectrumStyle.BLADE_PROJECTION)
    private val treasuryStyles = listOf(SpectrumStyle.TREASURY_GATES, SpectrumStyle.TREASURY_CHAIN, SpectrumStyle.TREASURY_RIFT)
    private val saberStyles = listOf(SpectrumStyle.SABER_LIGHT, SpectrumStyle.SABER_WIND, SpectrumStyle.SABER_AVALON)
    private val styles = listOf(
        SpectrumStyle.SPRING,
        SpectrumStyle.BEAT_GRID,
        SpectrumStyle.SUMMER,
        SpectrumStyle.AUTUMN,
        SpectrumStyle.WINTER,
        SpectrumStyle.SIDE_COLUMNS,
    ) + bladeStyles + treasuryStyles + saberStyles
    private val thumbnail = Surface(192, 120, preview = true)
    private val fullscreen = Surface(720, 960)

    @Test fun allRenderersAdjustQualityDuringPlayback() {
        val surface = Surface(480, 640)
        for (style in SpectrumStyle.entries) {
            val renderer = SpectrumRenderers.create(style, context)
            val frame = newFrame(style, surface)
            prepare(renderer, surface, frame)
            for (detail in intArrayOf(2, 0, 1, 2)) {
                frame.detail = detail
                frame.animMs += 50L
                assertDrawn("$style detail $detail", draw(renderer, surface, frame))
            }
        }
    }

    @Test fun bladeFieldReactsToBeatsExpandsAndFreezesWhenPaused() {
        for (style in bladeStyles + SpectrumStyle.BLADE_FIELD) verifyScenePlayback(style)
    }

    @Test fun treasuryScenesReactToBeatsExpandAndFreezeWhenPaused() {
        for (style in treasuryStyles) verifyScenePlayback(style)
    }

    @Test fun saberScenesReactToBeatsExpandAndFreezeWhenPaused() {
        for (style in saberStyles) verifyScenePlayback(style)
    }

    @Test fun saberLightResetsItsBatchesWhenSwitchingQualityAndLayout() {
        val style = SpectrumStyle.SABER_LIGHT
        val renderer = SpectrumRenderers.create(style, context)
        val frame = newFrame(style, fullscreen).apply {
            beatEnv = 1f
            setBands(FloatArray(BAND_COUNT) { 1f })
        }
        prepare(renderer, fullscreen, frame)
        // Fill every beam to its maximum segment count, then switch to shorter, sparser fans.
        val full = draw(renderer, fullscreen, frame)
        for (solo in listOf(true, false)) {
            frame.spectrumOnly = solo
            for (detail in 0..2) {
                frame.detail = detail
                frame.setBands(FloatArray(BAND_COUNT) { if (it % 7 == 0) 1f else 0f })
                val fresh = SpectrumRenderers.create(style, context)
                prepare(fresh, fullscreen, frame)
                assertArrayEquals("Stale light geometry at detail=$detail solo=$solo",
                    draw(fresh, fullscreen, frame), draw(renderer, fullscreen, frame))
            }
        }
        assertVisibleChange("Saber light bands with steady beat", full, draw(renderer, fullscreen, frame))
        frame.setBands(FloatArray(BAND_COUNT) { 1f })
        assertArrayEquals("Full fan after quality changes", full, draw(renderer, fullscreen, frame))
    }

    private fun verifyScenePlayback(style: SpectrumStyle) {
        val frame = newFrame(style, fullscreen).apply {
            level = .35f
            bass = .55f
            anchorVisible = true
            anchorCenterY = height * .42f
            anchorTop = height * .38f
            anchorBottom = height * .46f
            lyricsBottom = height * .72f
        }
        val renderer = SpectrumRenderers.create(style, context)
        prepare(renderer, fullscreen, frame)
        val steady = draw(renderer, fullscreen, frame)
        assertDrawn(style.name, steady)
        frame.audioPulse = 1f
        frame.beatEnv = 1f
        val hit = draw(renderer, fullscreen, frame)
        assertVisibleChange("$style beat", steady, hit)
        frame.animMs += 100
        val moving = draw(renderer, fullscreen, frame)
        assertVisibleChange("$style motion", hit, moving)
        frame.spectrumOnly = true
        val expanded = draw(renderer, fullscreen, frame)
        assertVisibleChange("$style solo layout", moving, expanded)
        frame.playing = false
        val paused = draw(renderer, fullscreen, frame)
        assertVisibleChange("$style pause", expanded, paused)
        frame.animMs += 100
        frame.audioPulse = 0f
        frame.beatEnv = 0f
        frame.setBands(FloatArray(BAND_COUNT))
        assertArrayEquals("Paused $style reacted to stale input", paused, draw(renderer, fullscreen, frame))
        val preview = newFrame(style, thumbnail)
        val previewRenderer = SpectrumRenderers.create(style, context, preview = true)
        prepare(previewRenderer, thumbnail, preview)
        assertDrawn("$style preview", draw(previewRenderer, thumbnail, preview))
    }

    @Test fun springRespondsToOnsetsMotionAndSpectrumOnlyWithSteadyBands() {
        val surface = Surface(960, 540)
        val frame = newFrame(SpectrumStyle.SPRING, surface).apply {
            level = .35f
            bass = .55f
            audioPulse = 0f
            spectrumOnly = false
        }
        val renderer = SpectrumRenderers.create(SpectrumStyle.SPRING, context)
        prepare(renderer, surface, frame)
        val steady = draw(renderer, surface, frame)

        frame.audioPulse = 1f
        assertVisibleChange("Spring onset", steady, draw(renderer, surface, frame))
        frame.audioPulse = 0f
        frame.animMs += 100L
        val drifting = draw(renderer, surface, frame)
        assertVisibleChange("Spring motion between onsets", steady, drifting)

        frame.spectrumOnly = true
        val expanded = draw(renderer, surface, frame)
        assertVisibleChange("Spring spectrum-only layout", drifting, expanded)
        frame.playing = false
        val paused = draw(renderer, surface, frame)
        assertVisibleChange("Spring spectrum-only pause", expanded, paused)
        frame.audioPulse = 1f
        assertArrayEquals("Paused spring reacted to a stale onset", paused, draw(renderer, surface, frame))
    }

    @Test fun playingWithoutSignalIgnoresSyntheticBandsButRespondsToMeasuredBands() {
        forEachSurface { style, surface ->
            val frame = newFrame(style, surface)
            val renderer = SpectrumRenderers.create(style, context)
            prepare(renderer, surface, frame)

            // Keep playback, clock and other inputs fixed while changing the analyzer's bands.
            frame.hasSignal = false
            val idle = draw(renderer, surface, frame)
            frame.setBands(signalBands(low = false))
            assertArrayEquals("$style $surface: synthetic bands changed the idle drawing",
                idle, draw(renderer, surface, frame))

            frame.hasSignal = true
            val high = draw(renderer, surface, frame)
            assertVisibleChange("$style $surface: measured signal vs no signal", idle, high)
            frame.setBands(signalBands(low = true))
            assertVisibleChange("$style $surface: different measured bands", high, draw(renderer, surface, frame))
        }
    }

    @Test fun freshSilenceAndPauseDoNotDrawStaleSignal() {
        forEachSurface { style, surface ->
            val frame = newFrame(style, surface)
            val renderer = SpectrumRenderers.create(style, context)
            frame.level = .55f
            frame.bass = .65f
            frame.beatEnv = .85f
            prepare(renderer, surface, frame)
            val live = draw(renderer, surface, frame)

            frame.playing = false // Deliberately leave hasSignal and the previous audio data intact.
            val pausedWithStaleSignal = draw(renderer, surface, frame)
            assertVisibleChange("$style $surface: playing vs paused", live, pausedWithStaleSignal)
            frame.setBands(FloatArray(BAND_COUNT))
            frame.samples.fill(0f)
            frame.level = 0f
            frame.bass = 0f
            frame.beatEnv = 0f
            assertArrayEquals("$style $surface: paused drawing depended on stale audio",
                pausedWithStaleSignal, draw(renderer, surface, frame))

            frame.playing = true // Fresh PCM can contain only zeros; this is not the no-signal path.
            val silence = draw(renderer, surface, frame)
            assertDrawn("$style $surface: fresh silence", silence)
            assertVisibleChange("$style $surface: measured signal vs fresh silence", live, silence)
        }
    }

    @Test fun emptyShortAndNonFiniteAudioDataCanBeDrawn() {
        forEachSurface { style, surface ->
            val frame = newFrame(style, surface)
            val renderer = SpectrumRenderers.create(style, context)
            prepare(renderer, surface, frame)

            frame.setBands(floatArrayOf())
            frame.samples = floatArrayOf()
            frame.sampleCount = 0
            assertDrawn("$style $surface: empty arrays", draw(renderer, surface, frame))

            frame.setBands(floatArrayOf(.25f, .85f))
            frame.peaks = floatArrayOf(.85f)
            frame.displayPeaks = floatArrayOf()
            frame.bandCenters = floatArrayOf(frame.width * .5f)
            frame.samples = floatArrayOf(.25f)
            frame.sampleCount = frame.samples.size
            assertDrawn("$style $surface: short, mismatched arrays", draw(renderer, surface, frame))

            val invalidBands = FloatArray(BAND_COUNT) {
                when (it % 4) {
                    0 -> .8f
                    1 -> Float.NaN
                    2 -> Float.POSITIVE_INFINITY
                    else -> Float.NEGATIVE_INFINITY
                }
            }
            frame.setBands(FloatArray(BAND_COUNT) { index ->
                val value = invalidBands[index]
                if (value.isFinite()) value else 0f
            })
            val sanitized = draw(renderer, surface, frame)
            frame.setBands(invalidBands)
            assertArrayEquals("$style $surface: non-finite bands did not behave like zero",
                sanitized, draw(renderer, surface, frame))

            frame.level = Float.NEGATIVE_INFINITY
            frame.bass = Float.NaN
            frame.beatEnv = Float.POSITIVE_INFINITY
            frame.samples = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
            frame.sampleCount = frame.samples.size
            assertDrawn("$style $surface: non-finite frame metrics and samples", draw(renderer, surface, frame))
        }
    }

    @Test fun reusedRendererRebuildsItsDrawingWhenResized() {
        for (style in styles) {
            val reused = SpectrumRenderers.create(style, context)
            for (surface in listOf(thumbnail, fullscreen, Surface(540, 800), thumbnail)) {
                val frame = newFrame(style, surface)
                val fresh = SpectrumRenderers.create(style, context)
                prepare(reused, surface, frame)
                prepare(fresh, surface, frame)

                frame.hasSignal = false
                val resized = draw(reused, surface, frame)
                assertDrawn("$style $surface: resized idle drawing", resized)
                assertArrayEquals("$style $surface: resized drawing differs from a fresh renderer",
                    draw(fresh, surface, frame), resized)

                frame.hasSignal = true
                assertVisibleChange("$style $surface: signal after resize", resized, draw(reused, surface, frame))
            }
        }
    }

    private fun forEachSurface(test: (SpectrumStyle, Surface) -> Unit) {
        for (style in styles) {
            for (surface in listOf(thumbnail, fullscreen)) test(style, surface)
        }
    }

    private fun newFrame(style: SpectrumStyle, surface: Surface) = SpectrumFrame().apply {
        width = surface.width.toFloat()
        height = surface.height.toFloat()
        density = 2.25f
        palette = style.fixedPalette
        playing = true
        hasSignal = true
        timeMs = 1_200L
        animMs = timeMs
        samples = FloatArray(2048) { .55f * sin(it * .11f) }
        sampleCount = samples.size
        setBands(signalBands(low = true))
    }

    private fun SpectrumFrame.setBands(values: FloatArray) {
        bands = values
        displayBands = values.copyOf()
        peaks = values.copyOf()
        displayPeaks = values.copyOf()
        bandCenters = FloatArray(values.size) { (it + .5f) * width / values.size }
    }

    private fun signalBands(low: Boolean) = FloatArray(BAND_COUNT) {
        if ((it < BAND_COUNT / 2) == low) .85f else .12f
    }

    private fun prepare(renderer: SpectrumRenderer, surface: Surface, frame: SpectrumFrame) {
        renderer.onSizeChanged(frame)
        if (surface.preview) renderer.warmUp(frame)
    }

    private fun draw(renderer: SpectrumRenderer, surface: Surface, frame: SpectrumFrame): IntArray {
        val (width, height) = surface
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            renderer.draw(Canvas(bitmap), frame)
            return IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun assertDrawn(label: String, pixels: IntArray) {
        assertTrue("$label: renderer left the bitmap transparent", pixels.any { Color.alpha(it) != 0 })
    }

    private fun assertVisibleChange(label: String, before: IntArray, after: IntArray) {
        // Ignore tiny color differences and demand a changed area, without pinning any geometry.
        val minimumPixels = maxOf(4, before.size / 1_000)
        var changed = 0
        for (index in before.indices) {
            val a = before[index]
            val b = after[index]
            if (abs(Color.red(a) - Color.red(b)) >= 12 ||
                abs(Color.green(a) - Color.green(b)) >= 12 ||
                abs(Color.blue(a) - Color.blue(b)) >= 12 ||
                abs(Color.alpha(a) - Color.alpha(b)) >= 12
            ) {
                if (++changed >= minimumPixels) return
            }
        }
        fail("$label: only $changed pixels visibly changed (expected at least $minimumPixels)")
    }

    private data class Surface(val width: Int, val height: Int, val preview: Boolean = false) {
        override fun toString() = "${width}x$height"
    }

    private companion object {
        const val BAND_COUNT = 48
    }
}
