package com.mek.carmusic

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.audio.ToFloatPcmAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * A passive PCM tap for the concert-lyrics spectrum. It never changes the audio payload,
 * never touches storage or the network, and swallows every failure so playback is unaffected.
 *
 * The audio thread is the only writer; the analysis worker reads a snapshot. The ring is published
 * through an atomic index, so the audio thread never waits for a lock.
 */
@UnstableApi
object SpectrumAudioTap : TeeAudioProcessor.AudioBufferSink {
    private const val CAPACITY = 16_384
    private const val MASK = CAPACITY - 1

    private val ring = FloatArray(CAPACITY)
    private val writeIndex = AtomicInteger(0)
    private val written = AtomicLong(0)

    @Volatile var sampleRate: Int = 0
        private set
    @Volatile var channelCount: Int = 0
        private set
    @Volatile var lastWriteMs: Long = 0L
        private set
    @Volatile private var encoding: Int = 0

    val sampleCount: Long get() = written.get()
    @Volatile var leftLevel = 0f
        private set
    @Volatile var rightLevel = 0f
        private set

    override fun flush(sampleRate: Int, channelCount: Int, encoding: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        this.encoding = encoding
        leftLevel = 0f
        rightLevel = 0f
        writeIndex.set(0)
        written.set(0)
        lastWriteMs = 0L
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        try {
            val channels = channelCount
            if (channels <= 0 || !buffer.hasRemaining()) return
            val copy = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            var appended = 0
            var leftPower = 0f
            var rightPower = 0f
            when (encoding) {
                C.ENCODING_PCM_16BIT -> {
                    val samples = copy.asShortBuffer()
                    val frames = samples.remaining() / channels
                    for (frame in 0 until frames) {
                        var sum = 0f
                        repeat(channels) { channel ->
                            val v = samples.get() / 32_768f
                            if (channel == 0) leftPower += v * v
                            if (channel == 1) rightPower += v * v
                            sum += v
                        }
                        append(sum / channels)
                        appended++
                    }
                }
                C.ENCODING_PCM_FLOAT -> {
                    val samples = copy.asFloatBuffer()
                    val frames = samples.remaining() / channels
                    for (frame in 0 until frames) {
                        var sum = 0f
                        repeat(channels) { channel ->
                            val sample = samples.get()
                            val v = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
                            if (channel == 0) leftPower += v * v
                            if (channel == 1) rightPower += v * v
                            sum += v
                        }
                        append(sum / channels)
                        appended++
                    }
                }
            }
            if (appended > 0) {
                leftLevel = kotlin.math.sqrt(leftPower / appended)
                rightLevel = if (channels == 1) leftLevel else kotlin.math.sqrt(rightPower / appended)
                lastWriteMs = SystemClock.elapsedRealtime()
            }
        } catch (_: Throwable) {
            // A visualization must never be allowed to disturb the audio path.
        }
    }

    /**
     * Copies up to [count] of the newest samples to the start of [destination], zero-padding the
     * tail. Returns true when at least one sample is available.
     */
    fun copyLatest(destination: FloatArray, count: Int): Boolean {
        val wanted = count.coerceAtMost(destination.size)
        if (wanted <= 0) return false
        val total = written.get()
        if (total <= 0L) {
            destination.fill(0f, 0, wanted)
            return false
        }
        val end = writeIndex.get()
        val available = minOf(wanted.toLong(), total).toInt()
        for (i in 0 until available) {
            destination[i] = ring[(end - available + i) and MASK]
        }
        if (available < wanted) destination.fill(0f, available, wanted)
        return true
    }

    fun reset() {
        leftLevel = 0f
        rightLevel = 0f
        writeIndex.set(0)
        written.set(0)
        sampleRate = 0
        channelCount = 0
        encoding = 0
        lastWriteMs = 0L
    }

    private fun append(value: Float) {
        val index = writeIndex.getAndIncrement()
        ring[index and MASK] = value
        written.incrementAndGet()
    }
}

/** Builds the normal Media3 audio sink, with the read-only spectrum tee inserted. */
@UnstableApi
class SpectrumRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val processors = if (enableFloatOutput) {
            arrayOf<AudioProcessor>(ToFloatPcmAudioProcessor(), TeeAudioProcessor(SpectrumAudioTap))
        } else {
            arrayOf<AudioProcessor>(TeeAudioProcessor(SpectrumAudioTap))
        }
        return DefaultAudioSink.Builder(context)
            .setAudioCapabilities(AudioCapabilities.getCapabilities(context))
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessorChain(
                DefaultAudioSink.DefaultAudioProcessorChain(
                    processors,
                    SilenceSkippingAudioProcessor(),
                    SonicAudioProcessor(),
                )
            )
            .build()
    }
}
