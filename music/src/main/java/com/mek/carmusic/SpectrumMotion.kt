package com.mek.carmusic

import kotlin.math.exp
import kotlin.math.max

/** Interpolate between FFT results using actual presentation time. */
internal class SpectrumMotion(count: Int) {
    val bands = FloatArray(count)
    val peaks = FloatArray(count)
    var audioPulse = 0f
        private set
    var beat = 0f
        private set

    fun advance(analyzer: SpectrumAnalyzer, dt: Float) {
        if (analyzer.hasSignal) advance(analyzer.bands, analyzer.bass, analyzer.pulse, dt)
    }

    fun advance(measured: FloatArray, bass: Float, pulse: Float, dt: Float) {
        if (dt <= 0f) return
        val attack = 1f - exp(-dt / .021f)
        val release = 1f - exp(-dt / .06f)
        for (i in bands.indices) {
            val delta = measured[i] - bands[i]
            bands[i] += delta * if (delta > 0f) attack else release
            peaks[i] = max(peaks[i] - .34f * dt, bands[i])
        }
        // A short attack picks out a drum even under a sustained bass note.
        audioPulse += (pulse - audioPulse) * attack
        val target = (bass * .80f + audioPulse * .84f).coerceAtMost(1f)
        beat += (target - beat) * if (target > beat) attack else release
    }

    fun reset() {
        bands.fill(0f)
        peaks.fill(0f)
        audioPulse = 0f
        beat = 0f
    }
}
