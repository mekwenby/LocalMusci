package com.mek.carmusic

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

private const val TAU = (2 * PI).toFloat()
private val CLAMP = Shader.TileMode.CLAMP

private fun strokePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
}

private fun Float.unit(): Float = if (isFinite()) coerceIn(0f, 1f) else 0f
private fun fraction(value: Float): Float = value - floor(value)

private fun sampleLyraBand(bands: FloatArray, position: Float): Float {
    if (bands.isEmpty()) return 0f
    val x = position.unit() * bands.lastIndex
    val lo = x.toInt()
    val a = bands[lo].unit()
    val b = bands[min(lo + 1, bands.lastIndex)].unit()
    return a + (b - a) * (x - lo)
}

/** Fixed per-instance seeds: resize and redraw don't reshuffle the composition. */
private class ClassicLyraSeeds(count: Int, seed: Int) {
    private val random = Random(seed)
    val x = FloatArray(count) { random.nextFloat() }
    val y = FloatArray(count) { random.nextFloat() }
    val size = FloatArray(count) { random.nextFloat() }
    val phase = FloatArray(count) { random.nextFloat() * TAU }
    val speed = FloatArray(count) { random.nextFloat() }
}

private fun glowPaint(color: Int) = Paint().apply {
    shader = RadialGradient(0f, 0f, 1f,
        intArrayOf(color, withAlpha(color, 134), withAlpha(color, 38), withAlpha(color, 0)),
        floatArrayOf(0f, .18f, .55f, 1f), CLAMP)
}

private fun Canvas.glow(paint: Paint, x: Float, y: Float, rx: Float, ry: Float, opacity: Float) {
    val state = save()
    translate(x, y)
    scale(rx, ry)
    paint.alpha = opacity.toInt().coerceIn(0, 255)
    drawRect(-1f, -1f, 1f, 1f, paint)
    restoreToCount(state)
}

internal abstract class LyraClassicRenderer : SpectrumRenderer {
    protected var w = 0f
        private set
    protected var h = 0f
        private set
    protected var side = 0f
        private set
    protected var compact = false
        private set

    protected var reactive = false
        private set
    protected var t = 0f
        private set
    protected var bass = 0f
        private set
    protected var level = 0f
        private set
    protected var hit = 0f
        private set

    protected var beat = 0f
        private set
    protected var phrase = 0f
        private set
    protected var openStage = false
        private set
    protected var foot = 0f
        private set
    protected var mid = 0f
        private set
    protected var high = 0f
        private set

    private var previewTime = -1f
    private var lastAnimMs = 0L
    private var wasReactive = false
    private var motionMs = 0.0

    final override fun warmUp(frame: SpectrumFrame) {
        previewTime = frame.animMs / 1_000f
    }

    final override fun onSizeChanged(frame: SpectrumFrame) {
        if (frame.width <= 0f || frame.height <= 0f) return
        w = frame.width
        h = frame.height
        side = min(w, h)
        compact = side < frame.dp(112f)
        previewTime = -1f
        motionMs = 0.0
        wasReactive = false
        resize()
    }

    final override fun draw(canvas: Canvas, frame: SpectrumFrame) {
        if (frame.width <= 0f || frame.height <= 0f) return
        if (frame.width != w || frame.height != h) onSizeChanged(frame)
        reactive = frame.playing && frame.hasSignal
        // The analyzer supplies a synthetic idle curve; never consume it as audio. The host's
        // clock can still advance while settling on pause, so integrate only during valid playback.
        bass = if (reactive) frame.bass.unit() else 0f
        level = if (reactive) (frame.level * 1.85f).unit() else 0f
        hit = if (reactive) frame.audioPulse.unit() else 0f
        beat = if (reactive) frame.beatEnv.unit() else 0f
        phrase = if (reactive) frame.pulseEnv.unit() else 0f
        openStage = frame.spectrumOnly || previewTime >= 0f
        foot = if (frame.lyricsBottom > 0f) frame.lyricsBottom.coerceIn(.55f * h, .78f * h) else .72f * h
        mid = 0f
        high = 0f
        if (reactive) {
            // Maxima over the whole ranges also pick up a narrow sustained note.
            val values = frame.displayBands.takeUnless { it.isEmpty() } ?: frame.bands
            for (i in values.indices) {
                val value = values[i].unit()
                when {
                    i < values.size * .17f -> bass = max(bass, value)
                    i < values.size * .63f -> mid = max(mid, value)
                    else -> high = max(high, value)
                }
            }
            if (wasReactive) {
                val rate = (.65f + .56f * mid + .74f * level + .92f * hit) *
                    ((level + max(bass, max(mid, high))) * 9f).unit()
                motionMs += (frame.animMs - lastAnimMs).coerceIn(0L, 100L) * rate.toDouble()
            }
        }
        lastAnimMs = frame.animMs
        wasReactive = reactive
        t = if (previewTime >= 0f) previewTime else (motionMs * .001).toFloat()
        render(canvas, frame)
    }

    protected fun band(frame: SpectrumFrame, position: Float): Float = if (reactive) {
        sampleLyraBand(frame.displayBands.takeUnless { it.isEmpty() } ?: frame.bands, position)
    } else 0f

    protected fun peak(frame: SpectrumFrame, position: Float): Float = if (reactive) {
        sampleLyraBand(frame.displayPeaks.takeUnless { it.isEmpty() } ?: frame.peaks, position)
    } else 0f

    /** Attenuate moving highlights that overlap the active line without clipping them at its edge. */
    protected fun lyricOpacity(frame: SpectrumFrame, y: Float): Float {
        if (openStage) return 1f
        val gap = if (frame.anchorVisible) max(frame.anchorTop - y, y - frame.anchorBottom)
            else abs(y - h * .425f) - h * .052f
        return .17f + .83f * (gap / (side * .12f)).unit()
    }

    protected abstract fun resize()
    protected abstract fun render(canvas: Canvas, frame: SpectrumFrame)
}

/** Opposing schools of copper and jade sparks crossing a luminous tidal current. */
internal class LyraDynamicRenderer : LyraClassicRenderer() {
    private val seeds = ClassicLyraSeeds(224, 318)
    private val colors = intArrayOf(0xFFFF7868.toInt(), 0xFFE8C56A.toInt(), 0xFF42D6C6.toInt())
    private val halos = Array(colors.size) { glowPaint(colors[it]) }
    private val backdrop = Paint()
    private val dust = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dash = strokePaint()
    private val spine = Path()
    private val crest = FloatArray(97)

    override fun resize() {
        backdrop.shader = LinearGradient(0f, 0f, w * .38f, h,
            intArrayOf(0xFF13212A.toInt(), 0xFF060D15.toInt(), 0xFF082628.toInt()),
            floatArrayOf(0f, .46f, 1f), CLAMP)
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        canvas.drawRect(0f, 0f, w, h, backdrop)
        val u = max(.65f, side * .0021f)
        val steps = if (compact) 36 else spectrumCount(frame.detail, crest.lastIndex, 64, 48)
        val strands = spectrumCount(frame.detail, 2, 1, 0)
        val haloStride = spectrumCount(frame.detail, 1, 2, 4)
        val cy = if (openStage) h * .485f else foot - .059f * h
        val sweep = if (openStage) h * .185f else h * .063f
        val reach = (.67f + .43f * mid + .27f * bass + .13f * hit)
        canvas.glow(halos[0], w * .96f, h * .29f, side * .47f, h * .31f, 57f + 45f * mid)
        canvas.glow(halos[2], w * .02f, h * .48f, side * .43f, h * .4f, 56f + 50f * bass)
        for (k in colors.indices) {
            val phase = t * (if (k == 0) .89f else -.76f) + k * 2.05f
            val drive = when (k) { 0 -> mid; 1 -> high; else -> bass }
            val color = colors[k]
            val height = sweep * (if (k == 1) .65f else 1f) * reach
            for (i in 0..steps) {
                val x = i.toFloat() / steps
                val edge = abs(2f * x - 1f)
                val tilt = if (openStage) 0f else h * edge * edge * edge * (.16f + .08f * drive)
                val note = band(frame, if (k == 0) 1f - x else x)
                val wave = sin(x * 5.75f + phase) + .29f * cos(x * 10.3f + phase * 1.4f)
                crest[i] = cy - tilt + height * wave - side * .066f * note
            }
            for (i in 0..4 step haloStride) {
                val f = i * .25f
                canvas.glow(halos[k], w * f, crest[steps * i / 4], w * .28f, side * .146f,
                    (41f + 48f * drive + 22f * hit) * (if (k == 1) .61f else 1f))
            }
            for (j in -strands..strands) {
                spine.rewind()
                for (i in 0..steps) {
                    val x = i.toFloat() / steps
                    val y = crest[i] + side * j * (.014f + .021f * level) *
                        sin(x * 9f - phase * 1.17f + j * .43f)
                    if (i == 0) spine.moveTo(0f, y) else spine.lineTo(x * w, y)
                }
                dash.strokeWidth = u * (if (j == 0) 1.28f else .6f)
                dash.color = withAlpha(color, if (j == 0) (119 + 69 * drive).toInt() else 58)
                canvas.drawPath(spine, dash)
            }

            // Tangent-aligned sparks pass through the same measured spectrum as the filaments.
            val count = if (compact) 72 else spectrumCount(frame.detail, seeds.x.size, 128, 64)
            for (i in k until count step 3) {
                val speed = (.048f + .063f * seeds.speed[i]) * (if (k == 0) -1f else 1f)
                val f = fraction(seeds.x[i] + t * speed)
                val s = f * steps
                val index = min(s.toInt(), steps - 1)
                val slope = crest[index + 1] - crest[index]
                val x = w * f
                val distance = seeds.y[i] * 2f - 1f
                val spread = (.058f + .055f * drive + .038f * hit) * distance * distance * distance
                val y = crest[index] + slope * (s - index) + side * spread +
                    side * .013f * cos(seeds.phase[i] + phase * 2f)
                val glint = max(0f, 1f - abs(frame.waveX - x) / (w * .16f)) * phrase
                val r = u * (.44f + 1.51f * seeds.size[i] + .99f * glint + .56f * hit)
                val alpha = (153f + 86f * seeds.size[i] + 64f * drive) * lyricOpacity(frame, y)
                if (i % 5 == 0) {
                    if (frame.detail > 0) canvas.glow(halos[k], x, y, r * 6f, r * 6f, alpha * .82f)
                    dust.color = withAlpha(0xFFFFF7E3.toInt(), alpha.toInt())
                } else {
                    dust.color = withAlpha(color, alpha.toInt())
                }
                if (i % 4 == 0) {
                    val dx = r * (1.6f + 2f * beat)
                    dash.strokeWidth = r * .93f
                    dash.color = dust.color
                    canvas.drawLine(x, y, x + dx, y + dx * slope * steps / w, dash)
                } else {
                    canvas.drawCircle(x, y, r, dust)
                }
            }
        }
    }
}

/** LyraFlow Pop: candy-colored spotlights, an amber eight-point star and disco confetti. */
internal class LyraPopRenderer : LyraClassicRenderer() {
    private val seeds = ClassicLyraSeeds(48, 267)
    private val colors = intArrayOf(0xFFFF78AA.toInt(), 0xFFFFD568.toInt(), 0xFF65E6DB.toInt(),
        0xFFFF9E6B.toInt(), 0xFFC993FC.toInt(), 0xFFFFE9D3.toInt())
    private val backdrop = Paint()
    private val wash = Paint()
    private val lamp = Array(3) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val cone = Path().apply { moveTo(0f, 0f); lineTo(-1f, 1f); lineTo(1f, 1f); close() }
    private val star = Path()
    private val facets = Array(16) { Path() }
    private val halo = glowPaint(colors[0])
    private val center = glowPaint(0xFFFFF3C7.toInt())
    private val lamps = Array(3) { glowPaint(colors[it]) }
    private val line = strokePaint()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rayX = FloatArray(48) { cos(TAU * (it / 48f - .25f)) }
    private val rayY = FloatArray(48) { sin(TAU * (it / 48f - .25f)) }

    override fun resize() {
        star.rewind()
        for (i in facets.indices) {
            val a = TAU * (i / 16f - .25f)
            val b = a + TAU / 16f
            val r = if (i % 2 == 0) 1f else .53f
            val r2 = if (i % 2 == 0) .53f else 1f
            val x = cos(a) * r
            val y = sin(a) * r
            if (i == 0) star.moveTo(x, y) else star.lineTo(x, y)
            facets[i].apply {
                rewind()
                moveTo(0f, 0f)
                lineTo(x, y)
                lineTo(cos(b) * r2, sin(b) * r2)
                close()
            }
        }
        star.close()
        backdrop.shader = LinearGradient(0f, 0f, w, h,
            intArrayOf(0xFF100C22.toInt(), 0xFF271133.toInt(), 0xFF081A2C.toInt()), null, CLAMP)
        wash.shader = RadialGradient(w * .50f, h * .87f, side * .78f, 0x5658D1D7, 0x0058D1D7, CLAMP)
        for (i in lamp.indices) {
            lamp[i].shader = LinearGradient(0f, 0f, 0f, 1f,
                intArrayOf(withAlpha(colors[i], 120), withAlpha(colors[i], 37), withAlpha(colors[i], 0)),
                floatArrayOf(0f, .43f, 1f), CLAMP)
        }
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        canvas.drawRect(0f, 0f, w, h, backdrop)
        if (frame.detail > 0) canvas.drawRect(0f, max(0f, h * .87f - side * .78f), w, h, wash)
        val u = max(.8f, side * .0022f)
        val drive = (.48f * bass + .34f * beat + .32f * mid + .19f * level).unit()
        val cx = w * .5f
        val cy = if (openStage) h * .44f else foot - h * .101f
        val radius = min(w * .31f, h * (if (openStage) .212f else .084f)) *
            (.9f + .26f * drive + .09f * hit + .052f * sin(t * 2.5f))
        for (i in lamp.indices) {
            val x = cx + (i - 1) * w * .305f
            val pivot = canvas.save()
            canvas.translate(x, h * .165f)
            canvas.rotate((i - 1) * min(24f, 21f * w / h) +
                sin(t * .88f + i * 1.8f) * (6f + mid * 10f))
            canvas.scale(w * (.14f + .052f * mid), h * .64f)
            lamp[i].alpha = (147f + 67f * drive + 40f * hit).toInt()
            canvas.drawPath(cone, lamp[i])
            canvas.restoreToCount(pivot)
            if (frame.detail > 0) canvas.glow(lamps[i], x, h * .165f, w * .134f, u * 24f, 161f + 72f * drive)
            canvas.glow(center, x, h * .165f, w * .043f, u * 4f, 233f)
        }
        for (i in 0 until if (compact) 14 else spectrumCount(frame.detail, seeds.x.size, 28, 12)) {
            val p = t * (.44f + seeds.speed[i] * .42f) + seeds.phase[i]
            val x = w * seeds.x[i] + sin(p) * u * 8f
            val y = h * (.18f + .61f * seeds.y[i]) + cos(p * .8f) * u * 8f
            fill.color = withAlpha(colors[i % colors.size],
                ((64f + 70f * seeds.size[i] + 66f * high) * lyricOpacity(frame, y)).toInt())
            canvas.drawCircle(x, y, u * (.63f + 1.18f * seeds.size[i]), fill)
        }
        canvas.glow(halo, cx, cy, radius * 2.9f, radius * 1.77f, 128f + 86f * drive)
        for (i in 0..frame.detail) {
            val wave = fraction(t * .37f + i / 3f)
            line.strokeWidth = u * (.6f + .72f * wave)
            line.color = withAlpha(colors[i], ((1f - wave) * (112f + 77f * drive)).toInt())
            val r = radius * (1.04f + .72f * wave)
            canvas.drawOval(cx - r, cy - r * .73f, cx + r, cy + r * .73f, line)
        }
        // The beams extend sideways when the lyric list occupies the upper half.
        for (i in rayX.indices step if (compact) 2 else spectrumCount(frame.detail, 1, 2, 3)) {
            val f = i.toFloat() / rayX.lastIndex
            val value = band(frame, f)
            val fan = if (openStage) 1f else 1f + 1.31f * abs(rayX[i])
            val start = radius * (1.08f + .07f * sin(7f * TAU * f - t * 2f))
            val end = start + radius * (.15f + .50f * value + .27f * drive + .24f * hit)
            val vertical = if (!openStage && rayY[i] > 0f) .47f else 1f
            val y = cy + rayY[i] * end * vertical
            line.strokeWidth = u * (1.24f + 2.28f * value)
            line.color = withAlpha(colors[i / 8], ((137f + 88f * value + 33f * beat) * lyricOpacity(frame, y)).toInt())
            canvas.drawLine(cx + rayX[i] * start * fan, cy + rayY[i] * start * vertical, cx + rayX[i] * end * fan, y, line)
        }
        var state = canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(12f * sin(.77f * t) + phrase * 6f)
        canvas.scale(radius, radius)
        for (i in facets.indices) {
            val gleam = .5f + .5f * sin(t * 2.6f + i * .79f)
            val hue = if (i % 2 == 0) colors[1] else colors[3]
            fill.color = withAlpha(hue, (74f + gleam * 123f + 45f * drive).toInt())
            canvas.drawPath(facets[i], fill)
        }
        line.strokeWidth = 1.05f * u / radius
        line.color = colors[5]
        canvas.drawPath(star, line)
        canvas.scale(.71f, .71f)
        line.color = colors[1]
        canvas.drawPath(star, line)
        canvas.restoreToCount(state)
        canvas.glow(center, cx, cy, radius * .75f, radius * .75f, 218f + 35f * hit)
        canvas.glow(center, cx, cy, radius * (1.38f + .78f * phrase), u * 3.7f, 211f)

        val count = if (compact) 12 else spectrumCount(frame.detail, 32, 18, 8)
        val burst = max(hit, (drive - .43f).coerceAtLeast(0f) * 1.3f)
        for (i in 0 until count) {
            val a = seeds.phase[i] + t * (if (i % 2 == 0) -.22f else .23f)
            val distance = radius * (1.25f + .7f * seeds.x[i] + .35f * burst)
            val x = cx + cos(a) * distance * (if (openStage) 1f else 1.48f)
            val y = cy + sin(a) * distance * (if (openStage) 1f else .69f)
            val s = u * (1.1f + seeds.size[i] * 1.55f + high * 1.4f)
            fill.color = withAlpha(colors[i % colors.size],
                ((142f + 65f * burst + 43f * high) * lyricOpacity(frame, y)).toInt())
            state = canvas.save()
            canvas.rotate(38f + sin(a + t) * 50f, x, y)
            canvas.drawRect(x - s, y - s * .45f, x + s, y + s * .45f, fill)
            canvas.restoreToCount(state)
        }
    }
}

/** LyraFlow Punk Rock: diagonal black ribs, RGB scanlines and a hard-edged rainbow EQ. */
internal class LyraRockRenderer : LyraClassicRenderer() {
    private val colors = intArrayOf(0xFFFF30C9.toInt(), 0xFFFF456F.toInt(), 0xFFFF8736.toInt(),
        0xFFF6F65B.toInt(), 0xFF6AF76C.toInt(), 0xFF33E6ED.toInt(), 0xFF5679FE.toInt(), 0xFFBA57FA.toInt())
    private val backdrop = Paint()
    private val magenta = Paint()
    private val cyan = Paint()
    private val ribs = Path()
    private val scanlines = Path()
    private val lines = Paint()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = Path()
    private val neon = Array(colors.size) { glowPaint(colors[it]) }
    private val rail = strokePaint()
    private val markers = FloatArray(8) { (it * 31 % 57 + 12) / 82f }

    override fun resize() {
        backdrop.shader = LinearGradient(0f, 0f, w * .65f, h,
            intArrayOf(0xFF080910.toInt(), 0xFF160C18.toInt(), 0xFF0A090E.toInt()), null, CLAMP)
        magenta.shader = RadialGradient(w * .16f, h * .73f, side * .72f, 0x73FF239E, 0x00FF239E, CLAMP)
        cyan.shader = RadialGradient(w * .83f, h * .23f, side * .70f, 0x5931DAEA, 0x0031DAEA, CLAMP)
        rail.shader = LinearGradient(0f, 0f, w, 0f, colors, null, CLAMP)
        lines.style = Paint.Style.STROKE
        ribs.rewind()
        var x = -h
        val stripe = max(side * .093f, (w + h) / 57f)
        while (x < w) {
            ribs.moveTo(x, 0f)
            ribs.lineTo(x + h, h)
            x += stripe
        }
        scanlines.rewind()
        var y = 0f
        val step = max(if (compact) 3f else side * .008f, h / 165f)
        while (y < h) {
            scanlines.moveTo(0f, y)
            scanlines.lineTo(w, y)
            y += step
        }
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        canvas.drawRect(0f, 0f, w, h, backdrop)
        magenta.alpha = (113f + 96f * bass + 42f * hit).toInt()
        cyan.alpha = (102f + 67f * high + 54f * mid).toInt()
        canvas.drawRect(0f, max(0f, h * .73f - side * .72f), w * .88f, h, magenta)
        canvas.drawRect(w * .13f, 0f, w, min(h, h * .23f + side * .70f), cyan)
        lines.color = 0x6707090C
        lines.strokeWidth = max(1f, side * .023f)
        canvas.drawPath(ribs, lines)
        lines.color = 0x1833E6ED
        lines.strokeWidth = max(1f, side * .0009f)
        if (frame.detail > 0) canvas.drawPath(scanlines, lines)

        val baseY = if (openStage) h * .465f else foot - .055f * h
        val count = if (compact) 32 else spectrumCount(frame.detail, 64, 48, 32)
        val step = w / count
        val markHeight = max(1f, side * .00185f)
        val span = h * (if (openStage) .29f else .127f)
        val drive = (.49f * mid + .28f * level + .37f * beat).unit()
        // A slanted, broken rail doubles as the reflection plane of the live EQ.
        val state = canvas.save()
        canvas.translate(0f, baseY + h * .026f)
        canvas.skew(-.23f, -.052f * h / w)
        for (i in colors.indices step if (frame.detail == 0) 2 else 1) {
            val local = band(frame, (i + .5f) / colors.size)
            canvas.glow(neon[i], (i + .5f) * w / colors.size, 0f, w * .19f,
                span * (.75f + local + drive * .46f), 97f + 84f * local + 42f * hit)
        }
        arc.rewind()
        for (i in 0 until count) {
            val f = i / (count - 1f)
            val frequency = abs(2f * f - 1f)
            val value = band(frame, frequency)
            val reach = max(value, peak(frame, frequency))
            val x = i * step + step * .13f
            val end = x + step * .71f
            val edge = if (openStage) 1f else .78f + .81f * frequency * frequency
            val ripple = (.5f + .5f * sin(21f * f - t * 3f)) * (.5f + .5f * cos(51f * f + t * 4f))
            val height = span * edge * (.043f + value * .73f + ripple * (.08f + drive * .52f) +
                .16f * hit + .13f * bass * (1f - frequency))
            val color = colors[i * colors.size / count]
            val opacity = (128f + 104f * value + 47f * drive)
            ink.color = withAlpha(color, opacity.toInt())
            canvas.drawRect(x, -height, end, -markHeight, ink)
            ink.color = withAlpha(color, (opacity * .54f).toInt())
            canvas.drawRect(x, markHeight, end, height * .62f, ink)
            ink.color = withAlpha(0xFFFFF4EB.toInt(), (153f + hit * 91f).toInt())
            canvas.drawRect(x, -height, end, -height + markHeight, ink)
            ink.color = withAlpha(color, 224)
            val peakY = -height - markHeight * 3f - span * edge * (reach - value) * .73f
            canvas.drawRect(x, peakY, end, peakY + markHeight, ink)
            val y = (value + hit * .37f + .09f) * span * .23f * sin(155f * f + t * 7f)
            if (i == 0) arc.moveTo(x, y) else arc.lineTo(x, y)
        }
        rail.alpha = 123
        rail.strokeWidth = markHeight * 5f
        canvas.drawPath(arc, rail)
        lines.color = 0xEAFFFCF0.toInt()
        lines.strokeWidth = markHeight
        canvas.drawPath(arc, lines)
        canvas.restoreToCount(state)

        val scanY = h * (.17f + .60f * fraction(t * .19f + .26f))
        val offset = max(1f, side * .004f)
        val focus = lyricOpacity(frame, scanY)
        ink.color = withAlpha(colors[0], ((48f + 35f * bass) * focus).toInt())
        canvas.drawRect(0f, scanY, w, scanY + markHeight, ink)
        ink.color = withAlpha(colors[5], ((35f + 27f * level) * focus).toInt())
        canvas.drawRect(w * .07f, scanY + offset, w * .93f, scanY + offset + markHeight, ink)

        // Local chromatic offsets instead of the browser's randomized full-screen strobe.
        val glitch = max(max(hit, phrase * .58f), high * .65f)
        val fragment = w * (.074f + glitch * .095f)
        for (i in 0 until spectrumCount(frame.detail, markers.size, 6, 4)) {
            val phase = t * (.62f + .16f * (i % 3)) + i * 1.91f
            val swell = .4f + .6f * abs(sin(phase))
            val y = h * markers[i] + offset * cos(phase) * (1f + 4f * glitch)
            val x = if (i % 2 == 0) w * .025f else w * .975f - fragment * swell
            val end = x + fragment * swell
            ink.color = withAlpha(colors[if (i % 2 == 0) 5 else 0], (82f + 121f * glitch).toInt())
            canvas.drawRect(x, y, end, y + markHeight, ink)
            ink.color = withAlpha(colors[if (i % 2 == 0) 0 else 5], (59f + 90f * glitch).toInt())
            canvas.drawRect(x + offset, y + offset, end - offset, y + offset + markHeight * .70f, ink)
        }
    }
}

/** A cached asymmetric brush silhouette, lifted a little by real frequency bands. */
private class LyraInkRidge(
    private val summitCount: Int,
    private val base: Float,
    private val depth: Float,
    private val seed: Int,
    private val top: Int,
    private val bottom: Int,
    edge: Int,
) {
    private val outline = Path()
    private val body = Path()
    private val brush = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = strokePaint().apply { color = edge }
    private val texture = strokePaint().apply { color = 0x4AD3C297 }
    private val ridge = FloatArray(85)
    private var steps = 0
    private var w = 0f
    private var h = 0f
    private var cachedIdle = false

    fun resize(width: Float, height: Float, side: Float, compact: Boolean) {
        w = width
        h = height
        steps = if (compact) 28 else ridge.lastIndex
        val seeds = ClassicLyraSeeds(summitCount, seed)
        for (i in 0..steps) {
            val x = i / steps.toFloat()
            var envelope = .15f
            for (j in 0 until summitCount) {
                val center = (j + .23f + seeds.x[j] * .54f) / summitCount
                val d = (x - center) * summitCount / (.68f + .48f * seeds.y[j])
                if (abs(d) >= 1f) continue
                val power = if (d < 0f) .72f + .32f * seeds.speed[j] else 1.14f + .38f * seeds.y[j]
                envelope = max(envelope, .17f + (1f - abs(d)).pow(power) * (.49f + .39f * seeds.size[j]))
            }
            ridge[i] = h * (base - depth * (envelope + .019f * sin(x * 83f + seed)))
        }
        fill.shader = LinearGradient(0f, h * (base - depth), 0f, h, top, bottom, CLAMP)
        line.strokeWidth = max(.8f, side * .0015f)
        texture.strokeWidth = max(.7f, side * .001f)
        cachedIdle = false
    }

    fun draw(canvas: Canvas, bands: FloatArray?, lift: Float) {
        if (bands != null || !cachedIdle) {
            outline.rewind()
            brush.rewind()
            for (i in 0..steps) {
                val f = i / steps.toFloat()
                val x = w * f
                val y = ridge[i] - (if (bands != null) sampleLyraBand(bands, f * .87f) * lift else 0f)
                if (i == 0) outline.moveTo(x, y) else outline.lineTo(x, y)
                if (i % 5 == 3) {
                    val tail = h * depth * (.22f + .09f * (i % 4))
                    brush.moveTo(x, y + line.strokeWidth * 2.5f)
                    brush.quadTo(x - w * .012f, y + tail * .65f, x + w * .003f, y + tail)
                }
            }
            body.set(outline)
            body.lineTo(w, h)
            body.lineTo(0f, h)
            body.close()
            cachedIdle = bands == null
        }
        canvas.drawPath(body, fill)
        canvas.drawPath(outline, line)
        canvas.drawPath(brush, texture)
    }
}

/** LyraFlow GuFeng: a cinnabar sun over ink mountains, gold cloud scrolls and petals. */
internal class LyraGufengRenderer : LyraClassicRenderer() {
    private val gold = 0xFFDAB669.toInt()
    private val red = 0xFFFF8064.toInt()
    private val seeds = ClassicLyraSeeds(24, 92)
    private val ridges = arrayOf(
        LyraInkRidge(4, .75f, .218f, 114, 0xC0738A71.toInt(), 0xE51A2B25.toInt(), 0x73D2CCAC),
        LyraInkRidge(5, .88f, .245f, 521, 0xE64C685A.toInt(), 0xF1112924.toInt(), 0x75C6AE7C),
        LyraInkRidge(6, 1.035f, .275f, 893, 0xEE294B3C.toInt(), 0xFF061412.toInt(), 0x79D3AB68),
    )
    private val paper = Paint()
    private val warmth = glowPaint(0xFFFF925D.toInt())
    private val goldMist = glowPaint(0xFFFFD98C.toInt())
    private val petal = Path().apply {
        moveTo(-1f, 0f)
        cubicTo(-.48f, -.61f, .53f, -.75f, 1f, -.08f)
        cubicTo(.64f, .68f, -.56f, .52f, -1f, 0f)
        close()
    }
    private val mist = Paint()
    private val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 1f,
            intArrayOf(0xFFFFAC69.toInt(), 0xFFFF6045.toInt(), 0x93F3AB5F.toInt(), 0x00D69E54),
            floatArrayOf(0f, .65f, .69f, 1f), CLAMP)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = strokePaint()
    private val border = Path()
    private val silk = Path()
    private val grain = Path()
    private val cloud = Path().apply {
        moveTo(-72f, 4f)
        cubicTo(-58f, 4f, -58f, -10f, -43f, -10f)
        cubicTo(-34f, -10f, -29f, -2f, -34f, 5f)
        cubicTo(-18f, 7f, -17f, -19f, 2f, -19f)
        cubicTo(18f, -19f, 24f, -7f, 18f, 2f)
        cubicTo(31f, -4f, 48f, 0f, 47f, 12f)
        cubicTo(46f, 20f, 36f, 23f, 29f, 17f)
        cubicTo(20f, 9f, 31f, 3f, 39f, 8f)
        moveTo(-54f, 14f)
        cubicTo(-32f, 14f, -22f, 9f, -9f, 4f)
        cubicTo(7f, -2f, 18f, 9f, 10f, 16f)
        cubicTo(3f, 22f, -6f, 16f, 0f, 11f)
    }
    private val bird = Path().apply {
        moveTo(0f, 2f)
        quadTo(-11f, -11f, -23f, -3f)
        quadTo(-12f, -2f, 0f, 5f)
        quadTo(12f, -2f, 24f, -6f)
        quadTo(13f, -8f, 0f, 2f)
    }

    override fun resize() {
        paper.shader = LinearGradient(w * .68f, 0f, w * .26f, h,
            intArrayOf(0xFF132422.toInt(), 0xFF253734.toInt(), 0xFF101713.toInt()),
            floatArrayOf(0f, .31f, 1f), CLAMP)
        mist.shader = LinearGradient(0f, -1f, 0f, 1f,
            intArrayOf(0x00E0D5B5, 0x72E0D5B5, 0x00E0D5B5), floatArrayOf(0f, .5f, 1f), CLAMP)
        val inset = max(1.5f, side * .021f)
        border.rewind()
        border.addRect(inset, inset, w - inset, h - inset, Path.Direction.CW)
        val corner = min(w, h) * .07f
        for (i in 0..3) {
            val x = if (i % 2 == 0) inset else w - inset
            val y = if (i < 2) inset else h - inset
            val dx = if (i % 2 == 0) 1f else -1f
            val dy = if (i < 2) 1f else -1f
            border.moveTo(x + dx * inset * .42f, y + dy * corner)
            border.lineTo(x + dx * inset * .42f, y + dy * inset * .42f)
            border.lineTo(x + dx * corner, y + dy * inset * .42f)
        }
        grain.rewind()
        for (i in 0 until 24) {
            grain.addCircle(w * seeds.x[i], h * seeds.y[i], max(.45f, side * .001f), Path.Direction.CW)
        }
        for (ridge in ridges) ridge.resize(w, h, side, compact)
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        canvas.drawRect(0f, 0f, w, h, paper)
        fill.color = 0x21E5D5A8
        canvas.drawPath(grain, fill)

        val drive = (.43f * bass + .42f * mid + .24f * beat).unit()
        val sunX = w * (if (openStage) .64f else .794f)
        val sunY = h * (if (openStage) .345f else .265f)
        val r = side * (if (openStage) .209f else .134f) * (1f + .14f * drive + .043f * hit)
        canvas.glow(warmth, sunX, sunY, r * 2.31f, r * 2.04f, 83f + 76f * drive)
        var state = canvas.save()
        canvas.translate(sunX, sunY)
        canvas.scale(r, r)
        sun.alpha = (212f + 40f * drive).toInt()
        canvas.drawCircle(0f, 0f, 1f, sun)
        canvas.restoreToCount(state)
        line.color = withAlpha(gold, (154f + 75f * drive).toInt())
        line.strokeWidth = max(.85f, side * .00125f)
        canvas.drawCircle(sunX, sunY, r * .74f, line)

        val drift = side * .036f * sin(t * .47f)
        // The thin aureole undulates with the song. A lyric change sends one ring outwards.
        silk.rewind()
        for (i in 0..64 step spectrumCount(frame.detail, 1, 2, 4)) {
            val a = TAU * i / 64f
            val value = band(frame, abs(i - 32) / 32f)
            val ring = r * (.81f + .23f * value + .039f * sin(a * 5f + t * 1.89f) + .04f * hit)
            val x = sunX + ring * cos(a)
            val y = sunY + ring * sin(a)
            if (i == 0) silk.moveTo(x, y) else silk.lineTo(x, y)
        }
        line.color = withAlpha(0xFFFFDC92.toInt(), (119f + mid * 88f).toInt())
        canvas.drawPath(silk, line)
        if (phrase > 0f) {
            line.color = withAlpha(gold, (177f * phrase).toInt())
            canvas.drawCircle(sunX, sunY, r * (.74f + frame.pulseT * .63f), line)
        }
        canvas.glow(goldMist, sunX + drift, sunY + .34f * r, r * 1.7f, r * .059f, 164f)

        drawMotif(canvas, cloud, sunX - r * .54f + drift, sunY + r * .39f, side / 540f, 178 + (60f * mid).toInt())
        drawMotif(canvas, cloud, w * .20f - drift, h * .323f, side / 675f, 94)
        drawMotif(canvas, bird, w * .22f + drift, h * .235f, side / 600f, 175, sin(t * .86f) * 9f)
        drawMotif(canvas, bird, w * .29f + drift, h * .193f, side / 800f, 151, -sin(t * .93f) * 8f)
        if (!compact && frame.detail > 0) drawMotif(canvas, bird, w * .345f + drift, h * .252f, side / 930f, 117)

        val bands = if (reactive) frame.displayBands.takeUnless { it.isEmpty() } ?: frame.bands else null
        state = canvas.save()
        val horizon = if (openStage) .495f * h else foot - h * .132f
        canvas.translate(0f, horizon - .545f * h)
        canvas.scale(1f, (h - horizon + .545f * h) / h)
        ridges[0].draw(canvas, bands, h * (.026f + .031f * mid))
        if (frame.detail > 0) canvas.glow(goldMist, sunX, h * .624f, w * .47f, h * .089f, 98f + 51f * drive)
        ridges[1].draw(canvas, bands, h * (.041f + .024f * mid))
        val water = h * .71f + .19f * drift
        val lake = canvas.save()
        canvas.translate(0f, water)
        canvas.scale(1f, h * .079f)
        mist.alpha = (157f + 63f * mid + 32f * level).toInt()
        canvas.drawRect(0f, -1f, w, 1f, mist)
        canvas.restoreToCount(lake)

        // Short horizontal brush strokes catch the sun below the two distant ridges.
        val glints = if (compact) 13 else spectrumCount(frame.detail, 32, 20, 9)
        for (i in 0 until glints) {
            val f = i.toFloat() / glints
            val phase = i * 7.48f + t * 1.31f
            val x = sunX + w * (.069f * sin(phase) + .059f * cos(i * 2.4f))
            val y = water + h * (f - .52f) * .088f
            val length = w * (.009f + .03f * (1f + cos(phase * .7f)) + .061f * band(frame, f))
            line.color = withAlpha(0xFFFFDA8A.toInt(), (111f + 74f * cos(phase) + 51f * mid).toInt())
            line.strokeWidth = max(.72f, side * (.0015f + .0017f * hit))
            canvas.drawLine(x - length, y, x + length, y, line)
        }
        val steps = if (compact) 25 else spectrumCount(frame.detail, 72, 48, 28)
        for (j in 0..frame.detail) {
            silk.rewind()
            for (i in 0..steps) {
                val f = i / steps.toFloat()
                val x = w * f
                val angle = f * TAU + t * .82f + j * .75f
                val y = water + j * h * .013f - sin(angle) * side * (.016f + .032f * drive) -
                    h * (.026f + .026f * cos(angle * 2f)) * band(frame, f)
                if (i == 0) silk.moveTo(x, y) else silk.lineTo(x, y)
            }
            line.strokeWidth = max(.75f, side * (if (j == 0) .002f else .001f))
            line.color = withAlpha(0xFFFFDA8A.toInt(), (168f - 42f * j + 61f * high).toInt())
            canvas.drawPath(silk, line)
        }
        ridges[2].draw(canvas, bands, h * (.029f + .032f * bass))
        canvas.restoreToCount(state)

        val count = if (compact) 8 else spectrumCount(frame.detail, 21, 14, 7)
        val petalSize = max(1f, side * .0064f)
        for (i in 0 until count) {
            val p = seeds.phase[i] + t * (.29f + .26f * seeds.speed[i])
            val x = w * (.035f + seeds.x[i] * .93f) + side * .053f * sin(p)
            val y = h * (fraction(seeds.y[i] + t * (.022f + .029f * seeds.speed[i])) * 1.10f - .05f)
            val size = petalSize * (.64f + 1.31f * seeds.size[i] + .54f * high)
            fill.color = withAlpha(if (i % 4 == 0) gold else red,
                ((176f + 72f * high) * lyricOpacity(frame, y)).toInt())
            state = canvas.save()
            canvas.rotate(p * 57.296f, x, y)
            canvas.translate(x, y)
            canvas.scale(size, size * (.34f + .7f * abs(sin(p * 1.7f))))
            canvas.drawPath(petal, fill)
            canvas.restoreToCount(state)
        }
        line.strokeWidth = max(.75f, side * .0009f)
        line.color = withAlpha(gold, 112)
        canvas.drawPath(border, line)
    }

    private fun drawMotif(canvas: Canvas, path: Path, x: Float, y: Float, scale: Float, alpha: Int, angle: Float = 0f) {
        val state = canvas.save()
        canvas.translate(x, y)
        if (angle != 0f) canvas.rotate(angle)
        canvas.scale(scale, scale)
        line.strokeWidth = max(1.45f, .77f / scale)
        line.color = withAlpha(gold, alpha)
        canvas.drawPath(path, line)
        canvas.restoreToCount(state)
    }
}
