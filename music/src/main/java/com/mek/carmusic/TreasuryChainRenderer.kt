package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** 天之锁. Lows travel along the left strand and highs along the right, meeting at the jade seal. */
internal class TreasuryChainRenderer(bitmap: Bitmap?) : LandscapeSceneRenderer(bitmap) {
    private val gold = 0xFFFFE7A4.toInt()
    private val mint = 0xFF81FFF0.toInt()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val metal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5.5f
        shader = LinearGradient(0f, -12f, 0f, 12f, intArrayOf(0xFFFFF2B1.toInt(), 0xFFDB9D41.toInt(),
            0xFF88501E.toInt(), 0xFFF0AF56.toInt(), 0xFFFFF9C7.toInt(), 0xFF9D5819.toInt()),
            null, Shader.TileMode.CLAMP)
    }
    private val rayX = FloatArray(96) { sin(2 * PI * it / 96).toFloat() }
    private val rayY = FloatArray(96) { cos(2 * PI * it / 96).toFloat() }
    private val rays = FloatArray(96 * 4)
    private val tips = FloatArray(24 * 4)
    private val sparks = FloatArray(34 * 4)
    private val seal = Array(8) { Path() }
    private val colors = intArrayOf(0xFFA2692C.toInt(), 0xFFFFF3B4.toInt(), 0xFFF6B340.toInt(),
        0xFF714721.toInt(), 0xFFFFE6A8.toInt(), 0xFF063137.toInt(), 0xFF16CFB8.toInt(), mint)

    init {
        // Group the static facets by material, so the entire star needs only eight filled paths.
        val matrix = Matrix()
        val shape = Path()
        fun facet(layer: Int, vararg points: Float) {
            shape.rewind()
            shape.moveTo(points[0], points[1])
            for (i in 2 until points.size step 2) shape.lineTo(points[i], points[i + 1])
            shape.close()
            seal[layer].addPath(shape, matrix)
        }
        for (i in 0 until 8) {
            val length = if (i % 2 == 0) 122f else 88f
            matrix.setRotate(i * 45f)
            facet(0, 0f, -length - 3f, 19f, -34f, 0f, -13f, -19f, -34f)
            facet(1, 0f, -length, 0f, -20f, -16f, -34f)
            facet(2, 0f, -length, 16f, -34f, 0f, -20f)
            facet(3, 0f, -length + 17f, 9f, -36f, 0f, -27f, -9f, -36f)
            facet(4, 0f, -length + 20f, 0f, -27f, -5f, -36f)
            facet(5, 0f, -length + 29f, 4f, -36f, 0f, -30f, -4f, -36f)
            matrix.setRotate(i * 45f + 22.5f)
            facet(1, 0f, -84f, 3f, -73f, 0f, -66f, -3f, -73f)
            facet(if (i % 2 == 0) 6 else 5, 0f, 0f, -11.6f, -28f, 11.6f, -28f)
            if (i % 3 != 0) facet(7, -11.6f, -28f, 11.6f, -28f, 0f, -16f)
        }
    }

    override fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        val cy = when {
            compact -> h * .5f
            openStage -> (foot + h * .19f) * .5f
            else -> min(h * .6525f, foot - h * .055f)
        } + u * (4f * sin(t * 1.4f) - 6f * bass)
        val saved = canvas.save()
        canvas.translate(w * .5f, cy)
        glow(canvas, 0f, 0f, w * .49f, h * (if (openStage) .29f else .12f),
            0xFF009FBB.toInt(), .27f + .18f * bass)
        if (detail > 0) {
            strand(canvas, frame, detail, cy, -1f, true)
            strand(canvas, frame, detail, cy, 1f, true)
        }
        strand(canvas, frame, detail, cy, -1f, false)
        strand(canvas, frame, detail, cy, 1f, false)
        val scale = u * (if (openStage || compact) 1.91f else .98f) * (1f + .038f * bass)
        canvas.scale(scale, scale)
        glow(canvas, 0f, 0f, 170f, 170f, 0xFF00CCBF.toInt(), .48f + .25f * beat + .16f * hit)
        glow(canvas, 0f, 0f, 230f, 6f + 5f * hit, mint, .7f)
        spectrum(canvas, frame, detail)
        fill.color = 0xFF081626.toInt()
        canvas.drawCircle(0f, 0f, 69f, fill)
        ring(canvas, 69f, 0xFF9F672E.toInt(), 7f)
        ring(canvas, 71f, gold, 2f)
        ring(canvas, 65f, gold, 1.4f)
        ring(canvas, 59f, 0xFF14BFA0.toInt(), 1f)
        for (i in seal.indices) {
            fill.color = colors[i]
            canvas.drawPath(seal[i], fill)
        }
        ring(canvas, 32f, 0xFF081626.toInt(), 8f)
        ring(canvas, 33f, gold, 3f)
        glow(canvas, 0f, 0f, 58f, 58f, 0xFF08FFCF.toInt(), .4f + .55f * bass)
        glow(canvas, 0f, 0f, 17f + beat * 8f, 17f + beat * 8f, -1, .95f)
        glow(canvas, 0f, 0f, 4f, 30f, -1, .96f)
        glow(canvas, 0f, 0f, 22f, 3f, -1, .96f)
        canvas.restoreToCount(saved)
    }

    private fun ring(canvas: Canvas, radius: Float, color: Int, width: Float) {
        line.strokeWidth = width
        line.color = color
        canvas.drawCircle(0f, 0f, radius, line)
    }

    private fun strand(canvas: Canvas, frame: SpectrumFrame, detail: Int, cy: Float, direction: Float, far: Boolean) {
        val saved = canvas.save()
        canvas.scale(direction, 1f)
        val n = if (far) spectrumCount(detail, 37, 26, 0) else spectrumCount(detail, 24, 20, 16)
        val rise = h * (if (openStage) .317f else .567f)
        var x = 0f
        var y = 0f
        for (i in 1..n) {
            val f = i.toFloat() / n
            val arc = sin(3.141593f * f)
            val endX = when {
                far -> w * .55f * f
                openStage -> w * .55f * (1f - (1f - f).pow(1.48f))
                else -> w * .519f * (1f - (1f - f).pow(1.94f))
            }
            val endY = arc * u * (sin(t * 1.3f + direction * .24f + f * 3f) * 9f - 8f * bass) + when {
                !far -> -rise * f.pow(1.94f)
                openStage -> h * (.072f * f + .125f * arc)
                else -> h * (-.058f * f + .093f * arc)
            }
            val energy = band(frame, f * .53f + if (direction > 0) .46f else 0f)
            val wave = (.5f + .5f * cos(f * 9f - t * 4.4f + direction * .3f)).pow(10)
            val spark = min(1f, wave * (.55f + .45f * beat) + energy * energy * .65f)
            val opacity = lyricOpacity(frame, cy + endY) * ((if (far) .50f else .79f) + .2f * energy)
            val state = canvas.save()
            canvas.translate((x + endX) * .5f, (y + endY) * .5f)
            canvas.rotate(atan2(endY - y, endX - x) * 57.29578f)
            // Depth and alternate foreshortening share one local metal gradient across all links.
            val size = hypot(endX - x, endY - y) / 32f
            val twist = .17f * sin(f * 7f + direction * t * 1.1f)
            canvas.scale(size, size * (if (i % 2 == 1) 1f + twist else .46f - twist))
            if (detail > 0) {
                line.strokeWidth = 7.5f
                line.color = withAlpha(0xFF140E11.toInt(), (255f * opacity).toInt())
                canvas.drawRoundRect(-20f, -9f, 20f, 9f, 9f, 9f, line)
            }
            metal.alpha = (255f * opacity).toInt()
            canvas.drawRoundRect(-20f, -9f, 20f, 9f, 9f, 9f, metal)
            if (spark > .09f) {
                if (detail == 2 && spark > .4f) {
                    glow(canvas, 0f, 0f, 46f, 40f, if (far) gold else mint, .62f * spark * opacity)
                }
                line.color = withAlpha(if (far) gold else mint, (spark * 255f * opacity).toInt())
                line.strokeWidth = 4.3f
                canvas.drawRoundRect(-20f, -9f, 20f, 9f, 9f, 9f, line)
            }
            canvas.restoreToCount(state)
            x = endX
            y = endY
        }
        canvas.restoreToCount(saved)
    }

    private fun spectrum(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        val saved = canvas.save()
        canvas.rotate(t * 6.3f)
        ring(canvas, 88f, 0x9AFFE59A.toInt(), .9f)
        ring(canvas, 98f, 0x5781FFF0, .9f)
        val stride = spectrumCount(detail, 1, 2, 3)
        var n = 0
        var m = 0
        for (i in rayX.indices step stride) {
            val energy = band(frame, i % 48 / 48f)
            val longRay = i % 4 == 0
            val radius = 93f + (if (longRay) 28f else 22f) * energy
            val points = if (longRay) tips else rays
            val p = if (longRay) m else n
            points[p] = rayX[i] * 91f
            points[p + 1] = rayY[i] * 91f
            points[p + 2] = rayX[i] * radius
            points[p + 3] = rayY[i] * radius
            if (longRay) m += 4 else n += 4
        }
        line.strokeWidth = 1.4f * stride
        line.color = withAlpha(mint, (112f + 143f * high).toInt())
        canvas.drawLines(rays, 0, n, line)
        line.strokeWidth = 2.8f * stride
        line.color = gold
        canvas.drawLines(tips, 0, m, line)
        canvas.restoreToCount(saved)

        n = 0
        for (i in 0 until spectrumCount(detail, 34, 20, 6)) {
            val life = (i * .618f + t * .26f) % 1f
            val x = cos(i * 2.4f) * (115f + life * 80f)
            val y = sin(i * 2.4f) * 95f - life * 38f
            val r = (1.2f + (i % 3) * .68f) * sin(life * 3.141593f) * (.4f + .6f * band(frame, i / 34f))
            sparks[n++] = x
            sparks[n++] = y - r
            sparks[n++] = x
            sparks[n++] = y + r
        }
        line.color = mint
        line.strokeWidth = 1.6f
        canvas.drawLines(sparks, 0, n, line)
    }
}
