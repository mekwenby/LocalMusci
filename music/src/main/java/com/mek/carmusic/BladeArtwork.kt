package com.mek.carmusic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.widget.ImageView
import kotlin.math.max

/** Bundled pictures only. Never replace song artwork in the library or media session. */
internal object PosterBitmaps {
    private val cache = object : LruCache<Int, Bitmap>(14 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount
    }

    fun load(context: Context, id: Int): Bitmap? = cache.get(id) ?:
        BitmapFactory.decodeResource(context.resources, id)?.also { cache.put(id, it) }
}

internal object BladeArt {
    fun sky(context: Context, preview: Boolean) =
        PosterBitmaps.load(context, if (preview) R.drawable.blade_sky_thumb else R.drawable.blade_sky)
    fun poster(context: Context, preview: Boolean) =
        PosterBitmaps.load(context, if (preview) R.drawable.blade_world_thumb else R.drawable.blade_world)
}

/** A static full-bleed illustration. The beat meter is a separate, much smaller view. */
internal class BladePoster @JvmOverloads constructor(context: Context, private val preview: Boolean = false) : ImageView(context) {
    private val fade = Paint()
    init {
        scaleType = ScaleType.CENTER_CROP
        setImageBitmap(BladeArt.poster(context, preview))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!preview && h > 0) fade.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xD9100E12.toInt(), 0x66100E12, 0x00100E12, 0x00100E12, 0xFF100E12.toInt()),
            floatArrayOf(0f, .20f, .37f, .73f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!preview) canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fade)
    }
}

/** A narrow illuminated horizon with mirrored audio bands. */
internal class BladePulseArtwork : FutureArtwork {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val enamel = Paint(Paint.ANTI_ALIAS_FLAG)
    private val points = FloatArray(48 * 4)
    private val diamond = Path()
    private var w = 0f
    private var h = 0f

    override fun resize(w: Int, h: Int) {
        this.w = w.toFloat()
        this.h = h.toFloat()
        if (w <= 0 || h <= 0) return
        line.shader = LinearGradient(0f, 0f, this.w, 0f, intArrayOf(0x00FF6038, 0xFFFF6038.toInt(),
            0xFFFFE3AC.toInt(), 0xFFFF6038.toInt(), 0x00FF6038), null, Shader.TileMode.CLAMP)
        diamond.rewind()
        diamond.moveTo(w * .5f, h * .23f)
        diamond.lineTo(w * .5f + h * .14f, h * .5f)
        diamond.lineTo(w * .5f, h * .77f)
        diamond.lineTo(w * .5f - h * .14f, h * .5f)
        diamond.close()
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame, cover: Bitmap?, progress: Float) {
        val values = frame.displayBands
        val live = frame.playing && frame.hasSignal && values.isNotEmpty()
        val half = spectrumCount(frame.detail, 24, 16, 10)
        val cy = h * .5f
        val cx = w * .5f
        val step = (cx - .25f * h) / half
        val thickness = max(1f, h * .025f)
        var n = 0
        for (i in 0 until half) {
            val energy = if (live) values[i * values.size / half].coerceIn(0f, 1f) else 0f
            val distance = i * step + h * .30f
            val lift = h * (.025f + (if (i % 4 == 0) .083f else .021f) + .35f * energy)
            for (side in -1..1 step 2) {
                val x = cx + side * distance
                points[n++] = x - lift * .18f
                points[n++] = cy + lift
                points[n++] = x + lift * .18f
                points[n++] = cy - lift
            }
        }
        line.strokeWidth = thickness
        line.alpha = 170
        canvas.drawLine(0f, cy, w, cy, line)
        line.strokeWidth = thickness * 1.9f
        line.alpha = if (live) 245 else 151
        canvas.drawLines(points, 0, n, line)
        enamel.color = 0xFFFFD895.toInt()
        canvas.drawPath(diamond, enamel)
    }
}

/** Two bronze rings, light ticks and a restrained beat glow around the play icon. */
internal class BladePlayFace : Drawable() {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private var face: Shader? = null
    private var glow: Shader? = null
    private var energy = 0
    fun pulse(value: Float) {
        val next = (value.coerceIn(0f, 1f) * 24f).toInt()
        if (energy == next) return
        energy = next
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        val r = minOf(bounds.width(), bounds.height()) * .5f
        if (r <= 0f) return
        face = LinearGradient(0f, -r, 0f, r, intArrayOf(0xFFFFDC92.toInt(),
            0xFFFF8B46.toInt(), 0xFFFB4526.toInt()), null, Shader.TileMode.CLAMP)
        glow = RadialGradient(0f, 0f, r, intArrayOf(0x00FF692F, 0xFFFF6E2A.toInt(), 0x00FF692F),
            floatArrayOf(0f, .69f, 1f), Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val r = minOf(bounds.width(), bounds.height()) * .5f
        val save = canvas.save()
        canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
        ink.style = Paint.Style.FILL
        ink.shader = glow
        ink.alpha = 84 + energy * 6
        canvas.drawCircle(0f, 0f, r, ink)
        ink.shader = face
        ink.alpha = if (state.contains(android.R.attr.state_pressed)) 180 else 255
        canvas.drawCircle(0f, 0f, r * .69f, ink)
        ink.shader = null
        ink.color = 0xFFFFC67A.toInt()
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = max(1f, r * .018f)
        canvas.drawCircle(0f, 0f, r * .76f, ink)
        val outer = r * .86f
        for (i in 0..3) {
            canvas.drawArc(-outer, -outer, outer, outer, 5f, 80f, false, ink)
            canvas.drawLine(0f, outer - r * .05f, 0f, outer + r * .05f, ink)
            canvas.rotate(90f)
        }
        canvas.restoreToCount(save)
    }

    override fun isStateful() = true
    override fun onStateChange(state: IntArray) = true
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) { ink.colorFilter = colorFilter }
    @Deprecated("Android drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
