package com.mek.carmusic

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

private fun cycle(x: Float) = x - floor(x)

/** The sky, light and weather share the stage clock. No independent animators or bitmaps. */
internal abstract class SeasonRenderer(
    zenith: Long, horizon: Long, night: Long, light: Long, rim: Long,
) : LyraClassicRenderer() {
    private val colors = intArrayOf(zenith.toInt(), horizon.toInt(), night.toInt())
    private val sky = Paint()
    private val halo = Paint().apply {
        shader = RadialGradient(0f, 0f, 1f, light.toInt(), withAlpha(light.toInt(), 0), Shader.TileMode.CLAMP)
    }
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, -1f, 0f, 1f, 0xFFFFFDEA.toInt(), rim.toInt(), Shader.TileMode.CLAMP)
    }
    protected val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    protected val contour = Path()
    protected val points = FloatArray(96 * 2)
    protected val lines = FloatArray(48 * 4)
    protected val unit get() = max(.72f, side * .002f)
    // Keep the shoreline and the foreground crests above the progress and transport scrim.
    protected val base get() = if (openStage) h * .56f else minOf(foot - .085f * h, .649f * h)

    override fun resize() {
        sky.shader = LinearGradient(0f, 0f, 0f, h, colors, floatArrayOf(0f, .58f, 1f), Shader.TileMode.CLAMP)
    }

    protected fun sky(canvas: Canvas, frame: SpectrumFrame, x: Float, y: Float, radius: Float) {
        canvas.drawRect(0f, 0f, w, h, sky)
        val r = radius * (1f + .066f * beat + .05f * hit)
        val state = canvas.save()
        canvas.translate(x, y)
        canvas.scale(r, r)
        disc.alpha = if (openStage) 248 else 154 + (76 * lyricOpacity(frame, y)).toInt()
        canvas.drawCircle(0f, 0f, 1f, disc)
        if (frame.detail > 0) {
            val glow = 2.68f + .38f * bass + .27f * phrase
            canvas.scale(glow, glow)
            halo.alpha = (70 + 42 * bass + 32 * hit).toInt()
            canvas.drawRect(-1f, -1f, 1f, 1f, halo)
        }
        canvas.restoreToCount(state)
    }

    /** Finish a left-to-right silhouette, preserving its open upper edge for the highlight. */
    protected fun layer(canvas: Canvas, paint: Paint, edge: Int, thickness: Float) {
        pen.color = edge
        pen.strokeWidth = thickness * unit
        canvas.drawPath(contour, pen)
        contour.lineTo(w, h)
        contour.lineTo(0f, h)
        contour.close()
        canvas.drawPath(contour, paint)
    }

    protected fun gradient(top: Long, bottom: Long) = LinearGradient(
        0f, h * .35f, 0f, h * .89f, top.toInt(), bottom.toInt(), Shader.TileMode.CLAMP,
    )

    /** Stable seeds keep the same leaves in view when the power setting changes. */
    protected fun drift(canvas: Canvas, frame: SpectrumFrame, shape: Path, count: Int, size: Float) {
        for (i in 0 until count) {
            val seed = cycle(.72361f * i + .41f)
            val phase = seed * 6.28f + t * (.68f + seed * .52f)
            val progress = cycle(.38197f * i + .18f + t * (.031f + seed * .046f))
            val x = w * (.04f + .92f * cycle(.56984f * i + .13f)) + side * .057f * sin(phase)
            val y = h * (progress * 1.2f - .1f)
            val r = side * size * (.53f + seed + .27f * high + .12f * hit)
            val color = when (i % 4) {
                0 -> frame.palette.hot
                1 -> frame.palette.secondary
                else -> frame.palette.accent
            }
            val opacity = if (x < .22f * w || x > .78f * w) 1f else lyricOpacity(frame, y)
            ink.color = withAlpha(color, ((128f + 84f * seed + 39f * high) * opacity).toInt())
            val state = canvas.save()
            canvas.translate(x, y)
            canvas.rotate(phase * 49f)
            canvas.scale(r, r * (.34f + .66f * abs(cos(phase))))
            canvas.drawPath(shape, ink)
            canvas.restoreToCount(state)
        }
    }
}

/** Cherry boughs frame a meadow. Each stalk follows a different frequency. */
internal class SpringRenderer : SeasonRenderer(0xFF101E28, 0xFF306163, 0xFF0C1B27, 0xFFFFB4C8, 0xFFFF99B0) {
    private val meadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val branch = Path().apply {
        moveTo(-.05f, .07f)
        cubicTo(.24f, .30f, .10f, .45f, .47f, .63f)
        quadTo(.63f, .87f, 1f, .92f)
        quadTo(.70f, .83f, .51f, .60f)
        cubicTo(.15f, .36f, .30f, .14f, -.05f, -.05f)
        close()
        moveTo(.41f, .58f)
        quadTo(.47f, .87f, .32f, 1f)
        quadTo(.42f, .83f, .36f, .54f)
        close()
        moveTo(.20f, .32f)
        quadTo(.51f, .30f, .74f, .47f)
        quadTo(.45f, .32f, .21f, .39f)
        close()
    }
    private val blossoms = floatArrayOf(1f, .92f, .73f, .47f, .34f, .97f, .71f, .83f, .43f, .69f, .55f, .39f,
        .82f, .91f, .39f, .85f, .52f, .64f)
    private val flower = Path().apply {
        // Five notched petals in one reusable outline.
        for (i in 0..4) {
            val a = 1.256637f * i
            val x = cos(a)
            val y = sin(a)
            moveTo(0f, 0f)
            cubicTo(.56f * y, -.56f * x, 1.2f * x + .43f * y, 1.2f * y - .43f * x, x, y)
            cubicTo(1.2f * x - .43f * y, 1.2f * y + .43f * x, -.56f * y, .56f * x, 0f, 0f)
            close()
        }
    }
    private val petal = Path().apply {
        moveTo(-1f, 0f)
        cubicTo(-.33f, -1f, 1.23f, -.67f, .92f, 0f)
        cubicTo(.67f, .65f, -.48f, .54f, -1f, 0f)
    }

    override fun resize() {
        super.resize()
        meadow.shader = gradient(0xFF23877C, 0xFF0B1926)
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        sky(canvas, frame, w * (if (openStage) .57f else .75f), h * .31f,
            side * if (openStage) .126f else .075f)
        val stems = if (compact) 19 else spectrumCount(frame.detail, 47, 33, 23)
        contour.rewind()
        for (i in 0 until stems) {
            val f = i / (stems - 1f)
            val x = f * w
            val note = band(frame, f)
            val wind = sin(f * 12f + t * 1.16f)
            val ground = base + h * (.082f + wind * .028f - .075f * abs(2f * f - 1f) - .053f * note)
            val height = h * (.027f + (if (openStage) .14f else .083f) * note + .022f * beat)
            val tip = x + height * (.28f * wind + .1f)
            if (i == 0) contour.moveTo(x, ground) else contour.lineTo(x, ground)
            lines[i * 4] = x
            lines[i * 4 + 1] = ground
            points[i * 2] = tip
            points[i * 2 + 1] = ground - height
            lines[i * 4 + 2] = tip
            lines[i * 4 + 3] = ground - height
        }
        layer(canvas, meadow, 0x9988F2BF.toInt(), 2.4f)
        pen.color = 0x9954D6AE.toInt()
        pen.strokeWidth = unit * 1.25f
        canvas.drawLines(lines, 0, stems * 4, pen)
        pen.color = withAlpha(frame.palette.accent, (153 + 96 * high).toInt())
        pen.strokeWidth = unit * (3.5f + 3f * hit)
        canvas.drawPoints(points, 0, stems * 2, pen)
        bough(canvas, frame, false)
        bough(canvas, frame, true)
        drift(canvas, frame, petal, if (compact) 7 else spectrumCount(frame.detail, 19, 12, 5), .012f)
    }

    private fun bough(canvas: Canvas, frame: SpectrumFrame, right: Boolean) {
        val state = canvas.save()
        canvas.translate(if (right) w else 0f, base + .12f * h)
        val reach = w * (if (openStage) .44f else .31f) * (if (right) -.80f else 1f)
        val height = h * ((if (right) .34f else .48f) + .026f * bass + .022f * mid + .018f * sin(t * 1.4f))
        canvas.save()
        canvas.scale(reach, -height)
        ink.color = 0xFF342336.toInt()
        canvas.drawPath(branch, ink)
        canvas.restore()
        val count = if (compact) 5 else spectrumCount(frame.detail, 9, 6, 4)
        for (i in 0 until count) {
            val x = blossoms[i * 2] * reach
            val y = -blossoms[i * 2 + 1] * height
            val note = band(frame, (i * 2 + if (right) 1 else 0) / (count * 2f))
            val radius = side * (if (openStage) .031f else .022f) * (.66f + .75f * note + .19f * hit)
            canvas.save()
            canvas.translate(x, y)
            canvas.scale(radius, radius)
            ink.color = if (i % 3 == 1) 0xFFFFD9D9.toInt() else frame.palette.accent
            canvas.drawPath(flower, ink)
            ink.color = 0xFFC54862.toInt()
            canvas.drawCircle(0f, 0f, .24f, ink)
            canvas.restore()
        }
        canvas.restoreToCount(state)
    }
}

/** Turquoise swells pass in front of a broken path of sunlight. */
internal class SummerRenderer : SeasonRenderer(0xFF04253F, 0xFF278B9E, 0xFF07275A, 0xFFFFBF58, 0xFFFFAF38) {
    private val sea = Paint()
    private val surf = Paint(Paint.ANTI_ALIAS_FLAG)
    private val swell = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rays = Path().apply {
        for (i in 0 until 12) {
            val a = i * .5235988f
            val x = cos(a)
            val y = sin(a)
            moveTo(x, y)
            lineTo(2.2f * x + .16f * y, 2.2f * y - .16f * x)
            lineTo(2.2f * x - .16f * y, 2.2f * y + .16f * x)
            close()
        }
    }
    private val sunlight = Paint().apply {
        shader = RadialGradient(0f, 0f, 2.2f, 0x6AFFE39B, 0x00FFE39B, Shader.TileMode.CLAMP)
    }

    override fun resize() {
        super.resize()
        sea.shader = gradient(0xFF47D5CC, 0xFF0E4588)
        swell.shader = gradient(0xFF267BDB, 0xFF0A2854)
        surf.shader = gradient(0xFF07C6C3, 0xFF031B42)
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        val sunX = w * if (openStage) .44f else .23f
        val horizon = if (openStage) h * .44f else base - h * .13f
        val r = side * if (openStage) .16f else .098f
        val sunY = horizon - r * .69f
        sky(canvas, frame, sunX, sunY, r)
        if (frame.detail > 0) {
            val state = canvas.save()
            canvas.translate(sunX, sunY)
            canvas.rotate(t * 4f)
            canvas.scale(r, r)
            sunlight.alpha = (143 + high * 98).toInt()
            canvas.drawPath(rays, sunlight)
            canvas.restoreToCount(state)
        }
        canvas.drawRect(0f, horizon, w, h, sea)
        val count = if (compact) 9 else spectrumCount(frame.detail, 26, 16, 9)
        for (i in 0 until count) {
            val f = cycle(i * .61803f + t * .12f)
            val x = sunX + r * (.6f - .36f * f) * sin(i * 7.3f + t * 2.76f)
            val y = horizon + h * .24f * f
            val half = r * (.16f + .41f * band(frame, f)) * (1.2f - f)
            lines[i * 4] = x - half
            lines[i * 4 + 1] = y
            lines[i * 4 + 2] = x + half
            lines[i * 4 + 3] = y
        }
        pen.strokeWidth = unit * (1.35f + 1.42f * beat)
        pen.color = withAlpha(frame.palette.hot, (155 + 90 * hit).toInt())
        canvas.drawLines(lines, 0, count * 4, pen)
        wave(canvas, frame, false)
        wave(canvas, frame, true)
    }

    private fun wave(canvas: Canvas, frame: SpectrumFrame, front: Boolean) {
        val steps = if (compact) 24 else spectrumCount(frame.detail, 56, 40, 28)
        val travel = if (front) -t * 1.13f else t * 1.55f
        val origin = base + h * if (front) .094f else .018f
        val amp = h * (if (openStage) .128f else .070f) * (.72f + .33f * bass + .22f * hit)
        var n = 0
        contour.rewind()
        var lastX = 0f
        var lastY = 0f
        for (i in 0..steps) {
            val f = i.toFloat() / steps
            val x = f * w
            val note = band(frame, if (front) 1f - f else f)
            val phase = (if (front) 14f else 10f) * f + travel
            val crest = .38f * sin(phase) + .17f * sin(phase * 2f - .65f) + .80f * note
            val y = origin - amp * crest
            if (i == 0) contour.moveTo(0f, y)
            else contour.quadTo(lastX, lastY, (x + lastX) * .5f, (y + lastY) * .5f)
            lastX = x
            lastY = y
            if (crest > .19f) {
                points[n++] = x + amp * .12f * cos(phase)
                points[n++] = y - amp * (.07f + .36f * high + .11f * hit) * cycle(i * .61803f)
            }
        }
        contour.lineTo(w, lastY)
        layer(canvas, if (front) surf else swell,
            if (front) 0xFFE0FFFF.toInt() else frame.palette.accent, 3.4f + 2f * beat)
        pen.color = withAlpha(0xFFE6FFFF.toInt(), (111f + 132f * high).toInt())
        pen.strokeWidth = unit * (1.8f + 1.86f * hit)
        canvas.drawPoints(points, 0, n, pen)
    }
}

/** Long ridges turn from persimmon to plum as they approach the viewer. */
internal class AutumnRenderer : SeasonRenderer(0xFF241321, 0xFFAA4835, 0xFF391226, 0xFFFF944B, 0xFFFFAE54) {
    private val slopes = Array(3) { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val edge = intArrayOf(0xFFFFD99B.toInt(), 0xFFFF9C4A.toInt(), 0xFFFF613D.toInt())
    private val maple = Path().apply {
        moveTo(.02f, 1.17f)
        lineTo(.05f, .57f)
        lineTo(.61f, .66f)
        lineTo(.53f, .43f)
        lineTo(1f, .10f)
        lineTo(.81f, .03f)
        lineTo(.93f, -.36f)
        lineTo(.62f, -.29f)
        lineTo(.56f, -.46f)
        lineTo(.28f, -.12f)
        lineTo(.39f, -.86f)
        lineTo(.18f, -.73f)
        lineTo(0f, -1.18f)
        lineTo(-.18f, -.73f)
        lineTo(-.39f, -.86f)
        lineTo(-.28f, -.12f)
        lineTo(-.56f, -.46f)
        lineTo(-.62f, -.29f)
        lineTo(-.93f, -.36f)
        lineTo(-.81f, .03f)
        lineTo(-1f, .10f)
        lineTo(-.53f, .43f)
        lineTo(-.61f, .66f)
        lineTo(-.05f, .57f)
        lineTo(-.06f, 1.17f)
        close()
    }

    override fun resize() {
        super.resize()
        slopes[0].shader = gradient(0xFFD45529, 0xFFFFAF58)
        slopes[1].shader = gradient(0xFF671F30, 0xFFDE4832)
        slopes[2].shader = gradient(0xFF5B2338, 0xFF1B1221)
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        val sunX = w * if (openStage) .64f else .78f
        val sunY = if (openStage) .36f * h else base - .23f * h
        sky(canvas, frame, sunX, sunY, side * if (openStage) .177f else .102f)
        val steps = if (compact) 23 else spectrumCount(frame.detail, 48, 36, 24)
        for (k in 0..2) {
            if (k == 1 && frame.detail == 0) continue
            val baseline = base + h * (k - 1) * .095f
            val phase = k * 3.95f + t * (.19f + k * .08f)
            val lift = h * (if (openStage) .129f else .086f) * (.83f + .22f * beat)
            contour.rewind()
            for (i in 0..steps) {
                val f = i.toFloat() / steps
                val edgeRise = abs(2f * f - 1f)
                val note = band(frame, if (k == 1) 1f - f else f)
                val ridge = (sin(phase + 11f * f) + .55f * cos(phase + 19f * f)) * .32f
                val y = baseline - lift * (ridge + edgeRise * edgeRise + note * .84f + .13f * hit)
                if (i == 0) contour.moveTo(0f, y) else contour.lineTo(w * f, y)
            }
            layer(canvas, slopes[k], edge[k], 1.9f + .84f * high)
        }
        drift(canvas, frame, maple, if (compact) 7 else spectrumCount(frame.detail, 17, 11, 6),
            if (openStage) .033f else .022f)
    }
}

/** Moonlit ice. A peak and its reflected light move together with the measured note. */
internal class WinterRenderer : SeasonRenderer(0xFF071530, 0xFF334B84, 0xFF08172E, 0xFF82C8FF, 0xFF99E6FF) {
    private val facets = Path()
    private val caps = Path()
    private val snow = Path()
    private val ice = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frost = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lake = Paint()
    private val crystal = Path()
    private val flake = Path().apply {
        for (i in 0..5) {
            val x = cos(i * 1.047198f)
            val y = sin(i * 1.047198f)
            moveTo(0f, 0f)
            lineTo(x, y)
            moveTo(.78f * x + .21f * y, .78f * y - .21f * x)
            lineTo(.54f * x, .54f * y)
            lineTo(.78f * x - .21f * y, .78f * y + .21f * x)
        }
    }

    override fun resize() {
        super.resize()
        ice.shader = gradient(0xFF718DE0, 0xFF09183A)
        frost.shader = gradient(0xFFB4F2FF, 0xFF15458F)
        lake.shader = gradient(0xFF4B8AB1, 0xFF061027)
        val radius = max(2.3f, side * .014f)
        flake.transform(Matrix().apply { setScale(radius, radius) }, crystal)
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        sky(canvas, frame, w * if (openStage) .49f else .20f, h * .255f,
            side * if (openStage) .104f else .069f)
        val count = if (compact) 9 else spectrumCount(frame.detail, 21, 15, 11)
        val step = w / count
        val shore = base + h * if (openStage) .11f else .075f
        val reach = h * (if (openStage) .285f else .19f)
        contour.rewind()
        facets.rewind()
        caps.rewind()
        contour.moveTo(0f, shore)
        for (i in 0 until count) {
            val f = (i + .5f) / count
            val sideRise = abs(2f * f - 1f)
            val note = max(band(frame, f - .29f / count), band(frame, f + .29f / count))
            val height = reach * (.28f + .28f * cycle(i * .61803f) + .30f * sideRise + .46f * note +
                .12f * bass + .065f * hit)
            val x = step * (i + .29f + cycle(i * .41421f) * .36f)
            val y = shore - height
            val right = (i + 1) * step
            val saddle = shore - reach * (.17f + .20f * cycle(i * .719f))
            contour.lineTo(x, y)
            contour.lineTo(right, saddle)
            facets.moveTo(x, y)
            facets.lineTo(right, saddle)
            facets.lineTo(right, shore)
            facets.lineTo(x - step * .11f, shore)
            facets.lineTo(x + step * .12f, y + height * .45f)
            facets.close()
            caps.moveTo(x, y)
            caps.lineTo(x + (right - x) * .46f, y + (saddle - y) * .46f)
            caps.lineTo(x + step * .09f, y + height * .15f)
            caps.lineTo(x - step * .04f, y + height * .29f)
            caps.close()
            lines[i * 4] = x
            lines[i * 4 + 1] = shore
            lines[i * 4 + 2] = x
            lines[i * 4 + 3] = shore + height * (.09f + .31f * note)
        }
        contour.lineTo(w, shore)
        contour.close()
        canvas.drawPath(contour, ice)
        canvas.drawPath(facets, frost)
        ink.color = withAlpha(frame.palette.hot, (164 + 84 * high).toInt())
        canvas.drawPath(caps, ink)
        canvas.drawRect(0f, shore, w, h, lake)
        pen.color = withAlpha(frame.palette.accent, (37 + 45 * beat).toInt())
        pen.strokeWidth = step * .21f
        canvas.drawLines(lines, 0, count * 4, pen)
        pen.color = frame.palette.accent
        pen.strokeWidth = unit * (1f + hit)
        canvas.drawLine(0f, shore, w, shore, pen)
        snowfall(canvas, frame)
    }

    private fun snowfall(canvas: Canvas, frame: SpectrumFrame) {
        val count = if (compact) 32 else spectrumCount(frame.detail, 92, 64, 36)
        val crystals = if (compact) 3 else spectrumCount(frame.detail, 8, 5, 2)
        snow.rewind()
        var n = 0
        for (i in 0 until count) {
            val seed = cycle(.75488f * i)
            val x = cycle(seed + .037f * sin(t * .77f + i)) * w
            val y = cycle(.38197f * i + .15f + t * (.026f + .041f * seed)) * h
            if (x > .2f * w && x < .8f * w && lyricOpacity(frame, y) < .55f) continue
            if (i < crystals) {
                snow.addPath(crystal, x, y)
            } else {
                points[n++] = x
                points[n++] = y
            }
        }
        pen.strokeWidth = unit * (1.6f + 1.2f * high)
        pen.color = withAlpha(frame.palette.hot, (116 + 126 * high).toInt())
        canvas.drawPoints(points, 0, n, pen)
        pen.strokeWidth = unit * 1.12f
        canvas.drawPath(snow, pen)
    }
}
