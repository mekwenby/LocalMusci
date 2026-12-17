package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

/** Common horizon, sparks and edge lighting for the four fullscreen sword scenes. */
internal abstract class BladeSceneRenderer(
    private val bitmap: Bitmap?,
    private val blue: Boolean = false,
) : LyraClassicRenderer() {
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    private val crop = RectF()
    private val sky = Paint()
    private val sparks = FloatArray(48 * 4)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    protected var u = 1f
        private set
    private val light = Paint().apply {
        shader = RadialGradient(0f, 0f, 1f,
            if (blue) intArrayOf(0xFFE5FFFF.toInt(), 0xBE37BFFF.toInt(), 0x00004AFF)
            else intArrayOf(0xFFFFF9C9.toInt(), 0xBFFF8D24.toInt(), 0x00FE2A0A),
            floatArrayOf(0f, .28f, 1f), Shader.TileMode.CLAMP)
    }

    init {
        if (blue) {
            // Tint the existing sky in the draw pass. Keep the cached bitmap shared with the warm scenes.
            val moonlight = ColorMatrixColorFilter(floatArrayOf(
                .11f, .47f, .14f, 0f, 0f,
                .32f, .57f, .14f, 0f, 1f,
                .64f, .55f, .16f, 0f, 9f,
                0f, 0f, 0f, 1f, 0f,
            ))
            image.colorFilter = moonlight
            sky.colorFilter = moonlight
        }
    }

    final override fun resize() {
        u = max(.6f, side * .0017f)
        bitmap?.let {
            val scale = max(w / it.width, h / it.height)
            val x = (w - it.width * scale) * .5f
            val y = (h - it.height * scale) * .58f
            crop.set(x, y, x + it.width * scale, y + it.height * scale)
        }
        sky.shader = LinearGradient(0f, 0f, 0f, h,
            intArrayOf(0xFF120D20.toInt(), 0xFF782232.toInt(), 0xFFD74B25.toInt(), 0xFFFFBC52.toInt(),
                0xFFB1351F.toInt(), 0xFF571423.toInt(), 0xFF0F0A17.toInt()),
            floatArrayOf(0f, .31f, .50f, .58f, .60f, .69f, 1f), Shader.TileMode.CLAMP)
        layoutScene()
    }

    protected open fun layoutScene() {}

    final override fun render(canvas: Canvas, frame: SpectrumFrame) {
        val detail = if (compact) 0 else frame.detail.coerceIn(0, 2)
        if (bitmap != null && !bitmap.isRecycled) canvas.drawBitmap(bitmap, null, crop, image)
        else canvas.drawRect(0f, 0f, w, h, sky)
        drawScene(canvas, frame, detail)
        drawSparks(canvas, frame, detail)
    }

    protected abstract fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int)

    private fun drawSparks(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        var n = 0
        for (i in 0 until spectrumCount(detail, 48, 28, 12)) {
            val seed = fraction(i * .41421f)
            val life = fraction(i * .75488f + t * (.075f + .095f * seed))
            val y = h * (.71f - life * (.25f + .37f * seed))
            val x = w * fraction(i * .61803f + life * .12f + .026f * sin(t * .81f + i))
            if (x > .22f * w && x < .78f * w && lyricOpacity(frame, y) < .6f) continue
            val streak = u * (1.3f + 3f * seed + 6f * hit) * (1f - life)
            sparks[n++] = x
            sparks[n++] = y
            sparks[n++] = x - streak * .54f
            sparks[n++] = y + streak
        }
        line.color = withAlpha(if (blue) 0xFF89EFFF.toInt() else 0xFFFFCA71.toInt(), (136f + 114f * high).toInt())
        line.strokeWidth = u * (1.15f + .86f * hit)
        canvas.drawLines(sparks, 0, n, line)
    }

    protected fun glow(canvas: Canvas, x: Float, y: Float, rx: Float, ry: Float, alpha: Float) {
        val saved = canvas.save()
        canvas.translate(x, y)
        canvas.scale(rx, ry)
        light.alpha = alpha.toInt().coerceIn(0, 255)
        canvas.drawRect(-1f, -1f, 1f, 1f, light)
        canvas.restoreToCount(saved)
    }

    protected fun fraction(v: Float) = v - floor(v)

    // Use local units, with the tip at the origin. The same shape works for the inverted central sword.
    private val metal = Path().apply {
        moveTo(0f, 0f)
        lineTo(-3f, -54f); lineTo(-5f, -61f); lineTo(-3.6f, -70f)
        lineTo(3.6f, -70f); lineTo(5f, -61f); lineTo(3f, -54f)
        close()
        addRect(-1.7f, -95f, 1.7f, -74f, Path.Direction.CW)
        moveTo(-16f, -67f)
        lineTo(-13f, -73f); lineTo(-5f, -75f); lineTo(0f, -79f)
        lineTo(5f, -75f); lineTo(13f, -73f); lineTo(16f, -67f)
        lineTo(10f, -70f); lineTo(4f, -70f); lineTo(0f, -64f)
        lineTo(-4f, -70f); lineTo(-10f, -70f)
        close()
    }
    private val facet = Path().apply {
        moveTo(0f, 0f); lineTo(0f, -65f); lineTo(3.6f, -70f)
        lineTo(5f, -61f); lineTo(3f, -54f); close()
    }
    private val trim = Path().apply {
        moveTo(-16f, -67f); lineTo(-13f, -73f); lineTo(-5f, -75f); lineTo(0f, -79f)
        lineTo(5f, -75f); lineTo(13f, -73f); lineTo(16f, -67f)
        lineTo(12f, -72f); lineTo(4f, -73f); lineTo(0f, -76f)
        lineTo(-4f, -73f); lineTo(-12f, -72f); close()
        moveTo(0f, -100f); lineTo(-3.4f, -95f); lineTo(0f, -91f); lineTo(3.4f, -95f); close()
        moveTo(0f, -76f); lineTo(-2.3f, -72f); lineTo(0f, -68f); lineTo(2.3f, -72f); close()
        for (i in 0..4) {
            val y = -91f + 3f * i
            moveTo(-1.6f, y); lineTo(1.6f, y + 2f); lineTo(1.6f, y + 2.7f); lineTo(-1.6f, y + .7f); close()
        }
    }
    private val enamel = Paint(Paint.ANTI_ALIAS_FLAG)

    protected fun sword(canvas: Canvas, x: Float, y: Float, height: Float, angle: Float,
                        energy: Float, opacity: Float = 1f) {
        val saved = canvas.save()
        canvas.translate(x, y)
        canvas.rotate(angle)
        canvas.scale(height * .01f, height * .01f)
        val alpha = (255f * opacity).toInt()
        val edge = if (blue) 0xFF4CEFFF.toInt() else 0xFFFFA04C.toInt()
        enamel.color = withAlpha(if (blue) 0xFF092C50.toInt() else 0xFF170D16.toInt(), alpha)
        canvas.drawPath(metal, enamel)
        enamel.color = withAlpha(if (blue) 0xFF228DD0.toInt() else 0xFF854535.toInt(), alpha)
        canvas.drawPath(facet, enamel)
        enamel.color = withAlpha(edge, alpha)
        canvas.drawPath(trim, enamel)
        line.color = enamel.color
        line.strokeWidth = .65f
        canvas.drawLine(0f, 0f, -3f, -54f, line)
        val top = -4f - 62f * energy.coerceIn(0f, 1f)
        line.strokeWidth = 2f
        canvas.drawLine(0f, 0f, 0f, top, line)
        glow(canvas, 0f, top, 9f, 13f, (75f + energy * 130f) * opacity)
        line.color = withAlpha(if (blue) 0xFFE0FFFF.toInt() else 0xFFFFF1C3.toInt(), alpha)
        line.strokeWidth = .72f
        canvas.drawLine(0f, 0f, 0f, top, line)
        canvas.drawLine(-3f, top, 3f, top, line)
        canvas.restoreToCount(saved)
    }
}
