package com.mek.carmusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import androidx.media3.common.util.UnstableApi

/**
 * The fullscreen-lyrics backdrop host. It owns the analyzer, the display smoothing, the beat
 * envelope, the lyric anchor and the animation clock; a [SpectrumRenderer] draws the selected
 * style and the host adds shared readability scrims and the active-line spotlight.
 */
@UnstableApi
class LedStageView(
    context: Context,
    private val palette: LedPalette,
    private val scale: Float,
    val spectrumStyle: SpectrumStyle = SpectrumStyle.SPRING,
    private val spectrumOnly: Boolean = false,
) : View(context) {
    fun interface LyricAnchorSource {
        fun readAnchor(out: FloatArray): Boolean
    }

    var playing = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                pulseStrength = 0f
                pulseEndMs = 0L
            }
            updateAnimation()
            invalidate()
        }

    var active = true
        set(value) {
            if (field == value) return
            field = value
            updateAnimation()
            invalidate()
        }

    /** Fills [out] with the active lyric row's center/top/bottom in window coordinates. */
    var lyricAnchorSource: LyricAnchorSource? = null
    var onEnergy: ((Float, Float) -> Unit)? = null
    var onBands: ((FloatArray?) -> Unit)? = null
    var instrumentalBreak = false
        set(value) {
            if (field == value) return
            field = value
            frame.spectrumOnly = spectrumOnly || value
            invalidate()
        }

    val spectrumLevel: Float get() = frame.level
    val hasSignal: Boolean get() = frame.hasSignal

    internal var renderedFrames = 0L
        private set
    internal var analysisRequests = 0L
        private set

    private val barCount = 48
    private val samples = FloatArray(2048)
    private val motion = SpectrumMotion(barCount)
    private val bandCenters = FloatArray(barCount)
    private val anchorWindow = FloatArray(3)
    private val stageLocation = IntArray(2)
    private val renderer = SpectrumRenderers.create(spectrumStyle, context)
    private val frame = SpectrumFrame()

    private var ready = false
    private var running = false
    private var lastFrameNanos = 0L
    private val worker = SpectrumWorker(frame)
    private val analysisGate = FrameGate()
    private val ticker = VisualTicker(this, VisualKind.SPECTRUM, ::doFrame)
    private var dirty = false
    private var frameDeltaSec = .016f
    private var pulseAtMs = 0L
    private var pulseEndMs = 0L
    private var pulseStrength = 0f
    private var lastPulseMs = 0L
    private var animationNanos = 0L
    private var anchorVisible = false
    private var anchorCenterY = 0f
    private var anchorTop = 0f
    private var anchorBottom = 0f

    private var widthF = 0f
    private var heightF = 0f
    private var controlsTop = 0f

    private val topScrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val centerScrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // These scenes already attenuate highlights around the active lyric.
        if (spectrumStyle.edgeToEdge && spectrumStyle != SpectrumStyle.BLADE_FIELD) alpha = 148
    }
    private val bottomScrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spotlightDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spotlightAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        tag = "led_stage"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false
        isFocusable = false
        ready = true
        frame.spectrumOnly = spectrumOnly
        frame.palette = palette
        frame.bands = FloatArray(barCount)
        frame.displayBands = motion.bands
        frame.peaks = FloatArray(barCount)
        frame.displayPeaks = motion.peaks
        frame.bandCenters = bandCenters
        frame.samples = samples
        frame.sampleCount = 0
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        widthF = w.toFloat()
        heightF = h.toFloat()
        if (w <= 0 || h <= 0) return
        val step = w.toFloat() / barCount
        for (i in 0 until barCount) bandCenters[i] = (i + .5f) * step
        frame.width = widthF
        frame.height = heightF
        frame.scale = scale
        frame.density = resources.displayMetrics.density
        buildChromeShaders()
        renderer.onSizeChanged(frame)
    }

    fun setLyricsBottom(bottom: Int) {
        if (bottom <= 0 || frame.lyricsBottom == bottom.toFloat()) return
        frame.lyricsBottom = bottom.toFloat()
        if (heightF > 0f) buildChromeShaders()
        invalidate()
    }

    private fun buildChromeShaders() {
        controlsTop = (frame.lyricsBottom.takeIf { it > 0f } ?: heightF * .72f)
            .coerceIn(heightF * .46f, heightF * .90f)
        topScrimPaint.shader = LinearGradient(
            0f, 0f, 0f, heightF * .16f,
            intArrayOf(Color.argb(130, 0, 0, 0), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP,
        )
        centerScrimPaint.shader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(0xA0000000.toInt(), 0x92000000.toInt(), Color.TRANSPARENT),
            floatArrayOf(0f, .62f, 1f),
            Shader.TileMode.CLAMP,
        )
        bottomScrimPaint.shader = LinearGradient(
            0f, controlsTop - heightF * .07f, 0f, heightF,
            intArrayOf(Color.TRANSPARENT, 0xA6000000.toInt(), 0xD8000000.toInt()),
            floatArrayOf(0f, .23f, 1f),
            Shader.TileMode.CLAMP,
        )
        val canonicalBand = dp(210f)
        val shade = if (spectrumStyle.isSaberScene || spectrumStyle.isTreasuryScene) 148 else 90
        spotlightDarkPaint.shader = LinearGradient(
            0f, 0f, 0f, canonicalBand,
            intArrayOf(Color.TRANSPARENT, Color.argb(shade, 0, 0, 0), Color.TRANSPARENT),
            floatArrayOf(0f, .5f, 1f),
            Shader.TileMode.CLAMP,
        )
        spotlightAccentPaint.shader = RadialGradient(0f, 0f, 1f, palette.accent,
            withAlpha(palette.accent, 0), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        if (widthF <= 0f || heightF <= 0f) return
        val now = SystemClock.uptimeMillis()
        val pulseT = if (pulseStrength > 0f) ((now - pulseAtMs) / 900f).coerceIn(0f, 1f) else 1f
        val pulseEnv = if (pulseT < 1f) {
            val fade = 1f - pulseT
            fade * fade * pulseStrength
        } else {
            0f
        }
        frame.timeMs = now
        frame.detail = VisualClock.policy.detail
        frame.audioPulse = motion.audioPulse
        frame.beatEnv = motion.beat
        frame.pulseEnv = pulseEnv
        frame.pulseT = pulseT
        frame.waveX = widthF * (.05f + .90f * pulseT)
        frame.playing = playing
        frame.anchorVisible = anchorVisible
        frame.anchorCenterY = anchorCenterY
        frame.anchorTop = anchorTop
        frame.anchorBottom = anchorBottom
        frame.animMs = animationNanos / 1_000_000L
        frame.deltaSec = frameDeltaSec
        renderedFrames++

        renderer.draw(canvas, frame)
        drawChrome(canvas, frame)
    }

    private fun drawChrome(canvas: Canvas, frame: SpectrumFrame) {
        canvas.drawRect(0f, 0f, widthF, heightF * .16f, topScrimPaint)
        canvas.drawRect(0f, controlsTop - heightF * .07f, widthF, heightF, bottomScrimPaint)
        if (!frame.spectrumOnly) {
            canvas.save()
            canvas.translate(widthF * .5f, controlsTop * .59f)
            canvas.scale(widthF * .52f, controlsTop * .63f)
            canvas.drawCircle(0f, 0f, 1f, centerScrimPaint)
            canvas.restore()
            if (frame.anchorVisible) drawLyricSpotlight(canvas, frame)
        }
    }

    private fun drawLyricSpotlight(canvas: Canvas, frame: SpectrumFrame) {
        val pad = dp(18f)
        val top = (frame.anchorTop - pad).coerceIn(0f, heightF)
        val bottom = (frame.anchorBottom + pad).coerceIn(0f, heightF)
        val bandHeight = (bottom - top).coerceAtLeast(dp(90f))
        val canonical = dp(210f)
        canvas.save()
        canvas.translate(0f, frame.anchorCenterY - bandHeight * .5f)
        canvas.scale(1f, bandHeight / canonical)
        canvas.drawRect(0f, 0f, widthF, canonical, spotlightDarkPaint)
        // A pair of soft edge lights follows the current line without washing over the text.
        spotlightAccentPaint.alpha = (30f + 24f * frame.beatEnv + 64f * frame.pulseEnv).toInt()
        canvas.translate(0f, canonical * .5f)
        canvas.scale(widthF * .32f, canonical * .5f)
        canvas.drawCircle(0f, 0f, 1f, spotlightAccentPaint)
        canvas.drawCircle(1f / .32f, 0f, 1f, spotlightAccentPaint)
        canvas.restore()
    }

    private fun doFrame(frameTimeNanos: Long) {
        val frameMs = frameTimeNanos / 1_000_000L
        val delta = if (lastFrameNanos == 0L) 0L else
            (frameTimeNanos - lastFrameNanos).coerceIn(0L, 100_000_000L)
        lastFrameNanos = frameTimeNanos
        frameDeltaSec = delta / 1_000_000_000f

        val policy = VisualClock.policy
        val hadSignal = frame.hasSignal
        if (worker.consume()) {
            policy.signal(frameMs, frame.hasSignal, frame.level, worker.flux, worker.pulse)
            if (hadSignal && !frame.hasSignal) motion.reset()
            if (frame.hasSignal || hadSignal) onBands?.invoke(if (frame.hasSignal) frame.bands else null)
        }
        if (analysisGate.accept(frameTimeNanos, policy.analysisHz(frameMs, hasWindowFocus()))) {
            worker.request()
            analysisRequests++
        }
        if (frame.hasSignal) {
            motion.advance(frame.bands, frame.bass, worker.pulse, frameDeltaSec)
            if (frame.level > .0005f) animationNanos += delta
        }
        onEnergy?.invoke(frame.level, motion.audioPulse)

        // Continue sampling after a rest so the first returning note wakes the stage.
        val wasAnchored = anchorVisible
        val lastY = anchorCenterY
        refreshAnchor()
        if (dirty || (frame.hasSignal && frame.level > .0005f) || hadSignal != frame.hasSignal || pulseEndMs > 0L ||
            wasAnchored != anchorVisible || (anchorVisible && lastY != anchorCenterY)) {
            invalidate()
            dirty = false
            if (frameMs >= pulseEndMs) pulseEndMs = 0L
        }
    }

    internal fun refreshPerformance() {
        dirty = true
        if (!playing) invalidate()
    }

    private fun refreshAnchor() {
        val source = lyricAnchorSource
        if (source == null || !source.readAnchor(anchorWindow)) {
            anchorVisible = false
            return
        }
        getLocationInWindow(stageLocation)
        val stageTop = stageLocation[1].toFloat()
        anchorCenterY = anchorWindow[0] - stageTop
        anchorTop = anchorWindow[1] - stageTop
        anchorBottom = anchorWindow[2] - stageTop
        anchorVisible = anchorCenterY > -heightF * .1f && anchorCenterY < heightF * 1.1f
    }

    /** Start a lyric transition, independent of the audio analyzer. */
    fun pulse(strength: Float = 1f) {
        if (spectrumOnly || !playing) return
        val now = SystemClock.uptimeMillis()
        if (now - lastPulseMs < 140L) return
        lastPulseMs = now
        VisualClock.policy.transition(now)
        pulseAtMs = now
        pulseEndMs = now + 900L
        pulseStrength = strength.coerceIn(0f, 1f)
        dirty = true
    }

    private fun updateAnimation() {
        if (!ready) return
        val animate = active && playing && isAttachedToWindow && isShown && windowVisibility == VISIBLE
        if (animate == running) return
        running = animate
        if (animate) {
            lastFrameNanos = 0L
            analysisGate.reset()
            VisualClock.policy.resetSignal()
            worker.start()
            dirty = true
            ticker.start()
        } else stopAnimation()
    }

    private fun stopAnimation() {
        ticker.stop()
        worker.stop()
        motion.reset()
        onBands?.invoke(null)
        running = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimation()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnimation()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateAnimation()
    }

    private fun dp(value: Float): Float = value * scale * resources.displayMetrics.density
}
