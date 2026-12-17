package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 熔金齿轮. The two wheels turn beneath a stationary, mirrored frequency scale. */
internal class BladeGearRenderer(bitmap: Bitmap?) : BladeSceneRenderer(bitmap) {
    private val outer = wheel(32)
    private val inner = wheel(24)
    private val metal = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val dx = FloatArray(144) { sin(2 * PI * it / 144).toFloat() }
    private val dy = FloatArray(144) { cos(2 * PI * it / 144).toFloat() }
    private val rays = FloatArray(144 * 4)
    private val tips = FloatArray(48 * 4)

    // A 100-unit radius keeps the same outline usable at every display size.
    private fun wheel(teeth: Int) = Path().apply {
        fillType = Path.FillType.EVEN_ODD
        val step = (2 * PI / teeth).toFloat()
        moveTo(91f, 0f)
        for (i in 0 until teeth) {
            val a = step * i
            lineTo(91f * cos(a), 91f * sin(a))
            lineTo(100f * cos(a + step * .12f), 100f * sin(a + step * .12f))
            lineTo(100f * cos(a + step * .56f), 100f * sin(a + step * .56f))
            lineTo(91f * cos(a + step * .68f), 91f * sin(a + step * .68f))
        }
        close()
        for (i in 0 until 8) {
            val angle = 45f * i
            arcTo(-75f, -75f, 75f, 75f, angle + 3f, 39f, true)
            arcTo(-34f, -34f, 34f, 34f, angle + 38f, -31f, false)
            close()
        }
        addCircle(0f, 0f, 24f, Path.Direction.CW)
    }

    override fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        val x = w * .5f
        val y = when {
            compact -> h * .5f
            openStage -> (foot + h * .115f) * .5f
            else -> min(h * .635f, foot - h * .09f)
        }
        val radius = when {
            compact -> side * .29f
            openStage -> min(side * .286f, (foot - h * .115f) * .315f)
            else -> min(side * .184f, h * .128f)
        }
        val opacity = lyricOpacity(frame, y)
        glow(canvas, x, y, radius * 2.1f, radius * 1.92f, (115f + 83f * bass + 52f * hit) * opacity)
        if (detail > 0) {
            drawWheel(canvas, outer, w * .045f, y + .14f * h, side * .24f, -t * 2.4f,
                0xC3180B13.toInt(), 0x88E96938.toInt())
            if (detail == 2) drawWheel(canvas, inner, w * .926f, y - .023f * h, side * .176f, t * 2.8f,
                0xBE180A11.toInt(), 0x77F18046)
        }

        drawScale(canvas, frame, x, y, radius, detail)
        drawWheel(canvas, outer, x, y, radius, t * 4.4f, 0xFF271417.toInt(),
            withAlpha(0xFFFFBA52.toInt(), ((155f + 100f * mid) * opacity).toInt()))
        drawWheel(canvas, inner, x, y, radius * .71f, -t * 6.5f, 0xFF813016.toInt(),
            withAlpha(0xFFFFE398.toInt(), ((180f + 75f * high) * opacity).toInt()))

        metal.color = 0xFF270F15.toInt()
        canvas.drawCircle(x, y, radius * .5f, metal)
        edge.strokeWidth = max(.6f, radius * .008f)
        edge.color = withAlpha(0xFFFFAD51.toInt(), ((124f + 128f * beat) * opacity).toInt())
        canvas.drawCircle(x, y, radius * (.42f + .04f * hit), edge)
        glow(canvas, x, y, radius * .22f, radius * .71f, (48f + 150f * hit) * opacity)
        sword(canvas, x, y - radius * .72f, radius * 1.46f, 180f, .25f + .38f * bass + .37f * hit, opacity)
    }

    private fun drawWheel(canvas: Canvas, path: Path, x: Float, y: Float, radius: Float, angle: Float,
                          fill: Int, stroke: Int) {
        val saved = canvas.save()
        canvas.translate(x, y)
        canvas.rotate(angle % 360f)
        canvas.scale(radius / 100f, radius / 100f)
        metal.color = fill
        edge.color = stroke
        edge.strokeWidth = if (compact) 1.9f else 1.1f
        canvas.drawPath(path, metal)
        canvas.drawPath(path, edge)
        if (!compact) canvas.drawCircle(0f, 0f, 82f, edge)
        canvas.restoreToCount(saved)
    }

    private fun drawScale(canvas: Canvas, frame: SpectrumFrame, x: Float, y: Float, radius: Float, detail: Int) {
        val stride = spectrumCount(detail, 1, 2, 3)
        val origin = radius * (1.052f + .025f * bass + .021f * hit)
        var n = 0
        var m = 0
        for (i in dx.indices step stride) {
            // Lows start below the hilt, higher notes fan up both sides towards the tip.
            val position = 1f - abs(i - 72) / 72f
            val energy = band(frame, position)
            val gain = radius * lyricOpacity(frame, y + dy[i] * radius * 1.35f)
            val base = origin + gain * (.065f + .06f * beat + .055f * hit)
            val end = base + gain * .38f * energy
            rays[n++] = x + dx[i] * origin
            rays[n++] = y + dy[i] * origin
            rays[n++] = x + dx[i] * end
            rays[n++] = y + dy[i] * end
            if (detail > 0 && i % 3 == 0) {
                val tip = base + gain * (.04f + .38f * max(energy, peak(frame, position)))
                tips[m++] = x + dx[i] * tip
                tips[m++] = y + dy[i] * tip
                tips[m++] = x + dx[i] * (tip + gain * .024f)
                tips[m++] = y + dy[i] * (tip + gain * .024f)
            }
        }
        val opacity = lyricOpacity(frame, y)
        edge.color = withAlpha(0xFFFF7221.toInt(), ((155f + 90f * bass) * opacity).toInt())
        edge.strokeWidth = max(.85f, radius * .028f * stride)
        canvas.drawLines(rays, 0, n, edge)
        edge.color = withAlpha(0xFFFFDB79.toInt(), ((182f + 73f * hit) * opacity).toInt())
        edge.strokeWidth = max(.65f, radius * .013f * stride)
        canvas.drawLines(rays, 0, n, edge)
        canvas.drawCircle(x, y, origin - radius * .023f, edge)
        if (m > 0) {
            edge.color = withAlpha(0xFFFFF4BC.toInt(), ((143f + 112f * high) * opacity).toInt())
            edge.strokeWidth = max(.8f, radius * .019f)
            canvas.drawLines(tips, 0, m, edge)
        }
    }
}
