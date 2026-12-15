package com.mek.carmusic

import android.graphics.*
import android.graphics.drawable.Drawable

/** Soft, static colour fields taken from the actual album; no blur buffers or frame loop. */
internal class AppleMusicBackdrop : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var upper = Color.rgb(115, 49, 68)
    private var lower = Color.rgb(48, 38, 65)
    private var glow = Color.rgb(159, 78, 80)
    private var base: Shader? = null
    private var bloom: Shader? = null
    private var shade: Shader? = null
    private val hsv = FloatArray(3)

    fun setArtwork(bitmap: Bitmap?) {
        if (bitmap == null || bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) {
            upper = Color.rgb(115, 49, 68); lower = Color.rgb(48, 38, 65); glow = Color.rgb(159, 78, 80)
        } else {
            // Saturated midtones outweigh white borders, dark letterboxing and small captions.
            fun sample(from: Int, end: Int): Int {
                var red = 0f
                var green = 0f
                var blue = 0f
                var total = 0f
                for (y in from until end) for (x in 0 until 12) {
                    val color = bitmap.getPixel(((x + .5f) * bitmap.width / 12).toInt().coerceAtMost(bitmap.width - 1),
                        ((y + .5f) * bitmap.height / 12).toInt().coerceAtMost(bitmap.height - 1))
                    Color.colorToHSV(color, hsv)
                    val weight = (.09f + hsv[1] * hsv[1]) * (.14f + hsv[2]) * Color.alpha(color)
                    red += Color.red(color) * weight
                    green += Color.green(color) * weight
                    blue += Color.blue(color) * weight
                    total += weight
                }
                return if (total > 0f) Color.rgb((red / total).toInt(), (green / total).toInt(), (blue / total).toInt())
                    else 0xFF7A465E.toInt()
            }
            fun shadeOf(source: Int, brightness: Float): Int {
                Color.colorToHSV(source, hsv)
                if (hsv[1] < .09f) hsv[0] = 248f
                hsv[1] = (.13f + hsv[1] * 1.03f).coerceAtMost(.79f)
                hsv[2] = brightness * (.77f + .23f * hsv[2])
                return Color.HSVToColor(hsv)
            }
            val top = sample(0, 6)
            val bottom = sample(6, 12)
            upper = shadeOf(top, .46f)
            lower = shadeOf(bottom, .27f)
            glow = shadeOf(top, .76f)
        }
        rebuild(); invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) { rebuild() }
    private fun rebuild() {
        val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
        if (w <= 0 || h <= 0) return
        base = LinearGradient(0f, 0f, w * .7f, h, intArrayOf(upper, lower), null, Shader.TileMode.CLAMP)
        bloom = RadialGradient(w * .18f, h * .28f, maxOf(w, h) * .65f,
            intArrayOf((glow and 0xFFFFFF) or 0x74000000, glow and 0xFFFFFF), null, Shader.TileMode.CLAMP)
        shade = LinearGradient(0f, h * .35f, 0f, h, intArrayOf(0x00000000, 0x6A000000), null, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        paint.shader = base; canvas.drawRect(bounds, paint)
        paint.shader = bloom; canvas.drawRect(bounds, paint)
        paint.shader = shade; canvas.drawRect(bounds, paint)
        paint.shader = null
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Suppress("OVERRIDE_DEPRECATION") override fun getOpacity(): Int = PixelFormat.OPAQUE
}
