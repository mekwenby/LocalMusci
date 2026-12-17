package com.mek.carmusic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import androidx.media3.common.util.UnstableApi
import kotlin.math.exp
import kotlin.math.sqrt

internal enum class OrbitalMode(val label: String) {
    COVER("专辑"), MOON("月球"), PLANET("星球"), RADAR("雷达"), CLOCK("时钟"), SPECTRUM("频谱")
}

internal enum class TrailColor(val label: String, val accent: Int) {
    GREEN("极光绿", 0xffadff68.toInt()), BLUE("冰川蓝", 0xff63dcff.toInt()),
    PURPLE("电光紫", 0xffce95ff.toInt()), RED("霓虹红", 0xffff7086.toInt()),
    ORANGE("熔岩橙", 0xffffa443.toInt()), RAINBOW("彩虹", 0xff85f4e5.toInt())
}

internal interface FutureArtwork {
    fun resize(w: Int, h: Int)
    fun draw(canvas: Canvas, frame: SpectrumFrame, cover: Bitmap?, progress: Float)
    fun changeTrack() {}
}

/** The album page and the fullscreen spectrum never share a running worker or animation loop. */
@UnstableApi
internal class FutureArtworkView(
    context: Context, private val theme: MusicTheme, mode: OrbitalMode, color: TrailColor,
    private val preview: Boolean = false,
) : View(context) {
    private val renderer: FutureArtwork = when (theme) {
        MusicTheme.CITY -> CyberCityArtwork(context)
        MusicTheme.ORBITAL -> OrbitalArtwork(context, mode)
        MusicTheme.TRAILS -> NeonTrailsArtwork(color)
        MusicTheme.BLADE_WORLD -> BladePulseArtwork()
        MusicTheme.TREASURY -> TreasuryPulseArtwork()
        MusicTheme.SABER -> SaberPulseArtwork()
        else -> error("Unsupported artwork")
    }
    private val clockFace = theme == MusicTheme.ORBITAL && mode == OrbitalMode.CLOCK
    private val usesCover = theme == MusicTheme.ORBITAL && mode == OrbitalMode.COVER
    private val motion = SpectrumMotion(48)
    private val frame = SpectrumFrame().apply {
        palette = theme.ledPalette()
        density = resources.displayMetrics.density
        bands = FloatArray(48)
        peaks = FloatArray(48)
        displayBands = motion.bands
        displayPeaks = motion.peaks
        samples = FloatArray(if (preview) 0 else 2048)
        if (preview) {
            animMs = 1650
            level = .4f
            bass = .42f
            leftLevel = .64f
            rightLevel = .49f
            hasSignal = true
            for (i in bands.indices) displayBands[i] = .42f + .29f * kotlin.math.sin(i * .62f)
        }
    }
    private val worker = SpectrumWorker(frame)
    private val analysis = FrameGate()
    private val ticker = VisualTicker(this, VisualKind.SPECTRUM, ::step)
    private val tickSecond = object : Runnable {
        override fun run() {
            if (!clockFace || preview || !exposed || playing || !isShown) return
            invalidate()
            postDelayed(this, 1000L - System.currentTimeMillis() % 1000L)
        }
    }
    private var lastNanos = 0L
    private var elapsedNanos = 0L
    private var runUntil = 0L
    private var exposed = false
    private var loadedId: Long? = null
    private var path: String? = null
    private var cover: Bitmap? = null
    private var progress = if (preview) .37f else 0f
    private var playing = false
    var onFrame: ((SpectrumFrame) -> Unit)? = null

    fun bind(state: PlaybackState) {
        val track = state.track
        val value = if (state.durationMs <= 0L) 0f else (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
        if (progress != value) {
            progress = value
            if (!playing) invalidate()
        }
        if (loadedId != track?.id || path != track?.coverPath) {
            if (loadedId != null && loadedId != track?.id) renderer.changeTrack()
            loadedId = track?.id
            path = track?.coverPath
            if (usesCover) {
                val expected = path
                cover = null
                CoverLoader.load(expected) { if (expected == path) { cover = it; invalidate() } }
            }
        }
        if (playing != state.isPlaying) {
            playing = state.isPlaying
            frame.playing = playing
            runUntil = if (!playing) SystemClock.uptimeMillis() + 500L else 0L
            sync()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        exposed = isVisible
        sync()
    }

    override fun onDetachedFromWindow() {
        exposed = false
        sync()
        super.onDetachedFromWindow()
    }

    private fun sync() {
        if (preview) return
        removeCallbacks(tickSecond)
        if (exposed && playing) {
            analysis.reset()
            worker.start()
            VisualClock.policy.resetSignal()
            lastNanos = 0L
            ticker.start()
        } else {
            worker.stop()
            if (exposed && SystemClock.uptimeMillis() < runUntil) {
                ticker.start()
            } else {
                ticker.stop()
                motion.reset()
                frame.leftLevel = 0f
                frame.rightLevel = 0f
                frame.audioPulse = 0f
                frame.beatEnv = 0f
                lastNanos = 0L
                if (exposed && clockFace) tickSecond.run()
            }
        }
        invalidate()
    }

    private fun step(now: Long) {
        val ms = now / 1_000_000L
        val delta = if (lastNanos == 0L) 0L else (now - lastNanos).coerceIn(0L, 100_000_000L)
        lastNanos = now
        frame.deltaSec = delta / 1e9f
        val policy = VisualClock.policy
        val hadSignal = frame.hasSignal
        if (playing) {
            if (worker.consume()) policy.signal(ms, frame.hasSignal, frame.level, worker.flux, worker.pulse)
            if (analysis.accept(now, policy.analysisHz(ms, hasWindowFocus()))) worker.request()
        } else if (ms >= runUntil) {
            sync()
            onFrame?.invoke(frame)
            return
        }
        if (theme == MusicTheme.ORBITAL) {
            val stereo = playing && SystemClock.elapsedRealtime() - SpectrumAudioTap.lastWriteMs < 300L
            fun meter(old: Float, rms: Float): Float {
                val next = if (stereo) sqrt(rms * 2.9f).coerceIn(0f, 1f) else 0f
                return old + (next - old) * (1f - exp(-frame.deltaSec / if (old < next) .037f else .13f))
            }
            frame.leftLevel = meter(frame.leftLevel, SpectrumAudioTap.leftLevel)
            frame.rightLevel = meter(frame.rightLevel, SpectrumAudioTap.rightLevel)
        }
        if (frame.hasSignal || !playing) motion.advance(frame.bands, frame.bass, worker.pulse, frame.deltaSec)
        else motion.reset()
        frame.audioPulse = motion.audioPulse
        frame.beatEnv = motion.beat
        elapsedNanos += delta
        frame.animMs = elapsedNanos / 1_000_000L
        if (!playing || frame.hasSignal || hadSignal || clockFace || frame.leftLevel + frame.rightLevel > .003f) {
            onFrame?.invoke(frame)
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        frame.width = w.toFloat()
        frame.height = h.toFloat()
        frame.scale = w / (600f * frame.density)
        renderer.resize(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        if (width < 1 || height < 1) return
        frame.detail = if (preview) 0 else VisualClock.policy.detail
        frame.timeMs = SystemClock.uptimeMillis()
        renderer.draw(canvas, frame, cover, progress)
    }
}
