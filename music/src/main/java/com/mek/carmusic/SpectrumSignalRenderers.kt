package com.mek.carmusic

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 星尘爆裂 — two streams curl around the lyric area. In spectrum-only mode the same
 * seeds form a radial starburst. Absolute trajectories avoid respawn allocations and
 * runaway velocities during dense percussion.
 */
internal class StardustRenderer : ReactiveStageRenderer() {
    private val count = 400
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
        // Burst particles also need a polar transform. Spread the same light over fewer stars.
        val amount = when {
            mini -> 128
            burst -> spectrumCount(frame.detail, 256, 176, 112)
            else -> spectrumCount(frame.detail, count, 256, 160)
        }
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
        vapor.strokeWidth = ink * (if (burst) 2.05f else 1.72f)
        vapor.alpha = (130 + 78 * drive + 46 * kick).toInt()
        canvas.drawPoints(dust, 0, d, vapor)
        vapor.strokeWidth = ink * (1f + .9f * kick)
        canvas.drawLines(streaks, 0, n, vapor)
        fire.strokeWidth = ink * .78f
        fire.alpha = (93 + 67 * drive + 92 * kick).toInt()
        canvas.drawLines(glints, 0, g, fire)
        fire.strokeWidth = ink * (2.38f + 1.32f * kick)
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
