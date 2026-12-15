package com.mek.carmusic

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** 荧光示波 — a triggered PCM beam, phosphor echoes and a calibrated spectral scale. */
internal class PhosphorScopeRenderer : ReactiveStageRenderer() {
    private val grid = Path()
    private var gridWidth = -1f
    private var gridExtent = -1f
    private val ticks = FloatArray(96 * 4)
    private val trace = Path()
    private val ys = FloatArray(480)
    private val glass = Paint()
    private val graticule = pen()
    private val light = pen()
    private val core = pen()
    private val probe = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun configure(colors: LedPalette) {
        val green = colors.accent
        val white = colors.hot
        glass.shader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(withAlpha(green, 50), withAlpha(colors.secondary, 21), withAlpha(green, 0)),
            floatArrayOf(0f, .64f, 1f), Shader.TileMode.CLAMP,
        )
        graticule.color = colors.muted
        graticule.strokeWidth = ink * .62f
        light.color = green
        core.color = white
        probe.shader = RadialGradient(
            0f, 0f, 1f, intArrayOf(white, withAlpha(green, 150), withAlpha(green, 0)),
            floatArrayOf(0f, .16f, 1f), Shader.TileMode.CLAMP,
        )
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        val expanded = solo || mini
        val cy = if (expanded) 0f else halfHeight * .55f
        val extent = halfHeight * if (expanded) .9f else .42f
        val columns = if (mini) 32 else spectrumCount(frame.detail, 96, 64, 40)
        canvas.save()
        canvas.translate(0f, cy)
        canvas.save()
        canvas.scale(halfWidth * 1.24f, extent * 1.2f)
        glass.alpha = (108 + drive * 96 + hit * 51).toInt()
        canvas.drawRect(-1f, -1f, 1f, 1f, glass)
        canvas.restore()

        if (gridWidth != halfWidth || gridExtent != extent) {
            gridWidth = halfWidth
            gridExtent = extent
            grid.rewind()
            for (i in -7..7) {
                val x = halfWidth * i / 8f
                grid.moveTo(x, -extent)
                grid.lineTo(x, extent)
            }
            for (i in -3..3) {
                val y = extent * i / 3f
                grid.moveTo(-halfWidth, y)
                grid.lineTo(halfWidth, y)
            }
        }
        graticule.alpha = if (mini) 27 else 21
        canvas.drawPath(grid, graticule)
        // Tick height encodes band energy independently of the PCM trace's phase.
        for (i in 0 until columns) {
            val p = (i + .5f) / columns
            val x = halfWidth * (2f * p - 1f)
            val length = extent * (.028f + .27f * band(p)) + ink
            ticks[i * 4] = x
            ticks[i * 4 + 1] = extent
            ticks[i * 4 + 2] = x
            ticks[i * 4 + 3] = extent - length
        }
        light.strokeWidth = ink * 1.4f
        light.alpha = (85 + 96 * drive).toInt()
        canvas.drawLines(ticks, 0, columns * 4, light)

        val points = if (mini) 132 else spectrumCount(frame.detail, ys.size, 320, 192)
        buildTrace(frame, points, extent)
        light.strokeWidth = ink
        for (i in 1..spectrumCount(frame.detail, 3, 1, 0)) {
            canvas.save()
            canvas.translate(0f, i * ink * 1.15f)
            canvas.scale(1f, 1f - i * .18f)
            light.alpha = (4 - i) * 15
            canvas.drawPath(trace, light)
            canvas.restore()
        }
        light.strokeWidth = ink * (7f + 5f * hit)
        light.alpha = (28 + 29 * drive).toInt()
        if (frame.detail > 0) canvas.drawPath(trace, light)
        light.strokeWidth = ink * 2.9f
        light.alpha = (102 + 85 * drive).toInt()
        canvas.drawPath(trace, light)
        core.strokeWidth = ink * 1.16f
        core.alpha = (150 + 65 * drive + 40 * hit).toInt()
        canvas.drawPath(trace, core)

        if (live) {
            val scan = (.34f + time * .32f) % 1f
            val x = halfWidth * (2f * scan - 1f)
            val index = scan * (points - 1)
            val left = index.toInt()
            val y = ys[left] + (index - left) * (ys[min(left + 1, points - 1)] - ys[left])
            graticule.alpha = 66
            canvas.drawLine(x, -extent, x, extent, graticule)
            canvas.translate(x, y)
            val r = ink * (10f + drive * 6f + hit * 6f)
            canvas.scale(r, r)
            canvas.drawCircle(0f, 0f, 1f, probe)
        }
        canvas.restore()
    }

    private fun buildTrace(frame: SpectrumFrame, points: Int, extent: Float) {
        val data = frame.samples
        val count = if (live) frame.sampleCount.coerceIn(0, data.size) else 0
        var peak = 0f
        if (count >= 2) {
            // Trigger at a rising zero crossing, then average adjoining samples per pixel.
            // Keep the time base close to 22 ms at both 44.1 and 48 kHz.
            val span = min(count, (frame.sampleRate * .022f).toInt().coerceAtLeast(2))
            var start = count - span
            for (i in start downTo max(1, start - 360)) {
                if (data[i - 1] <= 0f && data[i] > 0f) {
                    start = i
                    break
                }
            }
            for (i in 0 until points) {
                val a = start + i * span / points
                val b = max(a + 1, start + (i + 1) * span / points)
                var sum = 0f
                for (k in a until b) {
                    val sample = data[k]
                    if (sample.isFinite()) sum += sample.coerceIn(-1f, 1f)
                }
                ys[i] = sum / (b - a)
                peak = max(peak, abs(ys[i]))
            }
        } else {
            ys.fill(0f)
        }
        val amplitude = extent * (.62f + drive * .18f + hit * .14f) / max(.18f, peak)
        trace.rewind()
        for (i in 0 until points) {
            val p = i.toFloat() / (points - 1)
            val x = halfWidth * (p * 2f - 1f)
            ys[i] *= -amplitude
            if (i == 0) trace.moveTo(x, ys[i]) else trace.lineTo(x, ys[i])
        }
    }
}

/**
 * 星尘爆裂 — two streams curl around the lyric area. In spectrum-only mode the same
 * seeds form a radial starburst. Absolute trajectories avoid respawn allocations and
 * runaway velocities during dense percussion.
 */
internal class StardustRenderer : ReactiveStageRenderer() {
    private val count = 720
    private val random = Random(17)
    private val phases = FloatArray(count) { random.nextFloat() }
    private val speeds = FloatArray(count) { .10f + random.nextFloat() * .20f }
    private val scatter = FloatArray(count) { random.nextFloat() * 2f - 1f }
    private val angles = FloatArray(count) { random.nextFloat() * 6.283185f }
    private val dust = FloatArray(count * 2)
    private val stars = FloatArray(count * 2)
    private val streaks = FloatArray(count * 4)
    private val glints = FloatArray(count / 16 * 8)
    private val nebula = Paint(Paint.ANTI_ALIAS_FLAG)
    private val vapor = pen()
    private val fire = pen()

    override fun configure(colors: LedPalette) {
        val blue = colors.accent
        val pink = colors.secondary
        val pearl = colors.hot
        nebula.shader = RadialGradient(
            0f, 0f, 1f, intArrayOf(whiteCore(pearl), withAlpha(blue, 102), withAlpha(pink, 57), withAlpha(pink, 0)),
            floatArrayOf(0f, .13f, .44f, 1f), Shader.TileMode.CLAMP,
        )
        vapor.shader = LinearGradient(
            -halfWidth, 0f, halfWidth, 0f, intArrayOf(pink, blend(pink, pearl, .49f), pearl, blue, blue),
            floatArrayOf(0f, .31f, .5f, .75f, 1f), Shader.TileMode.CLAMP,
        )
        fire.color = blend(pearl, Color.WHITE, .5f)
    }

    private fun whiteCore(color: Int) = withAlpha(blend(color, Color.WHITE, .53f), 216)

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        val burst = solo || mini
        val cy = if (burst) 0f else halfHeight * .63f
        val amount = if (mini) 224 else spectrumCount(frame.detail, count, 400, 192)
        val kick = hit * (.56f + .44f * bass)
        var d = 0
        var s = 0
        var n = 0
        var g = 0

        nebula.alpha = (87 + 104 * drive + 62 * kick).toInt()
        if (burst) {
            cloud(canvas, 0f, 0f, halfWidth * .78f, halfHeight * (.58f + .24f * kick))
        } else {
            cloud(canvas, -halfWidth * .74f, halfHeight * .38f, halfWidth * .42f, halfHeight * .65f)
            cloud(canvas, halfWidth * .74f, halfHeight * .38f, halfWidth * .42f, halfHeight * .65f)
        }
        for (i in 0 until amount) {
            val p = (phases[i] + time * speeds[i]) % 1f
            val spread = scatter[i]
            val energy = band(angles[i] * .159155f)
            val distance = p * (.78f + .16f * bass + .22f * energy + .08f * kick)
            val x: Float
            val y: Float
            if (burst) {
                val angle = angles[i] + .39f * distance + time * .045f
                x = halfWidth * cos(angle) * distance
                y = halfHeight * sin(angle) * distance
            } else {
                // Fast outer dust fans upwards, leaving the lyric column in shadow.
                val side = if (i % 2 == 0) -1f else 1f
                val lift = p * p
                val spreadY = spread * (.12f + p * .40f + .18f * energy)
                x = side * halfWidth * (.16f + p * .84f + .10f * spread + .10f * energy)
                y = cy + halfHeight * (spreadY - lift * (.84f + energy * .48f + kick * .26f))
            }
            if (abs(x) > halfWidth || abs(y) > halfHeight) continue
            if (i % 5 == 0) {
                stars[s++] = x
                stars[s++] = y
                val length = (.023f + .058f * energy + .13f * kick) * distance
                streaks[n++] = x
                streaks[n++] = y
                streaks[n++] = x * (1f - length)
                streaks[n++] = y - (y - cy) * length
            } else {
                dust[d++] = x
                dust[d++] = y
            }
            // Alternate the selected side as well as the position within each stream.
            if (i % 16 == (i / 16) % 2) {
                val size = ink * (1.4f + 3f * energy + 3.5f * kick) * (1.2f + sin(angles[i] + time * 2f))
                glints[g++] = x - size
                glints[g++] = y
                glints[g++] = x + size
                glints[g++] = y
                glints[g++] = x
                glints[g++] = y - size * .74f
                glints[g++] = x
                glints[g++] = y + size * .74f
            }
        }
        vapor.strokeWidth = ink * (6f + 2f * drive)
        vapor.alpha = (25 + drive * 20).toInt()
        if (frame.detail > 0) canvas.drawPoints(dust, 0, d, vapor)
        vapor.strokeWidth = ink * 1.38f
        vapor.alpha = (130 + 78 * drive + 46 * kick).toInt()
        canvas.drawPoints(dust, 0, d, vapor)
        vapor.strokeWidth = ink * (1f + .9f * kick)
        canvas.drawLines(streaks, 0, n, vapor)
        fire.strokeWidth = ink * .78f
        fire.alpha = (93 + 67 * drive + 92 * kick).toInt()
        canvas.drawLines(glints, 0, g, fire)
        fire.strokeWidth = ink * (1.89f + 1.24f * kick)
        fire.alpha = (170 + drive * 50 + kick * 34).toInt()
        canvas.drawPoints(stars, 0, s, fire)
    }

    private fun cloud(canvas: Canvas, x: Float, y: Float, rx: Float, ry: Float) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(rx, ry)
        canvas.drawCircle(0f, 0f, 1f, nebula)
        canvas.restore()
    }
}
