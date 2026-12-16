package com.mek.carmusic

import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.View
import android.view.Window
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin

/** Opt in with -e spectrumWindows true. Exercise the actual window and RenderThread with fixed input. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SpectrumWindowMetricsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()

    @Test fun measureWindows() {
        assumeTrue(args.getString("spectrumWindows") == "true")
        val warmMs = args.getString("spectrumWarmupMs")?.toLong() ?: 1_000L
        val sampleMs = args.getString("spectrumSampleMs")?.toLong() ?: 3_000L
        require(warmMs >= 0 && sampleMs > 0)
        report("kind,detail,solo,style,width,height,target_fps,warmup_ms,sample_ms,draws,fps,drop_ratio," +
            "metrics,metrics_lost,total_p50_ns,total_p95_ns,late_ratio,gpu_samples,gpu_p95_ns")
        val thread = HandlerThread("spectrum-frame-metrics").apply { start() }
        try {
            val handler = Handler(thread.looper)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                for (solo in listOf(false, true)) for (style in benchmarkStyles(args)) {
                    val sample = Sample(warmMs, sampleMs)
                    lateinit var view: ProbeView
                    lateinit var window: Window
                    scenario.onActivity { activity ->
                        window = activity.window
                        check(window.decorView.isHardwareAccelerated)
                        view = ProbeView(activity, style, solo, sample)
                        activity.setContentView(view)
                        window.addOnFrameMetricsAvailableListener(sample, handler)
                    }
                    try {
                        assertTrue("No window metrics for $style solo=$solo",
                            sample.done.await(warmMs + sampleMs + 10_000, TimeUnit.MILLISECONDS))
                    } finally {
                        instrumentation.runOnMainSync {
                            view.stop()
                            window.removeOnFrameMetricsAvailableListener(sample)
                        }
                    }
                    report(sample.csv(style, solo, view))
                }
            }
        } finally {
            thread.quitSafely()
            thread.join(5_000)
            check(!thread.isAlive)
        }
    }

    private fun report(line: String) {
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n$line\n") })
    }

    private class Sample(val warmMs: Long, val sampleMs: Long) : Window.OnFrameMetricsAvailableListener {
        val done = CountDownLatch(1)
        @Volatile var startNs = Long.MAX_VALUE
        var target = PerformanceMode.SMOOTH.fps
        val lengthNs = sampleMs * 1_000_000L
        private val total = ArrayList<Long>()
        private val gpu = ArrayList<Long>()
        private var lost = 0
        private var late = 0

        override fun onFrameMetricsAvailable(window: Window, metrics: FrameMetrics, dropped: Int) {
            if (done.count == 0L) return
            val vsync = metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
            if (vsync < startNs) return
            if (vsync - startNs >= lengthNs) {
                done.countDown()
                return
            }
            // The platform can skip delivering reports. Keep this separate from missed animation frames.
            lost += dropped
            val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if (duration <= 0 || metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return
            total.add(duration)
            val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else -1L
            if (duration > (deadline.takeIf { it > 0 } ?: 1_000_000_000L / target)) late++
            if (Build.VERSION.SDK_INT >= 31) {
                val elapsed = metrics.getMetric(FrameMetrics.GPU_DURATION)
                if (elapsed > 0) gpu.add(elapsed)
            }
        }

        fun csv(style: SpectrumStyle, solo: Boolean, view: ProbeView): String {
            check(total.isNotEmpty() && view.draws > 0) { "No sampled frames for $style solo=$solo" }
            total.sort()
            gpu.sort()
            fun percentile(values: List<Long>, p: Double) = values[ceil(values.size * p).toInt() - 1]
            fun decimal(value: Double) = String.format(Locale.ROOT, "%.5f", value)
            val expected = (target * sampleMs / 1_000.0).roundToInt().coerceAtLeast(1)
            val missed = (expected - view.draws).coerceAtLeast(0)
            return listOf("WINDOW", PerformanceMode.SMOOTH.detail, solo, style.name, view.width, view.height,
                target, warmMs, sampleMs, view.draws, decimal(view.draws * 1_000.0 / sampleMs),
                decimal(missed.toDouble() / expected), total.size, lost, percentile(total, .50),
                percentile(total, .95), decimal(late.toDouble() / total.size), gpu.size,
                if (gpu.isEmpty()) "NA" else percentile(gpu, .95)).joinToString(",")
        }
    }

    private class ProbeView(context: Context, style: SpectrumStyle, solo: Boolean, private val sample: Sample) :
        View(context), Choreographer.FrameCallback {
        private val clock = Choreographer.getInstance()
        private val gate = FrameGate()
        private val renderer = SpectrumRenderers.create(style, context)
        private val frame = SpectrumFrame().apply {
            detail = PerformanceMode.SMOOTH.detail
            palette = style.fixedPalette
            spectrumOnly = solo
            anchorVisible = !solo
            playing = true
            hasSignal = true
            density = resources.displayMetrics.density
            bands = FloatArray(48) { .52f + .32f * sin(it * .73f) }
            peaks = FloatArray(48) { bands[it] + .10f }
            displayBands = bands
            displayPeaks = peaks
            samples = FloatArray(2048) { .55f * sin(it * .11f) }
            sampleCount = samples.size
            bass = .65f
            level = .52f
            leftLevel = .58f
            rightLevel = .46f
            audioPulse = .37f
            beatEnv = .64f
        }
        private var originNs = 0L
        private var tickNs = 0L
        private var drawnNs = 0L
        var draws = 0

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            keepScreenOn = true
            val hz = display?.refreshRate?.takeIf { it >= 1f }?.roundToInt() ?: PerformanceMode.SMOOTH.fps
            sample.target = minOf(PerformanceMode.SMOOTH.fps, hz)
            clock.postFrameCallback(this)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            if (w <= 0 || h <= 0) return
            frame.width = w.toFloat()
            frame.height = h.toFloat()
            frame.bandCenters = FloatArray(48) { (it + .5f) * w / 48f }
            frame.lyricsBottom = h * .72f
            frame.anchorCenterY = h * .42f
            frame.anchorTop = h * .40f
            frame.anchorBottom = h * .44f
            renderer.onSizeChanged(frame)
        }

        override fun doFrame(now: Long) {
            if (gate.accept(now, sample.target)) {
                if (originNs == 0L) {
                    originNs = now
                    sample.startNs = now + sample.warmMs * 1_000_000L
                }
                frame.deltaSec = if (tickNs == 0L) 1f / sample.target else (now - tickNs) / 1_000_000_000f
                tickNs = now
                frame.animMs = (now - originNs) / 1_000_000L
                frame.timeMs = frame.animMs
                frame.pulseT = (frame.animMs % 3_000 / 900f).coerceAtMost(1f)
                frame.pulseEnv = 1f - frame.pulseT
                frame.waveX = width * (.05f + .90f * frame.pulseT)
                invalidate()
            }
            clock.postFrameCallback(this)
        }

        override fun onDraw(canvas: Canvas) {
            renderer.draw(canvas, frame)
            if (tickNs != drawnNs && tickNs >= sample.startNs && tickNs - sample.startNs < sample.lengthNs) {
                draws++
                drawnNs = tickNs
            }
        }

        fun stop() = clock.removeFrameCallback(this)

        override fun onDetachedFromWindow() {
            stop()
            super.onDetachedFromWindow()
        }
    }
}
