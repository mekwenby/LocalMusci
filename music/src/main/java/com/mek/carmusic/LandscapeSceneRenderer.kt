package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.SparseArray
import kotlin.math.max
import kotlin.math.min

/** Place the city or lake horizon at the same height in lyric and spectrum-only layouts. */
internal abstract class LandscapeSceneRenderer(private val landscape: Bitmap?) : LyraClassicRenderer() {
    private val backdrop = Paint(Paint.FILTER_BITMAP_FLAG)
    private val crop = RectF()
    private val lights = SparseArray<Paint>()
    protected var u = 1f
        private set

    final override fun resize() {
        u = min(w / 900f, h / 1200f)
        if (landscape != null) {
            val scale = max(w / landscape.width, h / landscape.height)
            val left = (w - landscape.width * scale) * .5f
            val top = (h - landscape.height * scale) * .66f
            crop.set(left, top, left + landscape.width * scale, top + landscape.height * scale)
        } else {
            backdrop.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(0xFF020717.toInt(),
                0xFF101D41.toInt(), 0xFF965326.toInt(), 0xFF080D1C.toInt()),
                floatArrayOf(0f, .58f, .66f, .82f), Shader.TileMode.CLAMP)
        }
    }

    final override fun render(canvas: Canvas, frame: SpectrumFrame) {
        if (landscape == null) canvas.drawRect(0f, 0f, w, h, backdrop)
        else canvas.drawBitmap(landscape, null, crop, backdrop)
        drawScene(canvas, frame, if (compact) 0 else frame.detail.coerceIn(0, 2))
    }

    protected abstract fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int)

    // Each renderer has a fixed set of colours. Cache their gradients across frames and sizes.
    protected fun glow(canvas: Canvas, x: Float, y: Float, rx: Float, ry: Float, color: Int, alpha: Float) {
        if (alpha <= 0f || rx <= 0f || ry <= 0f) return
        val light = lights.get(color) ?: Paint().also {
            it.shader = RadialGradient(0f, 0f, 1f, color, withAlpha(color, 0), Shader.TileMode.CLAMP)
            lights.put(color, it)
        }
        light.alpha = (255 * alpha).toInt().coerceIn(0, 255)
        val save = canvas.save()
        canvas.translate(x, y)
        canvas.scale(rx, ry)
        canvas.drawRect(-1f, -1f, 1f, 1f, light)
        canvas.restoreToCount(save)
    }
}
