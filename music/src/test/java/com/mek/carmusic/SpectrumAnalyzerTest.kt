package com.mek.carmusic

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectrumAnalyzerTest {
    private val sampleRate = 44_100
    private val size = 2048

    @Test fun displayedEnergyFollowsOnsetsAndClearsOnStop() {
        val analyzer = SpectrumAnalyzer()
        val motion = SpectrumMotion(analyzer.bandCount)
        val tone = burstSignal()
        analyzer.update(tone, size, sampleRate, true, 0L)
        motion.advance(analyzer, .033f)
        assertTrue(motion.audioPulse > .1f && motion.beat > .1f)
        assertTrue(motion.bands.any { it > 0f })
        val silence = FloatArray(size)
        repeat(60) {
            analyzer.update(silence, size, sampleRate, true, (it + 1) * 33L)
            motion.advance(analyzer, .033f)
        }
        assertTrue(motion.beat < .01f && motion.audioPulse < .01f)
        analyzer.update(tone, size, sampleRate, true, 2_100L)
        motion.advance(analyzer, .033f)
        assertTrue(motion.peaks.any { it > 0f })
        motion.reset()
        assertTrue(motion.bands.all { it == 0f } && motion.peaks.all { it == 0f })
        assertTrue(motion.beat == 0f && motion.audioPulse == 0f)
    }

    @Test fun invalidSamplesDoNotPoisonFutureFrames() {
        val analyzer = SpectrumAnalyzer()
        val invalid = floatArrayOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)
        analyzer.update(invalid, invalid.size, sampleRate, true, 0L)
        assertTrue(analyzer.level == 0f && analyzer.bands.all { it == 0f })
        analyzer.update(sine(440f), size, sampleRate, true, 33L)
        assertTrue(analyzer.level > 0f && analyzer.bands.all { it.isFinite() })
    }

    @Test fun sineWavePeaksInTheExpectedBand() {
        val analyzer = SpectrumAnalyzer()
        analyzer.update(sine(440f), size, sampleRate, true, 0L)
        val maxBand = analyzer.bands.indices.maxByOrNull { analyzer.bands[it] } ?: -1
        assertTrue("440 Hz should land in the lower-middle bands, got $maxBand", maxBand in 16..21)
        assertTrue("the visible level should rise", analyzer.level > .1f)
        assertTrue("the bars should rise", analyzer.bands.maxOrNull()!! > .1f)
        analyzer.bands.indices.forEach { band ->
            assertTrue("peak $band must not sit below its bar", analyzer.peaks[band] + .0001f >= analyzer.bands[band])
        }
    }

    @Test fun silenceDecaysToZero() {
        val analyzer = SpectrumAnalyzer()
        analyzer.update(sine(880f), size, sampleRate, true, 0L)
        repeat(40) { analyzer.update(FloatArray(size), size, sampleRate, true, it * 33L) }
        assertTrue("silence should not keep the bars up", analyzer.bands.all { it < .02f })
        assertTrue("silence should not keep the level up", analyzer.level < .02f)
    }

    @Test fun idleFallbackStaysSubtleAndSettles() {
        val analyzer = SpectrumAnalyzer()
        analyzer.settle()
        analyzer.idle(1_000L)
        assertTrue("idle bars stay low", analyzer.bands.all { it in 0f..0.15f })
        assertTrue("idle level stays low", analyzer.level in 0f..0.15f)
        assertTrue("idle is marked as no signal", !analyzer.hasSignal)
        analyzer.idle(1_100L)
        assertTrue(analyzer.bands.maxOrNull()!! >= 0f)
    }

    @Test fun smoothingIsFrameRateIndependent() {
        val fast = SpectrumAnalyzer()
        val slow = SpectrumAnalyzer()
        val tone = sine(440f)
        repeat(30) { fast.update(tone, size, sampleRate, true, 1_000L + (it * 16.7f).toLong()) }
        repeat(15) { slow.update(tone, size, sampleRate, true, 1_000L + (it * 33.3f).toLong()) }
        fast.bands.indices.forEach { band ->
            assertTrue("band $band diverges between frame rates",
                abs(fast.bands[band] - slow.bands[band]) < .03f)
        }
        assertTrue("level diverges between frame rates", abs(fast.level - slow.level) < .03f)
    }

    @Test fun onsetPulseFiresOnEnergyJumpAndDecays() {
        val analyzer = SpectrumAnalyzer()
        repeat(20) { analyzer.update(FloatArray(size), size, sampleRate, true, 2_000L + it * 33L) }
        val burst = burstSignal()
        analyzer.update(burst, size, sampleRate, true, 2_000L + 20 * 33L)
        assertTrue("a sudden burst should register an onset", analyzer.onset)
        assertTrue("the burst should raise the pulse", analyzer.pulse > .1f)
        assertTrue("the burst should register spectral flux", analyzer.flux > 0f)
        repeat(12) { analyzer.update(burst, size, sampleRate, true, 2_000L + (21 + it) * 33L) }
        assertFalse("a steady tone should not retrigger", analyzer.onset)
        assertTrue("the pulse should decay", analyzer.pulse < .05f)
    }

    private fun sine(frequency: Float): FloatArray = FloatArray(size) { index ->
        (.5 * sin(2.0 * PI * frequency * index / sampleRate)).toFloat()
    }

    private fun burstSignal(): FloatArray = FloatArray(size) { index ->
        val phase = 2.0 * PI * index / sampleRate
        (.12 * (sin(phase * 220) + sin(phase * 440) + sin(phase * 880) +
            sin(phase * 1760) + sin(phase * 3520))).toFloat()
    }
}
