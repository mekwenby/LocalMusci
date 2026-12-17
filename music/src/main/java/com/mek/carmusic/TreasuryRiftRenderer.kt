package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/** 天地乖离. Three counter-rotating drums split the horizon, with a separate band range on each. */
internal class TreasuryRiftRenderer(bitmap: Bitmap?) : LandscapeSceneRenderer(bitmap) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.BEVEL
    }
    private val shape = Path()
    private val sparks = FloatArray(97 * 4)
    private val seeds = FloatArray(512) { i ->
        val value = sin(i * 45.123f + 53f) * 372.8f
        value - floor(value)
    }
    private val radii = floatArrayOf(116f, 159f, 131f)
    private val speed = floatArrayOf(.64f, -.43f, .56f)
    private val frequencies = floatArrayOf(.66f, .10f, .34f)
    private val tint = Paint().apply {
        shader = LinearGradient(0f, 0f, 0f, 1f, intArrayOf(0x5527001B, 0x86200514.toInt(),
            0x9047071A.toInt(), 0x20130419), null, Shader.TileMode.CLAMP)
    }
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(-76f, 0f, 76f, 0f, intArrayOf(0xFF94000B.toInt(), 0xFFFF1100.toInt(),
            0xFFFFF5A9.toInt(), 0xFFFF1100.toInt(), 0xFF94000B.toInt()), null, Shader.TileMode.CLAMP)
    }
    private val metal = Array(3) { j ->
        val radius = radii[j] + 4f
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(-radius, 0f, radius, 0f, intArrayOf(0xFFFF9E3E.toInt(), 0xFF45141D.toInt(),
                0xFF0C0614.toInt(), 0xFF361222.toInt(), 0xFF100819.toInt(), 0xFF0E0514.toInt(),
                0xFFB54723.toInt()), null, Shader.TileMode.CLAMP)
        }
    }
    private val shard = Path().apply {
        moveTo(-1f, -.7f); lineTo(.15f, -1.2f); lineTo(1f, .16f); lineTo(-.44f, .85f); close()
    }
    private val bevel = Path().apply {
        moveTo(1f, .16f); lineTo(-.44f, .85f); lineTo(-1f, -.7f); lineTo(-.34f, .51f); close()
    }

    override fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        val cy = when {
            compact -> h * .5f
            openStage -> (foot + h * .215f) * .5f
            else -> min(h * .6525f, foot - h * .055f)
        }
        val zoom = if (openStage || compact) 2.05f else 1f
        val background = canvas.save()
        canvas.scale(w, h)
        canvas.drawRect(0f, 0f, 1f, 1f, tint)
        canvas.restoreToCount(background)

        val saved = canvas.save()
        canvas.translate(w * .5f, cy)
        glow(canvas, 0f, 0f, .73f * w, 272f * u * zoom, 0xFFAC0024.toInt(), .78f)
        glow(canvas, 0f, 0f, .83f * w, (112f + 65f * bass) * u * zoom, 0xFFFF0D16.toInt(), .82f)
        glow(canvas, 0f, 0f, .5f * w, (23f + 30f * hit + 20f * beat) * u, 0xFFFF9D52.toInt(), .96f)
        faults(canvas, frame, detail, -1)
        faults(canvas, frame, detail, 1)
        val drums = canvas.save()
        canvas.scale(u * zoom, u * zoom)
        canvas.rotate(-7.2f + 1.38f * sin(t * .65f))
        canvas.drawRect(-76f, -69f, 76f, 72f, core)
        glow(canvas, 0f, 0f, 33f, if (openStage) 290f else 174f, 0xFFFFCF56.toInt(), .71f)
        for (j in 2 downTo 0) drum(canvas, frame, detail, j)
        glow(canvas, 0f, -86f, 116f, 24f, 0xFFFF3818.toInt(), .67f)
        glow(canvas, 0f, -86f, 4f, if (openStage) 278f else 79f, 0xFFFF7728.toInt(), .85f)
        glow(canvas, 0f, -86f, 72f, 2f, 0xFFFFF4A0.toInt(), 1f)
        canvas.restoreToCount(drums)

        var n = 0
        for (i in 0 until spectrumCount(detail, 97, 54, 18)) {
            val drift = seeds[i + 5]
            val life = (t * (.21f + .21f * drift) + seeds[i + 202]) % 1f
            val x = w * (seeds[i] - .5f) + life * 31f * u
            val y = u * (100f - life * (if (openStage || abs(x) > w * .37f) 510f else 238f))
            sparks[n++] = x
            sparks[n++] = y
            sparks[n++] = x + (2f + beat * 3f) * drift * u
            sparks[n++] = y - (2f + 10f * drift * high) * u
        }
        line.color = 0xBBFFD579.toInt()
        line.strokeWidth = 1.4f * u
        canvas.drawLines(sparks, 0, n, line)
        canvas.restoreToCount(saved)
    }

    // Only the outside branch climbs past the lyric line.
    private fun faults(canvas: Canvas, frame: SpectrumFrame, detail: Int, direction: Int) {
        val saved = canvas.save()
        canvas.scale(direction.toFloat(), 1f)
        glow(canvas, .48f * w, -.217f * h, .133f * w, .425f * h, 0xFFFF003B.toInt(), .37f)
        for (j in 0 until spectrumCount(detail, 4, 3, 2)) {
            shape.rewind()
            shape.moveTo(0f, 0f)
            val slope = when (j) { 0 -> -66f; 1 -> 42f; 2 -> -130f; else -> -35f }
            for (i in 1..42) {
                val seed = 91 * j + i + 13 * direction + 18
                val x = w * (.533f * i / 42f + .029f * seeds[seed])
                val y = u * (37f * (seeds[seed + 7] - .5f) + sin(t * 1.2f - i * .4f + j) * 9f + slope * i / 42f)
                shape.lineTo(x, y)
                if (j == 2 && i == 30) {
                    for (k in 0..22) {
                        val dx = .133f * k / 22f + .068f * seeds[k + 17 * direction + 18] - .028f
                        shape.lineTo(x + w * dx, y + h * (.029f * seeds[k + 7] - .019f * k))
                    }
                    break
                }
            }
            if (detail > 0) stroke(canvas, 0x44E60023, 14f * u)
            stroke(canvas, 0x88FF3016.toInt(), (5f + hit * 5f) * u)
            stroke(canvas, if (j == 2) 0xAAFF5056.toInt() else 0xFFFFBE82.toInt(), (.75f + band(frame, .2f * j) * 1.65f) * u)
        }

        for (i in 0 until spectrumCount(detail, 33, 18, 7)) {
            val k = i + 41 * (direction + 1)
            val seed = seeds[k]
            val life = (t * (.045f + .048f * seed) + seeds[k + 72]) % 1f
            val energy = band(frame, seed)
            val base = w * (.144f + .362f * seeds[k + 31])
            val x = base + sin(life * 6.283f) * 20f * u
            val y = u * (69f - life * (if (openStage || base > w * .385f) 525f else 190f) - 16f * energy)
            val radius = (2f + 19f * seed * seed * seed) * sin(3.141593f * life) * u
            if (radius < .35f) continue
            val state = canvas.save()
            canvas.translate(x, y)
            canvas.rotate(21.77f * sin(t + seed * 44f) - 28.65f)
            canvas.scale(radius, radius)
            fill.color = 0xFF150714.toInt()
            canvas.drawPath(shard, fill)
            fill.color = if (energy > .58f) 0xFFFFBB63.toInt() else 0xFFFA3813.toInt()
            canvas.drawPath(bevel, fill)
            canvas.restoreToCount(state)
        }
        canvas.restoreToCount(saved)
    }

    private fun stroke(canvas: Canvas, color: Int, width: Float) {
        line.color = color
        line.strokeWidth = width
        canvas.drawPath(shape, line)
    }

    private fun drum(canvas: Canvas, frame: SpectrumFrame, detail: Int, j: Int) {
        val energy = band(frame, frequencies[j])
        val r = radii[j] + energy * 4f
        val half = if (j == 1) 22f else 17f
        val depth = .154f * r
        val angle = t * speed[j] + j + .029f * beat
        val saved = canvas.save()
        canvas.translate(0f, (j - 1) * (65f + 7f * bass + 3f * beat))
        shape.rewind()
        shape.arcTo(-r, half - depth, r, half + depth, 0f, 180f, true)
        shape.arcTo(-r, -half - depth, r, -half + depth, 180f, -180f, false)
        shape.close()
        canvas.drawPath(shape, metal[j])
        stroke(canvas, 0xFFFFA93C.toInt(), 1.1f)
        fill.color = 0xFF340616.toInt()
        canvas.drawOval(-r, -half - depth, r, -half + depth, fill)
        line.color = 0xFFFFBA59.toInt()
        line.strokeWidth = 1.6f
        canvas.drawOval(-r, -half - depth, r, -half + depth, line)
        fill.color = 0xFF120316.toInt()
        canvas.drawOval(-r * .89f, -half - depth * .86f, r * .89f, -half + depth * .86f, fill)
        line.color = 0xFFEB271B.toInt()
        canvas.drawOval(-r * .89f, -half - depth * .86f, r * .89f, -half + depth * .86f, line)
        fill.color = 0xFF930112.toInt()
        canvas.drawOval(-r * .65f, -half - depth * .66f, r * .65f, -half + depth * .66f, fill)
        canvas.drawOval(-r * .51f, -half - depth * .52f, r * .51f, -half + depth * .52f, core)
        shape.rewind()
        for (edge in -1..1 step 2) {
            val y = edge * (half - 3.6f)
            shape.arcTo(-r, y - depth, r, y + depth, 0f, 180f, true)
        }
        stroke(canvas, 0xFFE80411.toInt(), 3.8f)
        stroke(canvas, 0xFFFFD589.toInt(), .81f)

        // Project each frequency strip onto the visible half of the cylinder.
        val n = spectrumCount(detail, 48, 36, 24)
        val step = 6.2831853f / n
        for (i in 0 until n) {
            val a = i * step + angle
            val z = cos(a)
            if (z <= 0f) continue
            val e = band(frame, (i + j * n) / (3f * n))
            val height = (.17f + .8f * e) * (half - 4f)
            val x = r * sin(a)
            val y = depth * z
            val dx = r * z * step
            val dy = -depth * sin(a) * step
            shape.rewind()
            shape.moveTo(x - .43f * dx, y - .43f * dy - height)
            shape.lineTo(x + .25f * dx, y + .25f * dy - height)
            shape.lineTo(x + .44f * dx, y + .44f * dy)
            shape.lineTo(x + .44f * dx, y + .44f * dy + height)
            shape.lineTo(x - .25f * dx, y - .25f * dy + height)
            shape.lineTo(x - .43f * dx, y - .43f * dy + height * .6f)
            shape.lineTo(x + .08f * dx, y + height * .6f)
            shape.lineTo(x - .18f * dx, y - .18f * dy)
            shape.close()
            fill.color = when {
                e > .74f -> 0xFFFF9F32.toInt()
                e > .4f -> 0xFFFF270C.toInt()
                else -> 0xFF8D0B19.toInt()
            }
            canvas.drawPath(shape, fill)
            line.color = 0xFFFFD478.toInt()
            line.strokeWidth = .5f + z * e * 1.7f
            canvas.drawLine(x - .38f * dx, y - .38f * dy - height, x + .2f * dx, y + .2f * dy - height, line)
            if (detail > 0 && i % 4 == 0) {
                line.strokeWidth = 1.2f * z
                canvas.drawLine(x - .5f * dx, y - half + 2f, x - .5f * dx, y + half - 2f, line)
            }
        }
        val x = r * sin(angle + .9f)
        val glint = half + depth * abs(cos(angle + .9f))
        glow(canvas, x, glint, 80f, 5f + beat * 4f, 0xFFFF2507.toInt(), 1f)
        glow(canvas, x, glint, 33f, 2f, 0xFFFFF491.toInt(), .99f)
        glow(canvas, x, glint, 2f, 12f + 12f * energy, 0xFFFFF1C2.toInt(), .87f)
        canvas.restoreToCount(saved)
    }
}
