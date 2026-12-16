package com.mek.carmusic

import android.content.Context
import android.graphics.RenderNode
import android.os.Bundle
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil

/** Restrict both device probes to a candidate and its baseline with -e spectrumStyle BLADE_FIELD. */
internal fun benchmarkStyles(args: Bundle): List<SpectrumStyle> {
    val candidate = args.getString("spectrumStyle") ?: return SpectrumStyle.entries
    return listOf(SpectrumStyle.valueOf(candidate), SpectrumStyle.LYRA_ROCK).distinct()
}

/**
 * Opt in with -e spectrumBenchmark true. Replay the same 35 s of the WAV fixture at
 * each detail level. This measures hardware display-list recording, not GPU execution.
 * Rotate the order every frame to distribute warm-up, GC and scheduler noise.
 */
@RunWith(AndroidJUnit4::class)
class SpectrumBenchmarkDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()

    private fun wav(): ShortArray {
        val data = ByteBuffer.wrap(instrumentation.context.assets.open("music-fixtures/慢慢.wav")
            .use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
        data.position(12)
        while (data.remaining() >= 8) {
            val type = data.int
            val size = data.int
            if (type == 0x61746164) return ShortArray(size / 2).also { data.asShortBuffer().get(it) }
            data.position(data.position() + size + size % 2)
        }
        error("Missing WAV samples")
    }

    private class Probe(context: Context, val style: SpectrumStyle, frame: SpectrumFrame, frames: Int) {
        private val node = RenderNode(style.name).apply { setPosition(0, 0, 1440, 1920) }
        private val renderer = SpectrumRenderers.create(style, context)
        private val timings = LongArray(frames)
        init {
            frame.palette = checkNotNull(style.fixedPalette)
            renderer.onSizeChanged(frame)
        }

        fun record(frame: SpectrumFrame, sample: Int) {
            frame.palette = checkNotNull(style.fixedPalette)
            val start = System.nanoTime()
            val canvas = node.beginRecording()
            renderer.draw(canvas, frame)
            node.endRecording()
            if (sample >= 0) timings[sample] = System.nanoTime() - start
        }

        fun p95(): Long {
            node.discardDisplayList()
            timings.sort()
            return timings[ceil(timings.size * .95).toInt() - 1]
        }
    }

    @Test fun compareToRock() {
        assumeTrue(args.getString("spectrumBenchmark") == "true")
        val pcm = wav()
        val styles = benchmarkStyles(args)
        val failures = mutableListOf<String>()
        for (detail in 2 downTo 0) for (solo in listOf(false, true)) {
            val fps = intArrayOf(20, 30, 60)[detail]
            val warmup = fps * 5
            val frames = fps * 30
            val results = Array(styles.size) { LongArray(3) }
            repeat(3) { round ->
                val analyzer = SpectrumAnalyzer()
                val motion = SpectrumMotion(48)
                val frame = SpectrumFrame().apply {
                    width = 1440f
                    height = 1920f
                    density = 1.5f
                    this.detail = detail
                    spectrumOnly = solo
                    lyricsBottom = height * .72f
                    anchorVisible = !solo
                    anchorCenterY = 800f
                    anchorTop = 760f
                    anchorBottom = 840f
                    bandCenters = FloatArray(48) { (it + .5f) * width / 48 }
                    hasSignal = true
                    playing = true
                    samples = FloatArray(2048)
                    sampleCount = samples.size
                    bands = analyzer.bands
                    peaks = analyzer.peaks
                    displayBands = motion.bands
                    displayPeaks = motion.peaks
                    deltaSec = 1f / fps
                }
                val probes = styles.map { Probe(instrumentation.targetContext, it, frame, frames) }
                var allocated = 0L
                for (index in 0 until warmup + frames) {
                    if (index == warmup) allocated = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
                    frame.animMs = index * 1000L / fps
                    frame.timeMs = frame.animMs
                    val offset = index * 44100 / fps
                    for (i in frame.samples.indices) frame.samples[i] = pcm[offset + i] / 32768f
                    analyzer.update(frame.samples, frame.sampleCount, 44100, true, frame.animMs)
                    motion.advance(analyzer, frame.deltaSec)
                    frame.level = analyzer.level
                    frame.bass = analyzer.bass
                    frame.audioPulse = motion.audioPulse
                    frame.beatEnv = motion.beat
                    frame.pulseT = (frame.animMs % 3000 / 900f).coerceAtMost(1f)
                    frame.pulseEnv = 1f - frame.pulseT
                    for (i in probes.indices) {
                        probes[(i + index + round) % probes.size].record(frame, index - warmup)
                    }
                }
                val bytes = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong() - allocated
                probes.forEachIndexed { i, probe -> results[i][round] = probe.p95() }
                report("ALLOC,$detail,$solo,$round,$bytes")
            }
            val median = results.map { it.sorted()[1] }
            val rock = median[styles.indexOf(SpectrumStyle.LYRA_ROCK)]
            styles.forEachIndexed { i, style ->
                report("BENCH,$detail,$solo,${style.name},${results[i].joinToString(",")},${median[i]},$rock")
                if (median[i] > rock * 1.30) failures.add("${style.name} detail=$detail solo=$solo")
            }
        }
        assertTrue("Above 130% of rock: $failures", failures.isEmpty())
    }

    private fun report(line: String) {
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n$line\n") })
    }
}
