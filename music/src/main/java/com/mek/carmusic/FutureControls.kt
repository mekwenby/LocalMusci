package com.mek.carmusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** Angled seams on the city dashboard. The same outline is reused at each size. */
internal class CutPanel(private val fill: Int, private val rim: Int) : Drawable() {
    private val shape = Path()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onBoundsChange(bounds: android.graphics.Rect) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val cut = min(w, h) * .19f
        shape.rewind()
        shape.moveTo(cut, 0f)
        shape.lineTo(w, 0f)
        shape.lineTo(w, h - cut)
        shape.lineTo(w - cut, h)
        shape.lineTo(0f, h)
        shape.lineTo(0f, cut)
        shape.close()
        shape.offset(bounds.left.toFloat(), bounds.top.toFloat())
        ink.strokeWidth = (h * .018f).coerceAtLeast(1f)
    }
    override fun draw(canvas: Canvas) {
        ink.style = Paint.Style.FILL
        ink.color = fill
        canvas.drawPath(shape, ink)
        ink.style = Paint.Style.STROKE
        ink.color = rim
        canvas.drawPath(shape, ink)
    }
    override fun setAlpha(alpha: Int) { ink.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { ink.colorFilter = filter }
    @Deprecated("Android drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

internal fun MusicTheme.instrumentButton(primary: Boolean, tool: Boolean, accent: Int, unit: Float): Drawable {
    fun face(pressed: Boolean): Drawable {
        val color = if (primary) accent else when (this) {
            MusicTheme.CITY -> 0xee161723.toInt()
            MusicTheme.TREASURY -> 0xE2090E1E.toInt()
            MusicTheme.SABER -> 0xE2071B39.toInt()
            MusicTheme.ORBITAL -> if (tool) 0xff171a1e.toInt() else 0xff2c3136.toInt()
            else -> blend(panel, accent, .045f)
        }
        val c = if (pressed) blend(color, Color.BLACK, .23f) else color
        val rim = when {
            primary -> blend(c, Color.WHITE, .32f)
            this == MusicTheme.TREASURY -> withAlpha(accent, 115)
            this == MusicTheme.SABER -> 0x857FDBE9.toInt()
            else -> blend(c, text, .16f)
        }
        if (this == MusicTheme.CITY) return CutPanel(c, rim)
        return GradientDrawable().apply {
            if (this@instrumentButton == MusicTheme.ORBITAL) {
                cornerRadius = unit * if (tool) 8f else 10f
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                val top = blend(c, Color.WHITE, if (primary) .12f else .045f)
                val base = blend(c, Color.BLACK, if (tool || pressed) .12f else .35f)
                colors = if (pressed) intArrayOf(base, c) else intArrayOf(top, c, c, base)
            } else {
                if (tool) cornerRadius = unit * 32 else shape = GradientDrawable.OVAL
                setColor(c)
            }
            setStroke(unit.toInt().coerceAtLeast(1), rim)
        }
    }
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), face(true))
        addState(intArrayOf(), face(false))
    }
}

internal class FutureSignal(context: Context, private val theme: MusicTheme,
    private val color: Int, private val compact: Boolean = false) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringColors = if (theme == MusicTheme.BLADE_WORLD && !compact) {
        intArrayOf(color, theme.secondary, 0xFFFFE3AC.toInt())
    } else if (theme == MusicTheme.TREASURY && !compact) {
        intArrayOf(0xFFFFEAB7.toInt(), 0xFFC48A3C.toInt(), color)
    } else if (theme == MusicTheme.TRAILS && !compact) {
        IntArray(3) { blend(color, theme.secondary, it * .42f) }
    } else null
    private val peaks = FloatArray(if (ringColors == null) 23 else 0) {
        .2f + .56f * abs(sin(it * .79f) * sin(it * .24f))
    }
    private var phase = 0f
    private var pulse = 0f
    fun sample(frame: SpectrumFrame) {
        if (theme == MusicTheme.SABER) {
            val next = if (frame.playing && frame.hasSignal) frame.audioPulse else 0f
            if (next != pulse) {
                pulse = next
                invalidate()
            }
            return
        }
        if (!frame.hasSignal && pulse == 0f && !frame.playing) return
        val nextPhase = frame.animMs % 12000 / 12000f * 360
        if (ringColors != null) {
            if (phase == nextPhase && pulse == frame.audioPulse) return
        } else if (frame.hasSignal) {
            val values = frame.displayBands
            for (i in peaks.indices) {
                val index = i * values.size / peaks.size
                peaks[i] = maxOf(values[index], values[minOf(index+1, values.lastIndex)])
            }
        }
        phase = nextPhase
        pulse = frame.audioPulse
        invalidate()
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (theme == MusicTheme.CITY && !compact) {
            p.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, theme.secondary, color, Shader.TileMode.CLAMP)
        }
    }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val s = minOf(w,h)
        val mid = h / 2f
        p.color = color
        if (theme == MusicTheme.SABER) {
            // A reflected crown above the lake. Leave the compact emblem clear at small sizes.
            val saved = c.save()
            c.translate(w * .5f, mid)
            c.scale(s, s)
            p.strokeWidth = if (compact) .082f else .049f
            p.strokeCap = Paint.Cap.ROUND
            p.color = 0xFFFFDA83.toInt()
            val top = if (compact) -.38f else -.32f - .09f * pulse
            for (side in -1..1 step 2) {
                c.drawLine(0f, top, side * .18f, -.04f, p)
                c.drawLine(side * .18f, -.04f, side * .39f, -.22f, p)
                c.drawLine(side * .39f, -.22f, side * .31f, .11f, p)
            }
            c.drawLine(-.31f, .11f, .31f, .11f, p)
            p.color = 0xFF8FF4DF.toInt()
            val ripple = .25f + .12f * pulse
            c.drawLine(-ripple, .25f, ripple, .25f, p)
            if (!compact) {
                c.drawLine(-ripple * .55f, .36f, ripple * .55f, .36f, p)
                c.drawCircle(0f, -.02f, .046f + .025f * pulse, p)
            }
            c.restoreToCount(saved)
            return
        }
        if (compact) {
            if (theme == MusicTheme.TREASURY) {
                val saved = c.save()
                c.translate(w * .5f, mid)
                p.strokeCap = Paint.Cap.SQUARE
                repeat(4) { i ->
                    val radius = s * (if (i % 2 == 0) .42f else .31f)
                    p.strokeWidth = s * .073f
                    c.drawLine(-radius, 0f, radius, 0f, p)
                    c.rotate(45f)
                }
                c.drawCircle(0f, 0f, s * .21f, p)
                p.color = theme.secondary
                c.drawCircle(0f, 0f, s * .108f, p)
                c.restoreToCount(saved)
            } else if (theme.artworkBehindHeader) {
                p.strokeWidth = s * .19f
                repeat(3) {
                    p.color = if (it == 2) theme.secondary else color
                    val x = w * (.1f + it * .26f)
                    c.drawLine(x, h*.84f, x + w*.26f, h*.16f, p)
                }
            } else {
                val count = if (theme == MusicTheme.ORBITAL) 5 else 4
                repeat(count) { i ->
                    val tall = h * (.47f - .31f * abs(i - 2) / 2f)
                    val x = (i+.5f)*w/count
                    c.drawRoundRect(x - w*.056f, mid-tall, x + w*.056f, mid+tall, s*.055f, s*.055f, p)
                }
            }
        } else if (ringColors != null) {
            p.strokeWidth = s * .03f
            p.strokeCap = Paint.Cap.ROUND
            p.style = Paint.Style.STROKE
            for (i in ringColors.indices) {
                p.color = ringColors[i]
                val r = s * (.25f + .096f*i + .02f*pulse)
                c.drawArc(w*.5f-r,mid-r,w*.5f+r,mid+r, 204f - i*40f + phase*(if (i==1) -1f else 1f),
                    210f + i*20f + pulse*23f, false,p)
            }
            p.style = Paint.Style.FILL
            p.color = if (theme == MusicTheme.TREASURY) 0xFFFF5950.toInt() else color
            c.drawCircle(w*.5f,mid,s*.044f,p)
        } else {
            val step = w / peaks.size
            for (i in peaks.indices) {
                val hh = mid * (.09f + peaks[i]*.92f).coerceAtMost(1f)
                val x = step * (i+.5f)
                c.drawRoundRect(x-step*.28f, mid-hh, x+step*.28f, mid+hh, step*.22f,step*.22f,p)
            }
        }
    }
}
