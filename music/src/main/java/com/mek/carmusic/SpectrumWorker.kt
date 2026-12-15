package com.mek.carmusic

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Main-thread facade for the fullscreen stage. Each run owns a new mailbox and analyzer,
 * so a late FFT from a stopped view cannot publish into its replacement.
 */
@UnstableApi
internal class SpectrumWorker(val frame: SpectrumFrame) {
    var pulse = 0f
        private set
    var flux = 0f
        private set

    private var session: Session? = null
    private var stoppedAt = 0L

    fun start() {
        if (session != null) return
        clearFrame()
        session = Session(stoppedAt).also { it.start() }
    }

    fun stop() {
        val previous = session ?: return
        session = null
        stoppedAt = SystemClock.elapsedRealtime()
        previous.cancel()
        clearFrame()
    }

    /** Coalesces requests into a single wake-up. Sampling happens after the worker wakes. */
    fun request() {
        session?.request()
    }

    /** Called on each display tick. Never wait for publication or apply the same result twice. */
    fun consume(): Boolean {
        val run = session ?: return false
        if (!run.lock.tryLock()) return false
        try {
            if (!run.ready) return false
            run.ready = false
            if (run.count == 0 || SystemClock.elapsedRealtime() - run.writtenAt >= MAX_AGE_MS) {
                clearFrame()
            } else {
                run.bands.copyInto(frame.bands)
                run.peaks.copyInto(frame.peaks)
                run.pcm.copyInto(frame.samples)
                frame.level = run.level
                frame.bass = run.bass
                frame.sampleCount = run.count
                frame.sampleRate = run.rate
                frame.hasSignal = true
                pulse = run.pulse
                flux = run.flux
            }
            return true
        } finally {
            run.lock.unlock()
        }
    }

    private fun clearFrame() {
        frame.bands.fill(0f)
        frame.peaks.fill(0f)
        frame.samples.fill(0f)
        frame.level = 0f
        frame.bass = 0f
        frame.hasSignal = false
        frame.sampleRate = 0
        frame.sampleCount = 0
        pulse = 0f
        flux = 0f
    }

    /** Nested, not inner. This thread has no reference to the View or its drawing buffers. */
    private class Session(private val stoppedAt: Long) : Thread("CarMusic-Spectrum") {
        private val requested = AtomicBoolean()
        @Volatile private var closed = false

        // Only this fixed-size mailbox is shared. The FFT never runs under the lock.
        val lock = ReentrantLock()
        val bands = FloatArray(BANDS)
        val peaks = FloatArray(BANDS)
        val pcm = FloatArray(WINDOW)
        var ready = false
        var writtenAt = 0L
        var count = 0
        var rate = 0
        var level = 0f
        var bass = 0f
        var pulse = 0f
        var flux = 0f

        fun request() {
            if (!requested.getAndSet(true)) LockSupport.unpark(this)
        }

        fun cancel() {
            closed = true
            LockSupport.unpark(this)
        }

        override fun run() {
            val analyzer = SpectrumAnalyzer(BANDS, WINDOW)
            val samples = FloatArray(WINDOW)
            while (!closed) {
                if (!requested.getAndSet(false)) {
                    LockSupport.park(this)
                    continue
                }
                val write = SpectrumAudioTap.lastWriteMs
                val sampleRate = SpectrumAudioTap.sampleRate
                val available = SpectrumAudioTap.sampleCount.coerceIn(0L, WINDOW.toLong()).toInt()
                val now = SystemClock.elapsedRealtime()
                val fresh = write > stoppedAt && now - write < MAX_AGE_MS && available > 0 &&
                    SpectrumAudioTap.copyLatest(samples, available) &&
                    SpectrumAudioTap.sampleRate == sampleRate && SpectrumAudioTap.lastWriteMs >= write
                var audible = false
                if (fresh) {
                    for (i in 0 until available) {
                        val value = samples[i]
                        samples[i] = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
                        if (samples[i] != 0f) audible = true
                    }
                }
                if (closed) return
                if (audible) {
                    if (available < WINDOW) samples.fill(0f, available)
                    if (sampleRate != rate) analyzer.reset()
                    analyzer.update(samples, available, sampleRate, true, now)
                } else if (analyzer.hasSignal) {
                    analyzer.reset()
                }
                if (closed) return
                lock.withLock {
                    writtenAt = write
                    count = if (audible) available else 0
                    if (audible) {
                        samples.copyInto(pcm)
                        analyzer.bands.copyInto(bands)
                        analyzer.peaks.copyInto(peaks)
                        rate = sampleRate
                        level = analyzer.level
                        bass = analyzer.bass
                        pulse = analyzer.pulse
                        flux = analyzer.flux
                    }
                    ready = true
                }
            }
        }
    }

    private companion object {
        const val WINDOW = 2048
        const val BANDS = 48
        const val MAX_AGE_MS = 300L
    }
}
