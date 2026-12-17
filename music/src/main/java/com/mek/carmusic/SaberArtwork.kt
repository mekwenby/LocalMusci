package com.mek.carmusic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.widget.ImageView

internal object SaberArt {
    fun lake(context: Context, preview: Boolean) =
        PosterBitmaps.load(context, if (preview) R.drawable.saber_lake_thumb else R.drawable.saber_lake)
    fun avalon(context: Context, preview: Boolean) =
        PosterBitmaps.load(context, if (preview) R.drawable.saber_avalon_thumb else R.drawable.saber_avalon)
}

/** Static lake portrait. The sword below has its own small drawing surface. */
internal class SaberPoster @JvmOverloads constructor(context: Context, private val preview: Boolean = false) : ImageView(context) {
    private val veil = Paint()

    init {
        scaleType = ScaleType.CENTER_CROP
        setBackgroundColor(0xFF061326.toInt())
        setImageBitmap(PosterBitmaps.load(context, if (preview) R.drawable.saber_oath_thumb else R.drawable.saber_oath))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!preview && h > 0) veil.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xC4061326.toInt(), 0x00061326, 0x00061326, 0xFF061326.toInt()),
            floatArrayOf(0f, .27f, .67f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!preview) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), veil)
    }
}

private fun verticalMetal(radius: Float, vararg colors: Int) =
    LinearGradient(0f, -radius, 0f, radius, colors, null, Shader.TileMode.CLAMP)

private fun Float.strength() = if (isFinite()) coerceIn(0f, 1f) else 0f

/** A silver blade with a blue fuller. Frequency increases from the guard to the point. */
internal class SaberPulseArtwork : FutureArtwork {
    private val silver = verticalMetal(10f, 0xFFFFFFFF.toInt(), 0xFFA9CFEA.toInt(),
        0xFFE9FCFF.toInt(), 0xFF476CA7.toInt(), 0xFFC4EFFF.toInt())
    private val gilding = verticalMetal(26f, 0xFFFFFCCC.toInt(), 0xFFC18330.toInt(),
        0xFFFFE9A1.toInt(), 0xFFB06A28.toInt(), 0xFFFFF3AD.toInt())
    private val enamel = verticalMetal(7f, 0xFF4674CB.toInt(), 0xFF173C87.toInt(), 0xFF071C48.toInt())
    private val blade = Path().apply {
        moveTo(152f, -11f)
        lineTo(201f, -11f)
        lineTo(214f, -9f)
        lineTo(829f, -8f)
        lineTo(896f, 0f)
        lineTo(829f, 8f)
        lineTo(214f, 9f)
        lineTo(201f, 11f)
        lineTo(152f, 11f)
        close()
    }
    private val guard = Path().apply {
        moveTo(138f, 0f)
        lineTo(148f, -11f)
        quadTo(158f, -27f, 188f, -30f)
        lineTo(178f, -21f)
        lineTo(185f, -21f)
        quadTo(163f, -14f, 166f, -7f)
        lineTo(191f, -6f)
        lineTo(213f, 0f)
        lineTo(191f, 6f)
        lineTo(166f, 7f)
        quadTo(163f, 14f, 185f, 21f)
        lineTo(178f, 21f)
        lineTo(188f, 30f)
        quadTo(158f, 27f, 148f, 11f)
        close()
    }
    private val glint = Path().apply {
        moveTo(0f, -1f)
        quadTo(.08f, -.08f, 1f, 0f)
        quadTo(.08f, .08f, 0f, 1f)
        quadTo(-.08f, .08f, -1f, 0f)
        quadTo(-.08f, -.08f, 0f, -1f)
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 1f, 0xC88FFFF0.toInt(), 0x0043D7FF, Shader.TileMode.CLAMP)
    }
    private val marks = FloatArray(48 * 4)
    private var sx = 1f
    private var sy = 1f

    override fun resize(w: Int, h: Int) {
        sx = w / 900f
        sy = h / 64f
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame, cover: Bitmap?, progress: Float) {
        val saved = canvas.save()
        canvas.scale(sx, sy)
        canvas.translate(0f, 32f)
        paint.color = 0xFFFFFFFF.toInt()
        paint.shader = silver
        canvas.drawPath(blade, paint)
        paint.shader = enamel
        canvas.drawRoundRect(24f, -7f, 152f, 7f, 5f, 5f, paint)
        canvas.drawRect(181f, -4f, 829f, 4f, paint)
        paint.shader = gilding
        paint.strokeWidth = 2.5f
        for (i in 0..6) {
            val x = 40f + 13f * i
            canvas.drawLine(x, 6.5f, x + 8f, -6.5f, paint)
        }
        canvas.drawRect(30f, -8f, 37f, 8f, paint)
        canvas.drawRect(134f, -8f, 140f, 8f, paint)
        canvas.drawOval(5f, -10f, 32f, 10f, paint)
        canvas.drawPath(guard, paint)
        paint.shader = null
        paint.color = 0xFF174499.toInt()
        canvas.drawOval(11f, -6f, 27f, 6f, paint)
        canvas.drawCircle(156f, 0f, 9f, paint)
        val live = frame.playing && frame.hasSignal
        val pulse = if (live) frame.audioPulse.strength() else 0f
        paint.color = 0xFF8FF4DF.toInt()
        canvas.drawCircle(156f, 0f, 4f + 3f * pulse, paint)
        val values = frame.displayBands
        val count = spectrumCount(frame.detail, 48, 24, 12)
        val step = 612f / count
        var brightest = 0f
        var peakX = 0f
        for (i in 0 until count) {
            var energy = 0f
            if (live) {
                for (j in i * values.size / count until (i + 1) * values.size / count)
                    energy = maxOf(energy, values[j].strength())
            }
            val x = 214f + (i + .5f) * step
            val lift = 1f + 4f * energy + 12f * energy * energy
            if (energy > brightest) {
                brightest = energy
                peakX = x
            }
            marks[i * 4] = x - lift * .18f
            marks[i * 4 + 1] = lift
            marks[i * 4 + 2] = x + lift * .18f
            marks[i * 4 + 3] = -lift
        }
        paint.strokeWidth = step * .69f
        paint.alpha = if (live) 224 else 139
        canvas.drawLines(marks, 0, count * 4, paint)
        paint.color = 0xFFE8FEFF.toInt()
        paint.strokeWidth = 1.4f
        canvas.drawLine(205f, 0f, 884f, 0f, paint)
        sparkle(canvas, 156f, 0f, 8f + 7f * pulse)
        if (brightest > .12f) {
            sparkle(canvas, peakX, -8f, 6f + 12f * brightest)
            if (frame.detail > 0) {
                val sweep = (frame.animMs % 3300L) / 3300f
                sparkle(canvas, 213f + 621f * sweep, 8f, 11f * brightest)
            }
        }
        canvas.restoreToCount(saved)
    }

    private fun sparkle(canvas: Canvas, x: Float, y: Float, size: Float) {
        val saved = canvas.save()
        canvas.translate(x, y)
        canvas.scale(size, size)
        canvas.drawCircle(0f, 0f, 1f, shine)
        canvas.drawPath(glint, paint)
        canvas.restoreToCount(saved)
    }
}

/** Silver and enamel shield with a light field reserved for the transport glyph. */
internal class SaberPlayFace : Drawable() {
    private val shield = Path().apply {
        moveTo(0f, -46f)
        quadTo(24f, -36f, 43f, -36f)
        cubicTo(44f, 11f, 37f, 29f, 0f, 47f)
        cubicTo(-37f, 29f, -44f, 11f, -43f, -36f)
        quadTo(-24f, -36f, 0f, -46f)
        close()
    }
    private val rim = verticalMetal(46f, 0xFFFFF7D7.toInt(), 0xFFE2B04C.toInt(),
        0xFFFFFFFF.toInt(), 0xFF9ECADA.toInt(), 0xFFFFDA83.toInt())
    private val blue = verticalMetal(38f, 0xFF3768B7.toInt(), 0xFF092147.toInt(), 0xFF16628D.toInt())
    private val pearl = verticalMetal(34f, 0xFFFFFFFF.toInt(), 0xFFDBFCF8.toInt(), 0xFF8FF4DF.toInt(), 0xFF55AFD5.toInt())
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private var energy = 0
    private var faceAlpha = 255

    fun pulse(value: Float) {
        val level = (value.strength() * 24f).toInt()
        if (energy == level) return
        energy = level
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
        val unit = minOf(bounds.width(), bounds.height()) / 100f
        canvas.scale(unit, unit)
        val pressed = state.contains(android.R.attr.state_pressed)
        ink.color = 0xFF8FF4DF.toInt()
        ink.alpha = (38 + 8 * energy) * faceAlpha / 255
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 1.5f + .14f * energy
        canvas.drawPath(shield, ink)
        ink.style = Paint.Style.FILL
        ink.alpha = if (pressed) 3 * faceAlpha / 4 else faceAlpha
        ink.shader = rim
        canvas.drawPath(shield, ink)
        canvas.scale(.91f, .91f)
        ink.shader = blue
        canvas.drawPath(shield, ink)
        canvas.scale(.87f, .87f)
        ink.shader = pearl
        canvas.drawPath(shield, ink)
        ink.shader = null
        ink.color = withAlpha(0xFFFFDA83.toInt(), faceAlpha)
        canvas.drawCircle(0f, -49.5f, 2.6f, ink)
        canvas.drawCircle(0f, 49.5f, 2.6f, ink)
        canvas.restoreToCount(saved)
    }

    override fun isStateful() = true
    override fun onStateChange(state: IntArray) = true
    override fun getAlpha() = faceAlpha
    override fun setAlpha(alpha: Int) {
        faceAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }
    override fun setColorFilter(colorFilter: ColorFilter?) {
        ink.colorFilter = colorFilter
        invalidateSelf()
    }
    @Deprecated("Android drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
