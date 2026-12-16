package com.mek.carmusic

import android.content.Context
import android.graphics.Canvas
import android.view.View
import kotlin.math.exp
import kotlin.math.sin

/** A static miniature of one spectrum style, drawn by the same renderer as the live stage. */
class SpectrumPreviewView(
    context: Context,
    style: SpectrumStyle,
    palette: LedPalette,
    scale: Float,
) : View(context) {
    private val bandCount = 48
    private val frame = SpectrumFrame()
    private val renderer = SpectrumRenderers.create(style, context, preview = true)
    private val density = resources.displayMetrics.density

    init {
        frame.palette = palette
        frame.bands = FloatArray(bandCount)
        frame.displayBands = FloatArray(bandCount)
        frame.peaks = FloatArray(bandCount)
        frame.displayPeaks = FloatArray(bandCount)
        frame.bandCenters = FloatArray(bandCount)
        frame.samples = FloatArray(2048)
        frame.sampleCount = frame.samples.size
        frame.scale = scale
        frame.density = density
        frame.level = .55f
        frame.bass = .65f
        frame.beatEnv = .45f
        frame.audioPulse = .42f
        frame.playing = true
        frame.hasSignal = true
        frame.timeMs = 1_200L
        frame.animMs = 1_200L
        for (i in 0 until bandCount) {
            val value = (.15f + .78f * exp(-i / 14f) *
                (.55f + .45f * sin(i * .55f + 1.1f))).coerceIn(.05f, .95f)
            frame.bands[i] = value
            frame.displayBands[i] = value
            frame.peaks[i] = (value + .12f).coerceAtMost(1f)
            frame.displayPeaks[i] = frame.peaks[i]
        }
        for (i in 0 until frame.samples.size) {
            val phase = i.toFloat()
            frame.samples[i] = ((sin(phase * .031f) * .6f +
                sin(phase * .113f) * .3f +
                sin(phase * .271f) * .1f) * .55f).coerceIn(-1f, 1f)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        frame.width = w.toFloat()
        frame.height = h.toFloat()
        val step = w.toFloat() / bandCount
        for (i in 0 until bandCount) frame.bandCenters[i] = (i + .5f) * step
        renderer.onSizeChanged(frame)
        renderer.warmUp(frame)
    }

    override fun onDraw(canvas: Canvas) {
        if (frame.width <= 0f || frame.height <= 0f) return
        renderer.draw(canvas, frame)
    }
}
