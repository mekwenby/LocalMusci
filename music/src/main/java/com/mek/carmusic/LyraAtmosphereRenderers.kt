package com.mek.carmusic

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

private const val TAU = 6.2831855f

private fun unit(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
private fun fraction(value: Float): Float = value - floor(value)
private fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t

private fun fillPaint() = Paint(Paint.ANTI_ALIAS_FLAG)
private fun linePaint() = fillPaint().apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
}

/** Seeded once per renderer, with no spawning, allocation or shared mutable data during draw. */
private class LyraSeeds(count: Int, seed: Int) {
    private val values = Random(seed).let { random -> FloatArray(count * 4) { random.nextFloat() } }
    fun x(i: Int) = values[i * 4]
    fun y(i: Int) = values[i * 4 + 1]
    fun phase(i: Int) = values[i * 4 + 2]
    fun size(i: Int) = values[i * 4 + 3]
}

private class LyraGlow(color: Int) {
    private val paint = fillPaint().apply {
        shader = RadialGradient(
            0f, 0f, 1f, intArrayOf(color, withAlpha(color, 56), withAlpha(color, 0)),
            floatArrayOf(0f, .35f, 1f), Shader.TileMode.CLAMP,
        )
    }

    fun draw(canvas: Canvas, x: Float, y: Float, radius: Float, alpha: Int) {
        paint.alpha = alpha
        val saved = canvas.save()
        canvas.translate(x, y)
        canvas.scale(radius, radius)
        canvas.drawCircle(0f, 0f, 1f, paint)
        canvas.restoreToCount(saved)
    }
}

/** Shared geometry and input handling. The stage still owns lyric/transport contrast and timing. */
private class LyraScene(
    private val colors: IntArray,
    private val glowColor: Int,
    private val glowX: Float,
    private val glowY: Float,
) {
    var w = 0f
        private set
    var h = 0f
        private set
    var size = 0f
        private set
    var line = 1f
        private set
    var mini = false
        private set
    var expanded = false
        private set
    var hit = 0f
        private set
    private var stageTop = 0f
    private var fullHeight = 0f
    private var dp = 0f
    private val background = Paint()
    private val haze = Paint()

    var time = 0f
        private set
    var live = false
        private set
    var level = 0f
        private set
    var bass = 0f
        private set
    var mid = 0f
        private set
    var high = 0f
        private set
    var beat = 0f
        private set
    var detail = 2
        private set
    private var clockMs = 0.0
    private var lastAnimMs = -1L
    private var previousLive = false
    private var bands = FloatArray(0)

    fun resize(frame: SpectrumFrame): Boolean {
        val width = frame.width
        val height = frame.height
        if (width <= 0f || height <= 0f || !width.isFinite() || !height.isFinite()) {
            w = 0f
            h = 0f
            return false
        }
        val density = frame.dp(1f).let { if (it.isFinite() && it > 0f) it else 1f }
        if (w == width && fullHeight == height && dp == density) return false
        w = width
        fullHeight = height
        h = height
        dp = density
        size = minOf(w, h)
        mini = size < dp * 125f
        line = if (mini) (size * .008f).coerceIn(.72f, 1.7f) else maxOf(1f, minOf(dp * 1.25f, size * .003f))
        background.shader = LinearGradient(0f, 0f, 0f, h, colors, null, Shader.TileMode.CLAMP)
        haze.shader = RadialGradient(
            w * glowX, h * glowY, maxOf(w, h) * .55f,
            glowColor, withAlpha(glowColor, 0), Shader.TileMode.CLAMP,
        )
        return true
    }

    inline fun draw(canvas: Canvas, frame: SpectrumFrame, body: () -> Unit) {
        if (w <= 0f || h <= 0f) return
        detail = frame.detail
        readFrame(frame)
        val saved = canvas.save()
        canvas.drawRect(0f, 0f, w, fullHeight, background)
        if (detail > 0) canvas.drawRect(0f, 0f, w, fullHeight, haze)
        canvas.translate(0f, stageTop)
        body()
        canvas.restoreToCount(saved)
    }

    private fun readFrame(frame: SpectrumFrame) {
        expanded = mini || frame.spectrumOnly
        stageTop = if (mini) 0f else fullHeight * .14f
        val controls = when {
            mini -> fullHeight
            frame.lyricsBottom > 0f -> frame.lyricsBottom.coerceIn(fullHeight * .46f, fullHeight * .90f)
            else -> fullHeight * .72f
        }
        h = controls - stageTop
        size = minOf(w, h)
        live = frame.playing && frame.hasSignal
        bands = if (frame.displayBands.isNotEmpty()) frame.displayBands else frame.bands
        level = if (live) unit(frame.level * 2.5f) else 0f
        bass = if (live) maxOf(unit(frame.bass), bandPeak(0, 6) * .75f) else 0f
        mid = .65f * bandPeak(1, 4) + .35f * bandPeak(2, 4)
        high = bandPeak(3, 4)
        beat = if (live) unit(frame.beatEnv) else 0f
        hit = if (live) unit(frame.audioPulse) else 0f

        // Integrate the speed so a decaying onset never reverses drifting objects.
        val now = frame.animMs
        val moving = live && maxOf(maxOf(level, bass, mid), maxOf(beat, high, hit)) > .002f
        if (moving && previousLive) {
            clockMs += (now - lastAnimMs).coerceIn(0L, 100L) * (.78 + .35 * beat + .63 * hit)
        }
        lastAnimMs = now
        previousLive = moving
        time = (clockMs * .001).toFloat()
    }

    fun bandPeak(group: Int, count: Int): Float {
        if (!live || bands.isEmpty()) return 0f
        val start = group * bands.size / count
        val end = maxOf(start + 1, (group + 1) * bands.size / count)
        var peak = 0f
        for (i in start until end) peak = maxOf(peak, unit(bands[i]))
        return peak
    }
}

/** A pair of heart constellations frame the words, merging into one in the solo view. */
internal class LyraEmoRenderer : SpectrumRenderer {
    private val scene = LyraScene(
        intArrayOf(0xff0d0918.toInt(), 0xff170c25.toInt(), 0xff220e32.toInt()),
        0x486b2a77, .24f, .73f,
    )
    private val seeds = LyraSeeds(108, 207)
    private val glow = LyraGlow(0xffed73ab.toInt())
    private val path = Path()
    private val outline = linePaint()
    private val point = linePaint()
    private val stars = FloatArray(216)
    private val nodes = FloatArray(96)
    private val dx = FloatArray(48)
    private val dy = FloatArray(48)

    init {
        for (i in dx.indices) {
            val a = i * TAU / dx.size
            val s = sin(a)
            dx[i] = s * s * s
            dy[i] = (-13f * cos(a) + 5f * cos(2f * a) + 2f * cos(3f * a) + cos(4f * a) - 2f) / 16f
        }
    }

    override fun onSizeChanged(frame: SpectrumFrame) {
        if (!scene.resize(frame)) return
        outline.shader = LinearGradient(
            0f, 0f, scene.w, 0f,
            intArrayOf(0xffe58bad.toInt(), 0xffffcad2.toInt(), 0xff977cde.toInt()),
            null, Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame) {
        scene.draw(canvas, frame) {
            val count = if (scene.mini) 36 else spectrumCount(scene.detail, 108, 64, 32)
            for (i in 0 until count) {
                stars[2 * i] = scene.w * seeds.x(i)
                stars[2 * i + 1] = scene.h * fraction(seeds.y(i) - scene.time * (.012f + seeds.size(i) * .024f))
            }
            point.color = withAlpha(0xffe8d8ff.toInt(), (72 + 92 * scene.high).toInt())
            point.strokeWidth = scene.line * 1.42f
            canvas.drawPoints(stars, 0, count * 2, point)
            if (scene.expanded) {
                heart(canvas, .5f, .45f, scene.size * .37f, 0f)
            } else {
                val radius = minOf(scene.w * .108f, scene.h * .214f)
                heart(canvas, .139f, .43f, radius, -11f)
                heart(canvas, .862f, .55f, radius * .79f, 13f)
            }
            trace(canvas, frame)
        }
    }

    private fun heart(canvas: Canvas, x: Float, y: Float, r: Float, tilt: Float) {
        val radius = r * (1f + scene.bass * .086f + scene.hit * .112f)
        val cx = x * scene.w
        val cy = y * scene.h + .034f * radius * sin(scene.time * 1.6f + tilt)
        glow.draw(canvas, cx, cy, radius * 1.59f, (66 + 105 * scene.beat + 50 * scene.hit).toInt())
        val saved = canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(tilt + 3f * sin(scene.time * .72f))
        path.rewind()
        for (i in dx.indices) {
            val energy = scene.bandPeak(i, dx.size)
            val distance = radius * (1f + .145f * energy)
            val px = dx[i] * distance
            val py = dy[i] * distance
            nodes[2 * i] = px
            nodes[2 * i + 1] = py
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        point.color = withAlpha(0xffef6998.toInt(), (46 + 45 * scene.level).toInt())
        point.strokeWidth = scene.line * 4.3f
        if (scene.detail > 0) canvas.drawPath(path, point)
        point.color = 0xfff6a1c8.toInt()
        point.strokeWidth = scene.line * .92f
        canvas.drawPath(path, point)
        point.color = 0xffffdee6.toInt()
        point.strokeWidth = scene.line * (1.84f + scene.high * 1.68f)
        canvas.drawPoints(nodes, point)
        val cursor = fraction(scene.time * .21f + .24f) * dx.size
        val i = cursor.toInt()
        val next = (i + 1) % dx.size
        val sx = lerp(nodes[i * 2], nodes[next * 2], cursor - i)
        val sy = lerp(nodes[i * 2 + 1], nodes[next * 2 + 1], cursor - i)
        glow.draw(canvas, sx, sy, scene.line * (11f + 8f * scene.hit), 255)
        point.strokeWidth = scene.line
        val ray = scene.line * (4f + 5f * scene.hit)
        canvas.drawLine(sx - ray, sy, sx + ray, sy, point)
        canvas.drawLine(sx, sy - ray, sx, sy + ray, point)
        canvas.restoreToCount(saved)
    }

    private fun trace(canvas: Canvas, frame: SpectrumFrame) {
        val count = if (scene.live) frame.sampleCount.coerceIn(0, frame.samples.size) else 0
        val segments = if (scene.mini) 80 else spectrumCount(scene.detail, 168, 120, 72)
        val baseline = scene.h * if (scene.expanded) .54f else .838f
        val height = scene.h * if (scene.expanded) .31f else .184f
        val strength = scene.hit * .52f + scene.bass * .48f + scene.mid * .32f
        path.rewind()
        for (i in 0..segments) {
            val p = i.toFloat() / segments
            val u = fraction(p * 2f + .12f)
            val qrs = maxOf(0f, 1f - 33f * abs(u - .50f)) - .52f * maxOf(0f, 1f - 31f * abs(u - .55f))
            val echo = .21f * maxOf(0f, 1f - 14f * abs(u - .66f))
            val sample = if (count > 0) frame.samples[((count - 1).toLong() * i / segments).toInt()] else 0f
            val pcm = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
            val y = baseline - height * ((qrs + echo) * strength + .19f * pcm)
            if (i == 0) path.moveTo(0f, y) else path.lineTo(p * scene.w, y)
        }
        outline.alpha = (26 + 49 * scene.beat).toInt()
        outline.strokeWidth = scene.line * 5f
        if (scene.detail > 0) canvas.drawPath(path, outline)
        outline.alpha = (113 + 95 * scene.mid + 47 * scene.hit).toInt()
        outline.strokeWidth = scene.line * 1.25f
        canvas.drawPath(path, outline)
    }
}

/** Moonlight, layers of swaying lupines and drifting gold fireflies. */
internal class LyraDreamRenderer : SpectrumRenderer {
    private val scene = LyraScene(
        intArrayOf(0xff0c0a1c.toInt(), 0xff271544.toInt(), 0xff170f2c.toInt()),
        0x638050a7, .70f, .53f,
    )
    private val seeds = LyraSeeds(144, 811)
    private val glow = LyraGlow(0xffffd58c.toInt())
    private val aura = LyraGlow(0xffa6c3ff.toInt())
    private val moon = fillPaint().apply {
        shader = RadialGradient(
            -.37f, -.4f, 1.42f,
            intArrayOf(0xfffffaf3.toInt(), 0xffd1daff.toInt(), 0xffaea0f2.toInt()),
            null, Shader.TileMode.CLAMP,
        )
    }
    private val stems = Path()
    private val petals = FloatArray(72 * 6 * 2)
    private val paint = fillPaint()
    private val stroke = linePaint()

    override fun onSizeChanged(frame: SpectrumFrame) {
        scene.resize(frame)
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame) {
        scene.draw(canvas, frame) {
            val mx = scene.w * if (scene.expanded) .55f else .833f
            val my = scene.h * if (scene.expanded) .30f else .23f
            val r = scene.size * if (scene.expanded) .168f else .098f
            if (scene.detail > 0) aura.draw(canvas, mx, my, r * 3.5f, (134 + scene.beat * 86).toInt())
            aura.draw(canvas, mx, my, r * 1.7f, 190)
            val saved = canvas.save()
            canvas.translate(mx, my)
            canvas.scale(r, r)
            canvas.drawCircle(0f, 0f, 1f, moon)
            // Low-contrast maria and an illuminated rim give depth to the lunar disc.
            paint.color = 0x228692d9
            for (i in 0 until spectrumCount(scene.detail, 18, 10, 5)) {
                val a = seeds.x(i) * TAU
                val t = seeds.y(i) * .73f
                canvas.drawCircle(cos(a) * t, sin(a) * t, .046f + seeds.size(i) * .17f, paint)
            }
            stroke.strokeWidth = .018f
            stroke.color = 0xfffff2ec.toInt()
            canvas.drawArc(-1f, -1f, 1f, 1f, 146f, 166f, false, stroke)
            canvas.restoreToCount(saved)
            meadow(canvas, 0)
            meadow(canvas, 1)
            fireflies(canvas)
        }
    }

    private fun meadow(canvas: Canvas, layer: Int) {
        val count = if (scene.mini) 24 else spectrumCount(scene.detail, 72, 48, 26)
        val cluster = spectrumCount(scene.detail, 6, 5, 3)
        val fieldHeight = scene.h * (if (layer == 0) 1.2f else .82f) * (if (scene.expanded) 1.18f else .87f)
        stems.rewind()
        var n = 0
        for (i in 0 until count) {
            val p = (i + seeds.x(i)) / count
            val edge = abs(p * 2f - 1f)
            val energy = scene.bandPeak(i, count)
            val sway = sin(p * 8f + scene.time * 1.22f + layer) + .26f * sin(16f * p - scene.time)
            val height = fieldHeight * (.08f + .074f * energy + .156f * seeds.size(i) + .15f * edge)
            val x = scene.w * p
            val tipX = x + sway * height * (.15f + .15f * scene.beat)
            val tipY = scene.h - height * (1f + scene.hit * .12f)
            stems.moveTo(x, scene.h * 1.09f)
            stems.quadTo(x, tipY + height * .48f, tipX, tipY)
            for (j in 0 until cluster) {
                val f = j / 25f
                val offset = (if (j % 2 == 0) -1f else 1f) * j * scene.line * .34f
                petals[n++] = lerp(tipX, x, f) + offset
                petals[n++] = tipY + height * f
            }
        }
        stroke.strokeWidth = scene.line * (1.14f + layer)
        stroke.color = if (layer == 0) 0x5c898bc0 else 0x938788db.toInt()
        canvas.drawPath(stems, stroke)
        stroke.color = if (layer == 0) 0xff8fb9ff.toInt() else 0xffd9b1ff.toInt()
        stroke.alpha = if (layer == 0) 83 else (140 + 99 * scene.mid).toInt()
        stroke.strokeWidth = scene.line * (2.65f + layer * .95f + scene.hit * .71f)
        canvas.drawPoints(petals, 0, n, stroke)
    }

    private fun fireflies(canvas: Canvas) {
        val count = if (scene.mini) 12 else spectrumCount(scene.detail, 27, 19, 11)
        for (i in 0 until count) {
            val phase = scene.time * (.46f + seeds.size(i) * .54f) + TAU * seeds.phase(i)
            val p = seeds.x(i)
            val x = scene.w * p + scene.size * .028f * sin(phase)
            val y = scene.h * (.06f + .87f * seeds.y(i)) + scene.size * .041f * cos(phase)
            val shimmer = .5f + .5f * sin(phase * 2f)
            val muted = !scene.expanded && p > .22f && p < .78f && y < scene.h * .68f
            val alpha = ((94 + 101 * shimmer + 60 * scene.high) * if (muted) .28f else 1f).toInt()
            val r = scene.line * (.62f + .92f * seeds.size(i) + .33f * scene.hit)
            if (i % (if (scene.detail == 0) 4 else 2) == 0) glow.draw(canvas, x, y, r * (6f + 4f * scene.hit), alpha)
            paint.color = withAlpha(0xffffedb5.toInt(), alpha)
            canvas.drawCircle(x, y, r, paint)
        }
    }
}

/** LyraFlow ocean: surface caustics and bioluminescent jellyfish suspended over the tide. */
internal class LyraOceanRenderer : SpectrumRenderer {
    private val scene = LyraScene(
        intArrayOf(0xff0a293e.toInt(), 0xff041222.toInt(), 0xff061d31.toInt()),
        0x51177d9d, .36f, .05f,
    )
    private val rays = Path()
    private val rayPaint = fillPaint()
    private val bubbleSeeds = LyraSeeds(15, 312)
    private val glow = LyraGlow(0xff42d6c1.toInt())
    private val bell = Path().apply {
        moveTo(-1f, .11f)
        cubicTo(-.93f, -.80f, -.45f, -1.10f, 0f, -1f)
        cubicTo(.45f, -1.10f, .93f, -.80f, 1f, .11f)
        cubicTo(.55f, .53f, -.55f, .53f, -1f, .11f)
        close()
    }
    private val bellHighlight = Path().apply {
        moveTo(-.62f, -.25f)
        quadTo(-.12f, -1.08f, .57f, -.39f)
    }
    private val skirt = Path().apply {
        for (i in 0..7) {
            val left = -.96f + i * .24f
            val y = .12f + .20f * (1f - abs(left + .12f))
            arcTo(left, y - .11f, left + .24f, y + .11f, 0f, 180f, true)
        }
    }
    private val tentacles = Path()
    private val current = Path()
    private val tissue = fillPaint().apply {
        shader = RadialGradient(
            -.24f, -.55f, 1.21f, intArrayOf(0x326fe9ff, 0x4b38ccc1, 0xb462ecd6.toInt(), 0x58479bff),
            floatArrayOf(0f, .54f, .84f, 1f), Shader.TileMode.CLAMP,
        )
    }
    private val threads = linePaint().apply {
        shader = LinearGradient(
            0f, .03f, 0f, 2.48f, intArrayOf(0xeeadfff6.toInt(), 0xb64ddfd8.toInt(), 0x009dafff),
            null, Shader.TileMode.CLAMP,
        )
    }
    private val ribs = Path()
    private val stroke = linePaint()

    override fun onSizeChanged(frame: SpectrumFrame) {
        if (!scene.resize(frame)) return
        val y = scene.h * if (scene.mini) .76f else .52f
        rayPaint.shader = LinearGradient(
            0f, 0f, 0f, y, intArrayOf(0x586cf4d0, 0x252addbb, 0x002addbb),
            floatArrayOf(0f, .40f, 1f), Shader.TileMode.CLAMP,
        )
        rays.rewind()
        val count = if (scene.mini) 3 else 5
        for (i in 0 until count) {
            val x = scene.w * (.09f + .77f * i / (count - 1))
            val slant = scene.w * (.33f - .65f * i / (count - 1))
            rays.moveTo(x - scene.w * .022f, 0f)
            rays.lineTo(x + scene.w * .020f, 0f)
            rays.lineTo(x + slant + scene.w * .052f, y)
            rays.lineTo(x + slant - scene.w * .065f, y)
            rays.close()
        }
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame) {
        scene.draw(canvas, frame) {
            val saved = canvas.save()
            canvas.rotate(3f * sin(scene.time * .36f), scene.w * .5f, 0f)
            rayPaint.alpha = (177f + 60f * scene.high).toInt()
            canvas.drawPath(rays, rayPaint)
            canvas.restoreToCount(saved)
            drawCurrent(canvas)
            drawBubbles(canvas)
            if (scene.expanded) {
                drawJelly(canvas, .22f, .48f, .10f, 2f)
                if (!scene.mini && scene.detail > 0) drawJelly(canvas, .81f, .53f, .079f, 4f)
                drawJelly(canvas, .55f, .29f, .232f, 0f)
            } else {
                drawJelly(canvas, .84f, .29f, .147f, 0f)
                drawJelly(canvas, .13f, .49f, .119f, 2f)
                if (scene.detail > 0) drawJelly(canvas, .93f, .66f, .062f, 4f)
            }
        }
    }

    private fun drawJelly(canvas: Canvas, x: Float, y: Float, radius: Float, offset: Float) {
        val phase = scene.time * 1.23f + offset
        val cx = scene.w * x + scene.size * .021f * sin(phase * .6f)
        val cy = scene.h * y + scene.size * .033f * cos(phase)
        val r = scene.size * radius
        val spread = 1f + .085f * sin(phase) + .16f * scene.bass - .12f * scene.hit
        val intensity = if (radius < .09f) .64f else 1f
        glow.draw(canvas, cx, cy, r * 2.35f, ((52f + 73f * scene.bass + 45f * scene.hit) * intensity).toInt())
        val saved = canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(7f * sin(phase * .74f))
        canvas.scale(r * spread, r * (1f + .11f * scene.hit))
        tentacles.rewind()
        val filaments = if (scene.mini) 6 else spectrumCount(scene.detail, 13, 9, 5)
        ribs.rewind()
        for (i in 0 until filaments) {
            val dx = lerp(-.88f, .88f, i.toFloat() / (filaments - 1))
            val drift = .26f * sin(phase + i * .54f)
            val energy = scene.bandPeak(i, filaments)
            val end = 1.94f - .57f * abs(dx) + .59f * energy
            tentacles.moveTo(dx, .22f)
            tentacles.cubicTo(dx + drift - .13f, .68f, dx - drift + .12f, 1.24f, dx * .79f + drift, end)
            if (i % 2 == 0) {
                ribs.moveTo(0f, -.96f)
                ribs.quadTo(dx, -.82f, dx, .20f + .15f * (1f - abs(dx)))
            }
        }
        val hair = (scene.line / r).coerceIn(.008f, .04f)
        threads.strokeWidth = hair * 3.8f
        threads.alpha = (52 * intensity).toInt()
        if (scene.detail > 0) canvas.drawPath(tentacles, threads)
        threads.strokeWidth = hair
        threads.alpha = ((158 + 91 * scene.mid) * intensity).toInt()
        canvas.drawPath(tentacles, threads)
        tissue.alpha = ((165 + 90 * scene.beat) * intensity).toInt()
        canvas.drawPath(bell, tissue)
        stroke.strokeWidth = hair
        stroke.color = withAlpha(0xff94ffe9.toInt(), ((160 + 93 * scene.bass) * intensity).toInt())
        canvas.drawPath(bell, stroke)
        stroke.strokeWidth = hair * .76f
        stroke.alpha = (103 * intensity).toInt()
        canvas.drawPath(ribs, stroke)
        stroke.alpha = (217 * intensity).toInt()
        canvas.drawPath(skirt, stroke)
        stroke.strokeWidth = hair * 1.6f
        stroke.color = withAlpha(0xffcbfff3.toInt(), ((144f + 84f * scene.high) * intensity).toInt())
        canvas.drawPath(bellHighlight, stroke)
        canvas.restoreToCount(saved)
    }

    private fun drawBubbles(canvas: Canvas) {
        val count = if (scene.mini) 6 else spectrumCount(scene.detail, 15, 10, 5)
        for (i in 0 until count) {
            val p = fraction(bubbleSeeds.y(i) + scene.time * lerp(.028f, .063f, bubbleSeeds.phase(i)))
            val edge = lerp(.055f, if (scene.mini) .40f else .22f, bubbleSeeds.x(i))
            val x = scene.w * (if (i % 2 == 0) edge else 1f - edge) + scene.size * .026f * sin(p * TAU)
            val y = scene.h * lerp(.83f, .06f, p)
            val radius = scene.size * lerp(.003f, .012f, bubbleSeeds.size(i))
            val fade = minOf(1f, p * 7f, (1f - p) * 7f)
            stroke.strokeWidth = scene.line * .64f
            stroke.color = withAlpha(0xff85ffeb.toInt(), ((74f + 34f * scene.high) * fade).toInt())
            canvas.drawCircle(x, y, radius, stroke)
        }
    }

    private fun drawCurrent(canvas: Canvas) {
        val curves = if (scene.mini) 2 else spectrumCount(scene.detail, 3, 2, 1)
        val points = if (scene.mini) 18 else spectrumCount(scene.detail, 26, 22, 16)
        for (i in 0 until curves) {
            current.rewind()
            val phase = scene.time * .61f + i * .78f
            for (j in 0..points) {
                val t = j.toFloat() / points
                val x = t * scene.w
                val envelope = .25f + .75f * sin(t * (TAU * .5f))
                val wave = sin(t * TAU * 1.57f - phase) + .24f * sin(t * TAU * 3f + phase * .6f)
                val y = scene.h * (.858f + i * .034f) + scene.size * envelope * wave * (.023f + .043f * scene.bass + .024f * scene.hit)
                if (j == 0) current.moveTo(x, y) else current.lineTo(x, y)
            }
            stroke.strokeWidth = scene.line * if (i == 0) 2.5f else .75f
            stroke.color = withAlpha(0xff4ad8ce.toInt(), (if (i == 0) 50f + 72f * scene.bass else 31f + 45f * scene.mid).toInt())
            canvas.drawPath(current, stroke)
        }
    }
}

/** A striped synthwave sun sets behind frequency-driven neon rooftops. */
internal class LyraCyberRenderer : SpectrumRenderer {
    private val scene = LyraScene(
        intArrayOf(0xff030819.toInt(), 0xff18133a.toInt(), 0xff090e25.toInt()),
        0x58552386, .62f, .63f,
    )
    private val glow = LyraGlow(0xfffc6bdc.toInt())
    private val sun = fillPaint().apply {
        shader = LinearGradient(
            0f, -1f, 0f, 1f,
            intArrayOf(0xffffdfa5.toInt(), 0xfffa6cde.toInt(), 0xff9e75f9.toInt()),
            null, Shader.TileMode.CLAMP,
        )
    }
    private val disc = Path()
    private val skyline = Path()
    private val neon = linePaint()
    private val wall = fillPaint()
    private val seeds = LyraSeeds(56, 754)
    private val windowLights = FloatArray(56 * 10 * 4)

    init {
        // Construct the cut-outs once. Each lower stripe is separated by a wider gap.
        disc.moveTo(-1f, 0f)
        disc.arcTo(-1f, -1f, 1f, 1f, 180f, 180f, false)
        disc.close()
        for (i in 0..7) {
            val top = .018f + i * .121f
            val bottom = top + .102f - i * .007f
            val a = sqrt(1f - top * top)
            val b = sqrt(1f - bottom * bottom)
            disc.moveTo(-a, top)
            disc.lineTo(a, top)
            disc.lineTo(b, bottom)
            disc.lineTo(-b, bottom)
            disc.close()
        }
    }

    override fun onSizeChanged(frame: SpectrumFrame) {
        if (!scene.resize(frame)) return
        neon.shader = LinearGradient(
            0f, 0f, scene.w, 0f,
            intArrayOf(0xff43f7ff.toInt(), 0xffa88bff.toInt(), 0xffeb5ffa.toInt()),
            null, Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame) {
        scene.draw(canvas, frame) {
            val horizon = scene.h * if (scene.expanded) .684f else .805f
            val x = scene.w * if (scene.expanded) .5f else .802f
            val y = scene.h * if (scene.expanded) .368f else .29f
            val radius = scene.size * (if (scene.expanded) .264f else .17f) * (1f + .047f * scene.beat + .07f * scene.hit)
            glow.draw(canvas, x, y, radius * 2.24f, (125 + scene.beat * 116).toInt())
            val saved = canvas.save()
            canvas.translate(x, y)
            canvas.scale(radius, radius)
            canvas.drawPath(disc, sun)
            canvas.restoreToCount(saved)
            buildings(canvas, horizon, true)
            buildings(canvas, horizon, false)
            road(canvas, horizon)
        }
    }

    private fun buildings(canvas: Canvas, base: Float, far: Boolean) {
        val count = when {
            scene.mini -> 20
            far -> spectrumCount(scene.detail, 56, 38, 20)
            else -> spectrumCount(scene.detail, 36, 26, 16)
        }
        val step = scene.w / count
        var n = 0
        val maxRows = spectrumCount(scene.detail, 10, 7, 4)
        wall.color = if (far) 0xff371d53.toInt() else 0xff09122a.toInt()
        skyline.rewind()
        for (i in 0 until count) {
            val energy = scene.bandPeak(i, count)
            val edge = abs(2f * (i + .5f) / count - 1f)
            val envelope = if (scene.expanded) .24f + .76f * edge else .12f + .88f * edge * edge
            val random = if (far) seeds.x(i) else seeds.y(i)
            val height = scene.h * envelope * (.19f + .29f * random + .26f * energy + .05f * scene.hit) *
                if (far) 1f else .70f
            val left = step * (i + .065f)
            val right = step * (i + .935f)
            val top = base - height
            canvas.drawRect(left, top, right, base, wall)
            skyline.moveTo(left, base)
            skyline.lineTo(left, top)
            skyline.lineTo(right, top)
            if (random > .64f) {
                skyline.moveTo(left + step * .19f, top)
                skyline.rLineTo(0f, -height * .23f)
            }
            if (far) continue
            val rows = (height / (scene.line * 5f)).toInt().coerceIn(0, maxRows)
            for (j in 1..rows) {
                if ((i + j) % 4 == 0) continue
                val y = top + j * height / (rows + 1)
                windowLights[n++] = left + step * .18f
                windowLights[n++] = y
                windowLights[n++] = right - step * .17f
                windowLights[n++] = y
            }
        }
        neon.alpha = if (far) 64 else (140 + 77 * scene.mid + 37 * scene.hit).toInt()
        neon.strokeWidth = scene.line * if (far) .73f else 1.32f
        canvas.drawPath(skyline, neon)
        if (!far) {
            neon.strokeWidth = scene.line * .86f
            neon.alpha = (66 + 113 * scene.high).toInt()
            canvas.drawLines(windowLights, 0, n, neon)
        }
    }

    private fun road(canvas: Canvas, horizon: Float) {
        val rows = if (scene.mini) 5 else spectrumCount(scene.detail, 9, 7, 4)
        val cx = scene.w * .5f
        val offset = fraction(scene.time * 1.16f)
        skyline.rewind()
        for (i in -9..9) {
            skyline.moveTo(cx + i * scene.w * .015f, horizon)
            skyline.lineTo(cx + i * scene.w * .145f, scene.h)
        }
        for (i in 0 until rows) {
            val p = (i + offset) / rows
            val y = lerp(horizon, scene.h, p * p)
            skyline.moveTo(0f, y)
            skyline.lineTo(scene.w, y)
        }
        neon.strokeWidth = scene.line * .92f
        neon.alpha = (62 + 59 * scene.bass).toInt()
        canvas.drawPath(skyline, neon)
        neon.strokeWidth = scene.line * (5f + scene.hit * 3f)
        neon.alpha = (48 + 71 * scene.beat).toInt()
        canvas.drawLine(0f, horizon, scene.w, horizon, neon)
        neon.strokeWidth = scene.line * 1.24f
        neon.alpha = 224
        canvas.drawLine(0f, horizon, scene.w, horizon, neon)
    }
}
