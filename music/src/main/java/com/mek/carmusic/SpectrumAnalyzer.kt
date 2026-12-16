package com.mek.carmusic

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Turns a short mono PCM window into a smoothed, log-spaced spectrum.
 *
 * This class is deliberately free of Android imports so it can be unit tested on the JVM.
 * A single instance belongs to one analysis thread; all buffers are reused between frames.
 *
 * Every smoothing coefficient is derived from the real elapsed time, so the animation feels
 * the same at 60 Hz, 120 Hz, or after a dropped frame instead of depending on the call rate.
 */
class SpectrumAnalyzer(
    val bandCount: Int = 48,
    private val fftSize: Int = 2048,
) {
    init {
        require(bandCount > 0 && fftSize >= 64 && fftSize and (fftSize - 1) == 0)
    }

    val bands = FloatArray(bandCount)
    val peaks = FloatArray(bandCount)
    var level = 0f
        private set
    var bass = 0f
        private set
    var hasSignal = false
        private set

    /** Positive spectral change of the latest frame, 0..1. */
    var flux = 0f
        private set

    /** Short onset envelope used for beat pulses; decays with real time. */
    var pulse = 0f
        private set

    /** True only on the update that detected an onset. */
    var onset = false
        private set

    private val window = FloatArray(fftSize) {
        0.5f - 0.5f * cos(2.0 * PI * it / (fftSize - 1)).toFloat()
    }
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)
    private val bitShift = 31 - Integer.numberOfLeadingZeros(fftSize)
    private val bitReverse = IntArray(fftSize) { Integer.reverse(it) ushr (32 - bitShift) }
    private val cosTable = FloatArray(fftSize / 2) { cos(2.0 * PI * it / fftSize).toFloat() }
    private val sinTable = FloatArray(fftSize / 2) { sin(2.0 * PI * it / fftSize).toFloat() }
    private val bandStart = IntArray(bandCount)
    private val bandEnd = IntArray(bandCount)
    private val bandTilt = FloatArray(bandCount)
    private val targets = FloatArray(bandCount)
    private var bandSampleRate = 0
    private var idlePhase = 0f
    private var autoGain = 1f
    private var lastUpdateMs = Long.MIN_VALUE
    private var fluxFast = 0f
    private var fluxSlow = 0f

    private val defaultDt = .032f
    private val attackTau = .06f
    private val releaseTau = .28f
    private val levelAttackTau = .05f
    private val levelReleaseTau = .22f
    private val gainTau = .30f
    private val fluxFastTau = .05f
    private val fluxSlowTau = .60f
    private val pulseTau = .12f
    private val peakDecayPerSec = .18f
    private val idleTau = .30f

    /**
     * @param samples mono samples, newest window starts at index 0; may be zero-padded at the end
     * @param sampleCount valid sample count, at most [fftSize]
     * @param fresh false means no recent PCM; an idle waveform is produced instead
     */
    fun update(samples: FloatArray, sampleCount: Int, sampleRate: Int, fresh: Boolean, nowMs: Long) {
        if (!fresh) {
            idle(nowMs)
            return
        }
        hasSignal = true
        val dt = deltaSeconds(nowMs)
        val rate = sampleRate.takeIf { it in 8_000..384_000 } ?: 44_100
        ensureBands(rate)
        val count = min(sampleCount, min(samples.size, fftSize)).coerceAtLeast(0)
        re.fill(0f)
        im.fill(0f)
        var sumSq = 0.0
        for (i in 0 until count) {
            val value = if (samples[i].isFinite()) samples[i].coerceIn(-1f, 1f) else 0f
            sumSq += value * value
            re[i] = value * window[i]
        }
        val rawLevel = if (count == 0) 0f else sqrt(sumSq / count).toFloat().coerceIn(0f, 1f)
        if (rawLevel > .0015f) {
            val desired = (.075f / rawLevel).coerceIn(1f, 10f)
            autoGain += (desired - autoGain) * (1f - exp(-dt / gainTau))
        }
        val targetLevel = (rawLevel * autoGain).coerceIn(0f, 1f)
        level += (targetLevel - level) * (1f - exp(-dt / if (targetLevel > level) levelAttackTau else levelReleaseTau))
        fft()
        val nyquistBin = fftSize / 2
        var fluxSum = 0f
        val attack = 1f - exp(-dt / attackTau)
        val release = 1f - exp(-dt / releaseTau)
        for (band in 0 until bandCount) {
            var magnitude = 0f
            for (bin in bandStart[band] until bandEnd[band].coerceAtMost(nyquistBin)) {
                val value = re[bin] * re[bin] + im[bin] * im[bin]
                if (value > magnitude) magnitude = value
            }
            val amplitude = sqrt(magnitude) / (fftSize / 2f) * autoGain
            val db = 20f * log10(max(1e-6f, amplitude))
            val normalized = ((db + 60f) / 60f).coerceIn(0f, 1f)
            val target = (normalized * bandTilt[band]).coerceIn(0f, 1f)
            fluxSum += max(0f, target - targets[band])
            targets[band] = target
            val coefficient = if (target > bands[band]) attack else release
            bands[band] += (target - bands[band]) * coefficient
            peaks[band] = max(peaks[band] - peakDecayPerSec * dt, bands[band])
        }
        flux = (fluxSum / bandCount).coerceIn(0f, 1f)
        fluxFast += (flux - fluxFast) * (1f - exp(-dt / fluxFastTau))
        fluxSlow += (flux - fluxSlow) * (1f - exp(-dt / fluxSlowTau))
        pulse *= exp(-dt / pulseTau)
        onset = fluxFast > .005f && flux > fluxSlow * 1.35f + .006f && rawLevel > .002f
        if (onset) pulse = max(pulse, (.35f + flux * 6f).coerceIn(0f, 1f))
        var low = 0f
        for (band in 0 until min(8, bandCount)) low += bands[band]
        bass = (low / min(8, bandCount).coerceAtLeast(1)).coerceIn(0f, 1f)
    }

    fun idle(nowMs: Long) {
        hasSignal = false
        val dt = deltaSeconds(nowMs)
        idlePhase = (nowMs / 1000f) % 1_000f
        val coefficient = 1f - exp(-dt / idleTau)
        for (band in 0 until bandCount) {
            val target = .035f + .055f * (.5f + .5f * sin(idlePhase * 1.3f + band * .52f))
            bands[band] += (target - bands[band]) * coefficient
            peaks[band] = max(peaks[band] - peakDecayPerSec * dt, bands[band])
            targets[band] = 0f
        }
        val targetLevel = .045f + .02f * (.5f + .5f * sin(idlePhase * .8f))
        level += (targetLevel - level) * (1f - exp(-dt / levelReleaseTau))
        bass = level
        flux = 0f
        fluxFast = 0f
        fluxSlow = 0f
        onset = false
        pulse *= exp(-dt / pulseTau)
    }

    fun settle() {
        bands.fill(0f)
        peaks.fill(0f)
        targets.fill(0f)
        level = 0f
        bass = 0f
        flux = 0f
        pulse = 0f
        onset = false
        fluxFast = 0f
        fluxSlow = 0f
        hasSignal = false
        lastUpdateMs = Long.MIN_VALUE
    }

    fun reset() {
        settle()
        bandSampleRate = 0
        idlePhase = 0f
        autoGain = 1f
    }

    /** Real elapsed seconds since the previous analysis call, clamped for stalled frames. */
    private fun deltaSeconds(nowMs: Long): Float {
        val raw = if (lastUpdateMs == Long.MIN_VALUE || nowMs <= lastUpdateMs) {
            defaultDt
        } else {
            (nowMs - lastUpdateMs) / 1000f
        }
        lastUpdateMs = nowMs
        return raw.coerceIn(.001f, .1f)
    }

    private fun ensureBands(sampleRate: Int) {
        if (sampleRate == bandSampleRate) return
        bandSampleRate = sampleRate
        val nyquist = sampleRate / 2f
        val low = 50f.coerceAtMost(nyquist * .25f)
        val high = min(16_000f, nyquist * .95f).coerceAtLeast(low * 1.2f)
        val lowLog = ln(low)
        val span = ln(high / low)
        val maxBin = fftSize / 2 - 1
        for (band in 0 until bandCount) {
            val startHz = exp(lowLog + span * band / bandCount).toFloat()
            val endHz = exp(lowLog + span * (band + 1) / bandCount).toFloat()
            val start = (startHz * fftSize / sampleRate).toInt().coerceIn(1, maxBin)
            val end = (endHz * fftSize / sampleRate).toInt().coerceIn(start + 1, maxBin + 1)
            bandStart[band] = start
            bandEnd[band] = end
            // Gentle presence tilt keeps the mids visible instead of letting bass dominate.
            val center = sqrt(startHz * endHz)
            bandTilt[band] = (0.72f + 0.28f * (ln(center / low) / span)).coerceIn(0.65f, 1f)
        }
    }

    private fun fft() {
        for (i in 0 until fftSize) {
            val j = bitReverse[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var length = 2
        while (length <= fftSize) {
            val half = length / 2
            val step = fftSize / length
            var start = 0
            while (start < fftSize) {
                for (j in 0 until half) {
                    val table = j * step
                    val c = cosTable[table]
                    val s = sinTable[table]
                    val a = start + j
                    val b = a + half
                    val tr = re[b] * c + im[b] * s
                    val ti = im[b] * c - re[b] * s
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
                start += length
            }
            length = length shl 1
        }
    }
}
