package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** 风王结界. A rising helix crosses behind and in front of a transparent blade. */
internal class SaberWindRenderer(bitmap: Bitmap?) : LandscapeSceneRenderer(bitmap) {
    private val jade = 0xFF37FFBB.toInt()
    private val blue = 0xFF39B8FF.toInt()
    private val frost = 0xFFE4FFFC.toInt()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val film = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(-11f, 0f, 11f, 0f,
            intArrayOf(0xBBBEFFFF.toInt(), 0x331A95BE, 0x14136883, 0x6CC3FFF8, 0x288FF9DA, 0xDBD3FFFF.toInt()),
            floatArrayOf(0f, .18f, .49f, .51f, .82f, 1f), Shader.TileMode.CLAMP)
    }
    // The sword stays in local units with the point on the lake and a hollow grip.
    private val blade = Path().apply {
        moveTo(0f, 0f); lineTo(-7f, -23f); lineTo(-10f, -151f)
        lineTo(-8f, -169f); lineTo(8f, -169f); lineTo(10f, -151f); lineTo(7f, -23f); close()
    }
    private val hilt = Path().apply {
        moveTo(0f, -152f); lineTo(-11f, -164f); lineTo(-29f, -166f); lineTo(-47f, -158f)
        lineTo(-34f, -172f); lineTo(-10f, -176f); lineTo(-5f, -182f); lineTo(-4f, -220f)
        lineTo(-8f, -225f); lineTo(0f, -236f); lineTo(8f, -225f); lineTo(4f, -220f)
        lineTo(5f, -182f); lineTo(10f, -176f); lineTo(34f, -172f); lineTo(47f, -158f)
        lineTo(29f, -166f); lineTo(11f, -164f); close()
    }
    private val leaf = Path().apply {
        moveTo(-9f, 0f); quadTo(-4f, -8f, 10f, 0f); quadTo(1f, 7f, -9f, 0f); close()
    }
    private val edge = Path()
    private val veil = Path()
    private val arcX = FloatArray(25) { cos(PI * it / 24).toFloat() }
    private val arcZ = FloatArray(25) { sin(PI * it / 24).toFloat() }
    private val tailX = FloatArray(25)
    private val tailY = FloatArray(25)
    private val flecks = FloatArray(96 * 4)

    override fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        val full = openStage || compact
        val lift = h * (if (full) .477f else .237f)
        val tip = h * (if (full) .715f else .742f)
        val lean = lift * (if (full) .155f else .346f)
        val x = (w - lean) * .5f
        val width = w * (if (full) .381f else .352f) * (.88f + .13f * bass + .09f * hit)
        if (!full) crosswind(canvas, frame, detail)
        glow(canvas, w * .5f, tip - .48f * lift, width * 1.22f, lift * .66f, blue, .21f + .18f * mid)
        glow(canvas, x, tip, width * .74f, 14f * u, jade, .48f + .35f * beat)
        val state = canvas.save()
        canvas.translate(x, tip)
        // Draw the rings reflected at the point of contact before the moving layers.
        for (i in 0 until spectrumCount(detail, 4, 3, 2)) {
            val life = (t * .48f + i * .25f) % 1f
            val r = width * (.08f + life * .61f)
            line.color = withAlpha(jade, ((1f - life) * (110f + 110f * bass)).toInt())
            line.strokeWidth = u * (1f + beat * 1.7f)
            canvas.drawOval(-r, -.071f * r, r, .071f * r, line)
        }
        winds(canvas, frame, detail, lift, lean, width, false)
        sword(canvas, frame, full)
        winds(canvas, frame, detail, lift, lean, width, true)
        debris(canvas, frame, detail, lift, lean, width)
        glow(canvas, 0f, 0f, 70f * u, 6f * u, frost, .92f)
        glow(canvas, 0f, 0f, 6f * u, (35f + 42f * hit) * u, frost, .85f)
        canvas.restoreToCount(state)
    }

    private fun sword(canvas: Canvas, frame: SpectrumFrame, full: Boolean) {
        val state = canvas.save()
        canvas.rotate(if (full) 8.8f else 19f)
        val scale = u * (if (full) 2.52f else 1.32f)
        canvas.scale(scale, scale)
        glow(canvas, 0f, -122f, 66f, 110f, 0xFF041D36.toInt(), .78f)
        canvas.drawPath(blade, film)
        fill.color = 0x4C0C4E65
        canvas.drawPath(hilt, fill)
        line.strokeWidth = 1.65f
        line.color = withAlpha(frost, (176f + 79f * mid).toInt())
        canvas.drawPath(blade, line)
        canvas.drawPath(hilt, line)
        line.color = jade
        line.strokeWidth = .82f
        canvas.drawLine(0f, -18f, 0f, -153f, line)
        for (i in 0 until 6) canvas.drawLine(-4f, -218f + 6f * i, 4f, -214f + 6f * i, line)
        // Short highlights resolve the two cutting edges at the corresponding frequencies.
        for (i in 0 until 32) {
            val f = (i / 2) / 16f
            val e = band(frame, i / 31f)
            val x = (7f + 3f * f) * (if (i % 2 == 0) -1f else 1f)
            val y = -23f - 128f * f
            line.color = withAlpha(frost, (80f + e * 175f).toInt())
            line.strokeWidth = 1f + 1.7f * e
            canvas.drawLine(x, y, x, y - 7f * e, line)
        }
        val shimmer = -27f - (t * 81f % 119f)
        glow(canvas, 0f, shimmer, 17f, 23f, jade, .58f + .42f * high)
        glow(canvas, 0f, -169f, 58f, 5f, jade, .91f)
        glow(canvas, 0f, -169f, 8f, 22f, frost, .97f)
        canvas.restoreToCount(state)
    }

    // Parameterize by half-turns. A moving height offset lets the spiral pass continuously
    // through the front/back boundary, where the angular samples meet at the same depth.
    private fun winds(canvas: Canvas, frame: SpectrumFrame, detail: Int, lift: Float, lean: Float,
                      width: Float, front: Boolean) {
        val stride = spectrumCount(detail, 1, 2, 3)
        val sign = if (front) 1f else -1f
        for (layer in 0 until spectrumCount(detail, 4, 3, 2)) {
            val turns = (if (openStage || compact) 6 else 4) + layer % 2
            val offset = (t * (.76f + layer * .13f) + layer * .67f) % 2f
            val size = when (layer) { 0 -> 1f; 1 -> .68f; 2 -> 1.12f; else -> .52f }
            val color = if (layer % 2 == 0) jade else blue
            val thickness = lift * (if (layer < 2) .077f else .024f)
            for (turn in (if (front) -2 else -1) until turns step 2) {
                val base = turn + offset
                if (base <= -1f || base >= turns) continue
                val energy = band(frame, (base + .5f) / turns)
                edge.rewind()
                var n = 0
                for (k in 0..24 step stride) {
                    val f = (base + k / 24f) / turns
                    if (f < 0f || f > 1f) continue
                    val z = sign * arcZ[k]
                    val radius = width * size * (.063f + .28f * f + .65f * f * f) *
                        (1f + .07f * z + .052f * sin(f * 9f + t * 2f))
                    val x = lean * f + sign * arcX[k] * radius
                    val y = -lift * f + z * (radius * .112f).coerceAtMost(lift * .16f)
                    val weight = 4f * f * (1f - f) * (.21f + .79f * arcZ[k])
                    val depth = thickness * weight * (.54f + .65f * energy + .26f * beat)
                    if (n == 0) edge.moveTo(x, y) else edge.lineTo(x, y)
                    tailX[n] = x - depth * arcX[k] * sign * .43f
                    tailY[n++] = y + depth
                }
                if (n < 2) continue
                veil.set(edge)
                for (i in n - 1 downTo 0) veil.lineTo(tailX[i], tailY[i])
                veil.close()
                val opacity = (if (front) 1f else .41f) * (if (layer < 2) 1f else .72f) *
                    (base + 1f).coerceIn(0f, 1f) * (turns - base).coerceIn(0f, 1f)
                fill.color = withAlpha(color, ((78f + 82f * energy) * opacity).toInt())
                canvas.drawPath(veil, fill)
                line.strokeWidth = u * (1.2f + energy + if (layer == 0) 1.2f else 0f)
                line.color = withAlpha(if (front && layer < 2) frost else color, (220f * opacity).toInt())
                canvas.drawPath(edge, line)
                if (detail > 0 && layer < 2) {
                    line.color = withAlpha(color, (136f * opacity).toInt())
                    line.strokeWidth = u * 1.1f
                    canvas.drawPath(veil, line)
                }
            }
        }
    }

    private fun debris(canvas: Canvas, frame: SpectrumFrame, detail: Int, lift: Float, lean: Float, width: Float) {
        var n = 0
        for (i in 0 until spectrumCount(detail, 96, 60, 30)) {
            val seed = (i * .618034f) % 1f
            val f = (t * (.095f + .126f * seed) + .75488f * i) % 1f
            val a = i * 2.4f - t * (1.66f + seed)
            val z = sin(a)
            val r = width * (.13f + f * (.49f + seed * .83f))
            val x = lean * f + cos(a) * r
            val y = -lift * f + z * (r * .095f).coerceAtMost(lift * .15f)
            val energy = band(frame, seed)
            val size = u * (1f + energy + z * .32f) * 4f * f * (1f - f)
            if (size < .05f) continue
            if (i % 5 == 0) {
                val state = canvas.save()
                canvas.translate(x, y)
                canvas.rotate(35f * cos(a) - 22f + 67f * sin(t * 2.6f + i))
                canvas.scale(size, size * (.18f + .82f * abs(cos(2f * a))))
                fill.color = withAlpha(if (i % 2 == 0) jade else 0xFFAFFFD6.toInt(), (188f + z * 58f).toInt())
                canvas.drawPath(leaf, fill)
                canvas.restoreToCount(state)
            } else {
                flecks[n++] = x
                flecks[n++] = y
                flecks[n++] = x + z * size * (4f + 8f * high)
                flecks[n++] = y - size * (1f + 4f * hit)
            }
        }
        line.color = withAlpha(frost, (142f + 107f * high).toInt())
        line.strokeWidth = u * (1.2f + .83f * hit)
        canvas.drawLines(flecks, 0, n, line)
    }

    private fun crosswind(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        for (i in 0 until spectrumCount(detail, 10, 6, 4)) {
            val state = canvas.save()
            if (i % 2 == 1) {
                canvas.translate(w, 0f)
                canvas.scale(-1f, 1f)
            }
            val wave = sin(t * 1.1f + i * .78f)
            val e = band(frame, i * .11f)
            edge.rewind()
            edge.moveTo(-w * .02f, (.17f + i * .021f) * h)
            edge.cubicTo(w * (.07f + e * .035f), h * .43f, -w * .04f, h * (.57f + .055f * wave),
                w * (.39f + .11f * wave), h * (.67f + i * .005f))
            line.color = withAlpha(if (i % 4 < 2) jade else frost, (29f + 76f * e).toInt())
            line.strokeWidth = u * (.72f + .9f * e)
            canvas.drawPath(edge, line)
            canvas.restoreToCount(state)
        }
    }
}
