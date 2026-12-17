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

internal object TreasuryArt {
    fun poster(context: Context, preview: Boolean) =
        PosterBitmaps.load(context, if (preview) R.drawable.treasury_throne_thumb else R.drawable.treasury_throne)
    fun city(context: Context, preview: Boolean) =
        PosterBitmaps.load(context, if (preview) R.drawable.treasury_uruk_thumb else R.drawable.treasury_uruk)
}

/** Keep the illustration static. Only the narrow strip below it repaints on audio frames. */
internal class TreasuryPoster @JvmOverloads constructor(context: Context, private val preview: Boolean = false) : ImageView(context) {
    private val fade = Paint()

    init {
        scaleType = ScaleType.CENTER_CROP
        setBackgroundColor(0xFF060810.toInt())
        setImageBitmap(TreasuryArt.poster(context, preview))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!preview && h > 0) fade.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xC5060810.toInt(), 0x00060810, 0x00060810, 0xFF060810.toInt()),
            floatArrayOf(0f, .29f, .66f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!preview) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fade)
    }
}

private fun polishedGold(radius: Float) = LinearGradient(-radius, -radius, radius, radius,
    intArrayOf(0xFFFFEDB0.toInt(), 0xFFC9933F.toInt(), 0xFFFFE6A0.toInt(), 0xFFB47827.toInt()),
    floatArrayOf(0f, .36f, .58f, 1f), Shader.TileMode.CLAMP)

private fun Path.polygon(vararg xy: Int) {
    moveTo(xy[0].toFloat(), xy[1].toFloat())
    for (i in 2 until xy.size step 2) lineTo(xy[i].toFloat(), xy[i + 1].toFloat())
    close()
}

private fun Float.unit() = if (isFinite()) coerceIn(0f, 1f) else 0f

/** The outer feathers read the treble, with low notes closest to the central jewel. */
internal class TreasuryPulseArtwork : FutureArtwork {
    private val wing = Path().apply {
        polygon(12,31, 270,29, 339,29, 362,38, 405,38, 418,33, 358,33, 335,26, 225,26)
        polygon(263,18, 408,18, 431,28, 348,28, 334,23, 287,23)
        polygon(336,42, 400,42, 385,46, 349,46)
        polygon(207,26, 212,31, 207,36, 202,31)
        polygon(248,26, 253,31, 248,36, 243,31)
    }
    private val star = Path().apply {
        polygon(0,-20, 3,-6, 14,-14, 6,-3, 20,0, 6,3, 14,14, 3,6,
            0,20, -3,6, -14,14, -6,3, -20,0, -6,-3, -14,-14, -3,-6)
    }
    private val facets = Path().apply {
        polygon(0,-20, 0,0, -3,-6)
        polygon(20,0, 0,0, 6,-3)
        polygon(0,20, 0,0, 3,6)
        polygon(-20,0, 0,0, -6,3)
        polygon(0,-7, 5,0, 0,7, -5,0)
    }
    private val ruby = Path().apply { polygon(0,-5, 3,0, 0,5, -3,0) }
    private val metal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, 420f, 0f, intArrayOf(0x40BA8336, 0xFFFCDC94.toInt(),
            0xFFBE802C.toInt(), 0xFFFFEDA9.toInt()), null, Shader.TileMode.CLAMP)
        strokeWidth = 3.2f
    }
    private val gold = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = polishedGold(20f) }
    private val enamel = Paint(Paint.ANTI_ALIAS_FLAG)
    private val feathers = FloatArray(24 * 4)
    private var sx = 1f
    private var sy = 1f

    override fun resize(w: Int, h: Int) {
        sx = w / 900f
        sy = h / 62f
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame, cover: Bitmap?, progress: Float) {
        val values = frame.displayBands
        val live = frame.playing && frame.hasSignal
        val bass = if (live) maxOf(frame.bass.unit(), frame.audioPulse.unit()) else 0f
        val count = spectrumCount(frame.detail, 24, 16, 10)
        for (i in 0 until count) {
            var strength = 0f
            if (live) {
                for (j in i * values.size / count until (i + 1) * values.size / count)
                    strength = maxOf(strength, values[j].unit())
            }
            val x = 394f - i * 362f / (count - 1)
            val lift = 2f + 26f * strength
            feathers[i * 4] = x + .32f * lift
            feathers[i * 4 + 1] = 31f + .78f * lift
            feathers[i * 4 + 2] = x - .32f * lift
            feathers[i * 4 + 3] = 31f - lift
        }
        val saved = canvas.save()
        canvas.scale(sx, sy)
        repeat(2) {
            if (live) {
                metal.alpha = 180
                canvas.drawLines(feathers, 0, count * 4, metal)
            }
            metal.alpha = 255
            canvas.drawPath(wing, metal)
            canvas.scale(-1f, 1f, 450f, 31f)
        }
        canvas.restoreToCount(saved)

        val center = canvas.save()
        canvas.translate(450f * sx, 31f * sy)
        val scale = minOf(sx, sy) * (1.34f + .20f * bass)
        canvas.scale(scale, scale)
        canvas.drawPath(star, gold)
        enamel.color = 0xFFFFF0BF.toInt()
        canvas.drawPath(facets, enamel)
        enamel.color = blend(0xFF9E1823.toInt(), 0xFFFF5541.toInt(), bass)
        canvas.drawPath(ruby, enamel)
        canvas.restoreToCount(center)
    }
}

/** Eight-sided gold seal. Its halo responds to transients without moving the transport icon. */
internal class TreasuryPlayFace : Drawable() {
    private val outline = Path().apply {
        polygon(0,-48, 34,-34, 48,0, 34,34, 0,48, -34,34, -48,0, -34,-34)
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gold = polishedGold(37f)
    private val glow = RadialGradient(0f, 0f, 50f,
        intArrayOf(0x00FFBA45, 0xFFFFBA45.toInt(), 0x00FFBA45), floatArrayOf(0f, .7f, 1f), Shader.TileMode.CLAMP)
    private var energy = 0
    private var faceAlpha = 255

    fun pulse(value: Float) {
        val next = (value.unit() * 24f).toInt()
        if (energy == next) return
        energy = next
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
        val scale = minOf(bounds.width(), bounds.height()) / 100f
        canvas.scale(scale, scale)
        ink.style = Paint.Style.FILL
        ink.shader = glow
        ink.alpha = (60 + energy * 7) * faceAlpha / 255
        canvas.drawCircle(0f, 0f, 50f, ink)
        ink.shader = gold
        ink.alpha = if (state.contains(android.R.attr.state_pressed)) faceAlpha * 3 / 4 else faceAlpha
        canvas.drawCircle(0f, 0f, 36.5f, ink)
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 1.2f
        canvas.drawCircle(0f, 0f, 41f, ink)
        ink.strokeWidth = 1.8f
        canvas.drawPath(outline, ink)
        canvas.restoreToCount(saved)
    }

    override fun isStateful() = true
    override fun onStateChange(state: IntArray) = true
    override fun setAlpha(alpha: Int) {
        faceAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }
    override fun getAlpha() = faceAlpha
    override fun setColorFilter(colorFilter: ColorFilter?) {
        ink.colorFilter = colorFilter
        invalidateSelf()
    }
    @Deprecated("Android drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
