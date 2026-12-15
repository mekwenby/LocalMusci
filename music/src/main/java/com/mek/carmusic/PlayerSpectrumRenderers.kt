package com.mek.carmusic

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private fun energy(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

/** Peak pooling keeps a narrow tone visible even in the smallest style preview. */
private fun bandMaximum(values: FloatArray, group: Int, groups: Int): Float {
    if (values.isEmpty()) return 0f
    val start = group * values.size / groups
    val end = maxOf(start + 1, (group + 1) * values.size / groups)
    var peak = 0f
    for (i in start until end) peak = maxOf(peak, energy(values[i]))
    return peak
}

private fun stroke() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeJoin = Paint.Join.ROUND
}

/** A unit gradient shared by all flares of the same color. No blur layers or bitmap caches. */
private class Light {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun color(tint: Int) {
        paint.shader = RadialGradient(
            0f, 0f, 1f, intArrayOf(tint, withAlpha(tint, 112), withAlpha(tint, 0)),
            floatArrayOf(0f, .35f, 1f), Shader.TileMode.CLAMP,
        )
    }

    fun draw(canvas: Canvas, x: Float, y: Float, rx: Float, ry: Float, alpha: Float) {
        if (alpha < 1f || rx <= 0f || ry <= 0f) return
        paint.alpha = alpha.toInt().coerceAtMost(255)
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(rx, ry)
        canvas.drawRect(-1f, -1f, 1f, 1f, paint)
        canvas.restore()
    }
}

/** Resolves the real lyric viewport at draw time, after the playback controls have been laid out. */
private class PlayerSpectrumSurface {
    var w = 0f
    var top = 0f
    var span = 0f
    var unit = 1f
    var mini = false
    var detail = 2
    var open = false
    var power = 0f
    var bass = 0f
    var hit = 0f
    var moving = false
    var seconds = 0f
    private val background = Paint()
    private val mist = Light()
    private lateinit var bands: FloatArray

    fun resize(frame: SpectrumFrame): Boolean {
        w = frame.width
        val h = frame.height
        if (!w.isFinite() || !h.isFinite() || w < 1f || h < 1f) {
            w = 0f
            return false
        }
        mini = minOf(w, h) < frame.dp(125f)
        seconds = 0f
        unit = maxOf(.65f, minOf(w, h) / if (mini) 185f else 560f)
        top = h * (if (mini) .05f else .15f)
        val p = frame.palette
        background.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(blend(p.background, Color.BLACK, .43f), p.background,
                blend(p.background, p.secondary, .09f), p.background),
            floatArrayOf(0f, .33f, .65f, .89f), Shader.TileMode.CLAMP,
        )
        mist.color(p.accent)
        return true
    }

    fun begin(canvas: Canvas, frame: SpectrumFrame): Boolean {
        if (w <= 0f) return false
        detail = frame.detail
        open = mini || frame.spectrumOnly
        val bottom = when {
            mini -> frame.height * .95f
            frame.lyricsBottom > top -> minOf(frame.lyricsBottom, frame.height * .86f)
            else -> frame.height * .72f
        }
        span = bottom - top
        bands = frame.displayBands
        // idle() also produces band values. Never feed these or the previous song's peaks to a style.
        moving = frame.playing && frame.hasSignal && bands.isNotEmpty()
        power = band(0, 1)
        moving = moving && power > .004f
        bass = if (moving) maxOf(energy(frame.bass), band(0, 6)) else 0f
        hit = if (moving) energy(frame.audioPulse) else 0f
        // Hold the orbital phase at pause rather than snapping every head back to its origin.
        if (moving) seconds = frame.animMs / 1000f
        canvas.drawRect(0f, 0f, w, frame.height, background)
        if (detail > 0) mist.draw(canvas, w * .5f, top + span * .8f, w * .68f, span * .45f, 13f + power * 22f)
        return span > 1f
    }

    fun band(i: Int, count: Int): Float = if (moving) bandMaximum(bands, i, count) else 0f
}

/** Two banks of blue-green meters, a separate amber peak rail and a short reflected image. */
internal class LedEqualizerRenderer : SpectrumRenderer {
    private val s = PlayerSpectrumSurface()
    private val slots = stroke()
    private val lit = stroke()
    private val caps = stroke()
    private val backlight = Light()
    private val ticks = stroke()
    private val lamps = FloatArray(2 * 22 * 24 * 4)
    private val peaks = FloatArray(2 * 22 * 4)
    private val grid = FloatArray(lamps.size)
    private var columns = 0
    private var rows = 0
    private var lastHeight = 0f

    override fun onSizeChanged(frame: SpectrumFrame) {
        if (!s.resize(frame)) return
        lastHeight = 0f
        val p = frame.palette
        slots.color = withAlpha(p.secondary, 39)
        caps.color = p.hot
        ticks.color = withAlpha(p.accent, 115)
        ticks.strokeWidth = s.unit * .7f
        backlight.color(p.accent)
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame) {
        if (!s.begin(canvas, frame)) return
        val w = s.w
        val base = s.top + s.span * .88f
        val height = s.span * (if (s.open) .82f else .39f)
        val targetColumns = if (s.mini) 9 else spectrumCount(s.detail, 22, 18, 12)
        if (columns != targetColumns) {
            columns = targetColumns
            rows = if (s.mini) 11 else spectrumCount(s.detail, 24, 18, 12)
            lastHeight = 0f
        }
        val dx = .46f * w / columns
        val dy = height / rows
        if (lastHeight != height) {
            lastHeight = height
            slots.strokeWidth = dy * .62f
            lit.strokeWidth = dy * .68f
            caps.strokeWidth = dy * .44f
            val p = frame.palette
            lit.shader = LinearGradient(
                0f, base, 0f, base - height, intArrayOf(p.secondary, p.accent, p.hot),
                floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP,
            )
            var n = 0
            for (column in 0 until columns) {
                val left = .04f * w + dx * (column + .12f)
                for (row in 0 until rows) {
                    val y = base - dy * (row + .5f)
                    n = pair(grid, n, left, left + dx * .76f, y, w)
                }
            }
        }
        canvas.drawLines(grid, 0, columns * rows * 8, slots)
        val floor = base + .5f * dy
        canvas.drawLine(w * .04f, floor, w * .96f, floor, ticks)
        for (row in 0..rows step 3) {
            val y = base - dy * row
            canvas.drawLine(w * .018f, y, w * .03f, y, ticks)
            canvas.drawLine(w * .97f, y, w * .982f, y, ticks)
        }
        if (!s.moving) return
        var n = 0
        var m = 0
        for (column in 0 until columns) {
            val level = s.band(column, columns)
            val count = (sqrt(level) * rows + .5f).toInt()
            val left = .04f * w + dx * (column + .12f)
            val x = left + dx * .38f
            if (count > 0) {
                if (s.detail == 2 || (s.detail == 1 && column % 2 == 0)) {
                    val strength = level * (92f + 74f * s.hit)
                    val y = base - dy * count
                    backlight.draw(canvas, x, y, dx * 2.7f, dy * 6f, strength)
                    backlight.draw(canvas, w - x, y, dx * 2.7f, dy * 6f, strength)
                }
                System.arraycopy(grid, column * rows * 8, lamps, n, count * 8)
                n += count * 8
            }
            val peak = bandMaximum(frame.displayPeaks, column, columns)
            if (peak > .01f) {
                val peakRow = maxOf(count.toFloat(), sqrt(peak) * rows)
                m = pair(peaks, m, left, left + dx * .76f, base - dy * (peakRow + .55f), w)
            }
        }
        // A compressed reflection shares exactly the geometry and color of the lit cells.
        if (s.detail > 0) {
            canvas.save()
            canvas.scale(1f, -.12f, w * .5f, floor)
            lit.alpha = 66
            canvas.drawLines(lamps, 0, n, lit)
            canvas.restore()
        }
        lit.alpha = if (s.open) 255 else (178f + 35f * s.hit).toInt()
        canvas.drawLines(lamps, 0, n, lit)
        canvas.drawLines(peaks, 0, m, caps)
    }

    private fun pair(array: FloatArray, offset: Int, left: Float, right: Float, y: Float, w: Float): Int {
        var n = offset
        array[n++] = left
        array[n++] = y
        array[n++] = right
        array[n++] = y
        array[n++] = w - left
        array[n++] = y
        array[n++] = w - right
        array[n++] = y
        return n
    }
}

/** Inclined amber orbits. The two halves of each arc carry different frequency groups. */
internal class SideColumnsRenderer : SpectrumRenderer {
    private val s = PlayerSpectrumSurface()
    private val ember = Light()
    private val track = stroke()
    private val comet = stroke().apply { strokeCap = Paint.Cap.ROUND }
    private val point = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dust = FloatArray(112 * 2)
    private val ticks = FloatArray(2 * 48 * 4)
    private val tickX = FloatArray(48)
    private val tickY = FloatArray(48)
    private var cachedTicks = 0

    override fun onSizeChanged(frame: SpectrumFrame) {
        if (!s.resize(frame)) return
        ember.color(frame.palette.accent)
        track.strokeWidth = s.unit * .76f
        point.strokeCap = Paint.Cap.ROUND
        for (i in 0 until dust.size / 2) {
            // A low-discrepancy star field stays anchored when playback stops.
            dust[i * 2] = (i * .618034f % 1f) * s.w
            dust[i * 2 + 1] = frame.height * (.14f + .57f * (i * .414214f % 1f))
        }
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame) {
        if (!s.begin(canvas, frame)) return
        val p = frame.palette
        val cx = s.w * .5f
        val cy = s.top + s.span * .5f
        val unit = s.unit
        point.color = withAlpha(p.accent, 102)
        point.strokeWidth = unit * 1.1f
        canvas.drawPoints(dust, 0, spectrumCount(s.detail, dust.size, 128, 64), point)
        canvas.save()
        canvas.translate(cx, cy)
        val rings = if (s.mini || s.detail == 0) 2 else 3
        val scale = .96f + s.bass * .047f + s.hit * .027f
        for (i in 0 until rings) {
            val angle = sin(s.seconds * .32f + i * 2.3f)
            val rx = cx * (.97f - .113f * i + angle * .02f) * scale
            val ry = s.span * ((if (s.open) .38f - .095f * i else .41f - .039f * i) + angle * .027f)
            val tilt = (if (i == 1) -.18f else .09f + .065f * i) + angle * .04f
            canvas.save()
            canvas.skew(0f, tilt * s.span / rx)
            track.color = withAlpha(p.accent, if (s.open) 97 else 58)
            canvas.drawOval(-rx, -ry, rx, ry, track)
            if (i == 0) drawTicks(canvas, rx, ry, p)
            for (side in 0..1) {
                val index = i * 2 + side
                val strength = s.band(index, rings * 2)
                val period = 3.8f + index * .53f
                val phase = (.20f + .357f * index + s.seconds / period) % 1f
                val direction = if (i == 1) -1f else 1f
                val head = if (s.open) {
                    side * 180f + phase * 360f * direction
                } else {
                    // Keep bright heads in the gutters. Attenuate them when wrapping at each tip.
                    side * 180f + (phase - .5f) * 117f * direction
                }
                val fade = if (s.open) 1f else minOf(1f, phase * 7f, (1f - phase) * 7f)
                val tail = if (s.open) 42f + strength * 68f else minOf(phase * 117f, 26f + strength * 44f)
                val light = (.45f + .30f * s.power + .25f * strength) * fade
                val tint = if (i == 1) p.hot else p.accent
                val angleRad = head * (PI / 180.0).toFloat()
                val x = rx * cos(angleRad)
                val y = ry * sin(angleRad)
                val radius = unit * (1.9f + 2.6f * strength + 1.7f * s.hit)
                if (s.detail > 0 || i == 0) ember.draw(canvas, x, y, radius * 12f, radius * 12f, 138f * light)
                val steps = if (s.mini) 5 else spectrumCount(s.detail, 10, 6, 4)
                val arc = tail / steps * direction
                for (j in 0 until steps) {
                    val u = 1f - j / steps.toFloat()
                    comet.color = withAlpha(tint, (light * u * 255f).toInt())
                    comet.strokeWidth = radius * (.17f + .77f * u)
                    val start = head - j * arc - maxOf(arc, 0f)
                    canvas.drawArc(-rx, -ry, rx, ry, start, abs(arc), false, comet)
                }
                point.color = withAlpha(p.text, (255f * fade).toInt())
                canvas.drawCircle(x, y, radius, point)
                if (i == 0) {
                    comet.color = point.color
                    comet.strokeWidth = unit * .8f
                    canvas.drawLine(x, y - radius * 4f, x, y + radius * 4f, comet)
                    canvas.drawLine(x - radius * 2.6f, y, x + radius * 2.6f, y, comet)
                }
            }
            canvas.restore()
        }
        canvas.restore()
    }

    private fun drawTicks(canvas: Canvas, rx: Float, ry: Float, palette: LedPalette) {
        val count = if (s.mini) 16 else spectrumCount(s.detail, 48, 32, 24)
        if (count != cachedTicks) {
            cachedTicks = count
            for (j in 0 until count) {
                val a = (j / (count - 1f) - .5f) * 2.32f
                tickX[j] = cos(a)
                tickY[j] = sin(a)
            }
        }
        var n = 0
        for (j in 0 until count) {
            val dx = tickX[j]
            val dy = tickY[j]
            val length = .017f + s.band(j, count) * .13f + (if (j % 4 == 0) .022f else 0f)
            for (side in 0..1) {
                val x = rx * dx * (if (side == 0) -1f else 1f)
                val y = ry * dy
                ticks[n++] = x
                ticks[n++] = y
                ticks[n++] = x * (1f - length)
                ticks[n++] = y * (1f - length)
            }
        }
        comet.color = withAlpha(palette.accent, (83f + s.power * 116f).toInt())
        comet.strokeWidth = s.unit * 1.15f
        canvas.drawLines(ticks, 0, n, comet)
    }
}

/** Prismatic fans. The two sets of fibers share a moving focus on their respective side. */
internal class SpectrumRibbonRenderer : SpectrumRenderer {
    private val s = PlayerSpectrumSurface()
    private val beam = Array(2) { stroke() }
    private val flare = Array(2) { Light() }
    private val filament = Path()
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onSizeChanged(frame: SpectrumFrame) {
        if (!s.resize(frame)) return
        val p = frame.palette
        for (side in 0..1) {
            val tint = if (side == 0) p.secondary else p.hot
            flare[side].color(tint)
            beam[side].shader = LinearGradient(
                0f, 0f, s.w, 0f,
                intArrayOf(tint, blend(tint, Color.WHITE, .4f), p.accent, tint, withAlpha(tint, 0)),
                floatArrayOf(0f, .15f, .36f, .68f, 1f), Shader.TileMode.CLAMP,
            )
        }
        core.color = p.text
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame) {
        if (!s.begin(canvas, frame)) return
        val w = s.w
        val h = s.span
        val count = if (s.mini) 9 else spectrumCount(s.detail, 20, 13, 8)
        for (side in 0..1) {
            canvas.save()
            canvas.translate(if (side == 0) 0f else w, s.top)
            if (side == 1) canvas.scale(-1f, 1f)
            val t = s.seconds * .73f + side * 2.6f
            val strength = s.band(side, 2)
            val x = w * (if (s.open) .26f + .09f * sin(t) + .09f * strength
                else .105f + .036f * sin(t) + .04f * strength)
            val y = h * ((if (s.open) .46f else .57f) + .17f * cos(t) - .065f * s.bass)
            val glow = flare[side]
            val paint = beam[side]
            glow.draw(canvas, x, y, .24f * w, .36f * h, 82f + 42f * strength)
            for (i in 0 until count) {
                val u = i / (count - 1f)
                val level = s.band(i * 2 + side, count * 2)
                val bend = sin(t * 1.55f + u * 5f)
                val start = (.03f + .37f * u + .07f * bend) * h
                val end = if (s.open) .37f + .53f * u else .87f + .085f * u
                val spread = (.22f + .56f * u + .19f * level) * w
                val drop = (.08f + .47f * (1f - u) - .18f * level + .08f * bend) * h
                // The incoming and outgoing tangents meet at the focus, like a bundle of fibers.
                filament.rewind()
                filament.moveTo(-.04f * w, start)
                filament.cubicTo(
                    x * (1.9f - u) + level * w * .1f, -.04f * h + start * .65f,
                    x - .09f * w * (1f - u), y - drop * .5f, x, y,
                )
                filament.cubicTo(
                    x + .18f * w * (1f - u), y + drop,
                    spread, h * (end - .19f * u + .12f * bend - .15f * level),
                    w, end * h,
                )
                val rim = i == 0 || i == count - 1
                val brightness = (if (rim) 136f else 42f) + s.power * 49f + level * 102f
                if ((rim && s.detail > 0) || (s.detail == 2 && i % 4 == 1)) {
                    paint.strokeWidth = s.unit * (8f + 9f * level)
                    paint.alpha = (brightness * .14f).toInt()
                    canvas.drawPath(filament, paint)
                }
                paint.strokeWidth = s.unit * ((if (rim) 1.3f else .62f) + .94f * level)
                paint.alpha = brightness.toInt().coerceAtMost(255)
                canvas.drawPath(filament, paint)
            }
            val radius = s.unit * (1.7f + 1.4f * strength + 2.1f * s.hit)
            glow.draw(canvas, x, y, radius * 34f, radius * 1.4f, 230f)
            if (s.detail > 0) glow.draw(canvas, x, y, radius * 1.5f, radius * 14f, 185f)
            canvas.drawCircle(x, y, radius, core)
            canvas.restore()
        }
    }
}

/** Each ridge is an actual time slice of the spectrum, moving out from the sunset. */
internal class BeatGridRenderer : SpectrumRenderer {
    private val s = PlayerSpectrumSurface()
    private val sky = Light()
    private val sun = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = stroke()
    private val mesh = stroke()
    private val ridge = Path()
    private val guides = Path()
    private val history = Array(18) { FloatArray(25) }
    private val lastY = FloatArray(history[0].size)
    private var cursor = 0
    private var lastSlice = -1L
    private var count = 0
    private var rows = 0

    override fun onSizeChanged(frame: SpectrumFrame) {
        if (!s.resize(frame)) return
        val p = frame.palette
        sky.color(p.hot)
        sun.shader = LinearGradient(
            0f, -1f, 0f, 0f, p.hot, p.accent, Shader.TileMode.CLAMP,
        )
        rim.shader = LinearGradient(
            0f, 0f, s.w, 0f, intArrayOf(p.secondary, p.accent, p.hot, p.accent, p.secondary),
            floatArrayOf(0f, .22f, .50f, .78f, 1f), Shader.TileMode.CLAMP,
        )
        mesh.color = withAlpha(p.secondary, 94)
        mesh.strokeWidth = .75f * s.unit
        count = if (s.mini) 13 else history[0].size
        rows = if (s.mini) 8 else history.size
        lastSlice = -1L
    }

    private fun record(now: Long) {
        val slice = now / SLICE_MS
        if (!s.moving || lastSlice < 0L || slice < lastSlice || slice - lastSlice >= rows) {
            cursor = 0
            for (row in history) row.fill(0f)
        } else {
            // Duplicate missed samples across short display stalls, without shifting any arrays.
            repeat((slice - lastSlice).toInt()) {
                val previous = cursor
                cursor = (cursor + 1) % rows
                history[previous].copyInto(history[cursor])
            }
        }
        for (j in 0 until count) history[cursor][j] = s.band(j, count)
        if (s.moving && lastSlice < 0L) {
            for (i in 1 until rows) history[cursor].copyInto(history[i])
        }
        lastSlice = if (s.moving) slice else -1L
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame) {
        if (!s.begin(canvas, frame)) return
        val cx = s.w * .5f
        val horizon = s.top + s.span * (if (s.open) .47f else .68f)
        val depth = s.top + s.span - horizon
        val radius = minOf(s.w, s.span) * (if (s.open) .21f else .091f) * (1f + .14f * s.bass)
        sky.draw(canvas, cx, horizon, radius * 3.5f, radius * 1.75f, 93f + 50f * s.hit)
        // The upper arc is solid; progressively narrower strips disappear into the horizon.
        canvas.save()
        canvas.translate(cx, horizon)
        canvas.scale(radius, radius)
        sun.alpha = if (s.open) 230 else 140
        canvas.drawArc(-1f, -1f, 1f, 1f, 204f, 132f, false, sun)
        for (k in 0..3) {
            val y = -.37f + .10f * k
            val x = sqrt(1f - y * y)
            canvas.drawRect(-x, y, x, y + .076f - .012f * k, sun)
        }
        canvas.restore()
        rim.alpha = 190
        rim.strokeWidth = s.unit * (1.1f + .9f * s.hit)
        canvas.drawLine(0f, horizon, s.w, horizon, rim)

        record(frame.animMs)
        val slide = if (s.moving) (frame.animMs % SLICE_MS) / SLICE_MS.toFloat() else 0f
        var previousHalf = 0f
        guides.rewind()
        // Keep all time slices for an immediate quality switch, draw fewer ridges and guides.
        val rowStride = if (s.mini) 1 else spectrumCount(s.detail, 1, 2, 3)
        val guideStride = spectrumCount(s.detail, 1, 2, 4)
        for (i in 0 until rows step rowStride) {
            val z = (i + slide) / rows
            val perspective = z * (.3f + .7f * z)
            val half = cx * (.78f + .72f * perspective)
            val base = horizon + depth * perspective
            val row = history[(cursor + rows - i) % rows]
            ridge.rewind()
            for (j in 0 until count) {
                val u = 2f * j / (count - 1) - 1f
                val x = cx + u * half
                val slope = abs(u)
                val hill = .5f + .5f * sin(10f * u + z * 5.2f)
                val relief = slope * (.22f + .22f * hill) + (.22f + .73f * slope) * row[j]
                val y = base - depth * (.30f + .23f * z) * relief
                if (j == 0) ridge.moveTo(x, y) else ridge.lineTo(x, y)
                if (i != 0 && j % guideStride == 0) {
                    guides.moveTo(cx + u * previousHalf, lastY[j])
                    guides.lineTo(x, y)
                }
                lastY[j] = y
            }
            previousHalf = half
            rim.alpha = ((82f + 88f * z + 75f * s.power) * minOf(1f, (1f - z) * 6f)).toInt()
            rim.strokeWidth = s.unit * (.64f + .99f * z)
            canvas.drawPath(ridge, rim)
        }
        canvas.drawPath(guides, mesh)
    }

    private companion object {
        const val SLICE_MS = 115L
    }
}
