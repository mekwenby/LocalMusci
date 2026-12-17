package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 苍蓝投影 — bass at the center, with successive pitches fanning out on alternating sides. */
internal class BladeProjectionRenderer(bitmap: Bitmap?) : BladeSceneRenderer(bitmap, blue = true) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val bars = FloatArray(48 * 4)
    private val caps = FloatArray(48 * 4)
    private val reflections = FloatArray(48 * 4)
    private val charges = FloatArray(9)

    override fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        val pairs = spectrumCount(detail, 4, 3, 2)
        val span = min(h, w * 1.5f)
        val base = if (openStage) h * .79f else foot
        val rise = span * if (openStage) .14f else .095f
        val unit = max(.6f, side / 420f)
        drawArc(canvas, frame, detail, pairs, base, rise, unit)

        // Paint the outer projections first so the central blade stays in front.
        for (slot in pairs * 2 downTo 0) {
            val distance = ((slot + 1) / 2).toFloat() / pairs
            val d = if (slot % 2 == 0) distance else -distance
            val charge = charges[slot]
            val x = w * (.5f + d * .43f)
            val bob = sin(slot * 2.3f + t * 1.5f) * .016f + hit * .014f
            val y = base - rise * d * d - span * bob
            val size = if (slot == 0) .36f else .28f - .112f * distance + .024f * sin(slot * 1.8f)
            val length = span * size * if (openStage) 1f else .71f
            val visibility = lyricOpacity(frame, y - length * .73f)
            val energy = min(1f, .1f + charge * .92f + hit * .28f)

            val saved = canvas.save()
            canvas.translate(x, y)
            canvas.rotate(d * 6.5f)
            if (detail > 0) {
                glow(canvas, 0f, -length * .42f, length * .16f, length * .66f,
                    (28f + 85f * charge + 40f * hit) * visibility)
                stroke.color = withAlpha(0xFF72EEFF.toInt(), ((65f + 130f * charge) * visibility).toInt())
                stroke.strokeWidth = unit * .72f
                for (j in 0 until detail * 2) {
                    val offset = (if (j % 2 == 0) -1f else 1f) * length * (.052f + .014f * j)
                    val z = (t * .38f + slot * .37f + j * .25f) % 1f
                    val start = -length * z
                    canvas.drawLine(offset, start, offset, start - length * (.032f + energy * .05f), stroke)
                }
            }
            glow(canvas, 0f, 0f, length * .26f, unit * (2f + beat * 2f),
                (80f + 155f * energy) * lyricOpacity(frame, y))
            sword(canvas, 0f, 0f, length, 0f, energy, (.73f + .27f * energy) * visibility)
            canvas.restoreToCount(saved)
        }
    }

    private fun drawArc(
        canvas: Canvas, frame: SpectrumFrame, detail: Int, pairs: Int, base: Float, rise: Float, unit: Float,
    ) {
        val half = spectrumCount(detail, 24, 16, 12)
        val perBar = 48 / half
        val center = base - rise * .32f
        val strength = lyricOpacity(frame, center - rise * .55f)
        charges.fill(0f)
        for (i in 0 until half) {
            val d = i / (half - 1f)
            var amplitude = 0f
            var held = 0f
            // Pool all 48 analyzer bins even in the lowest power profile, including isolated peaks.
            for (j in 0 until perBar) {
                val index = i * perBar + j
                val value = band(frame, index / 47f)
                val slot = index * (pairs * 2 + 1) / 48
                charges[slot] = max(charges[slot], value)
                amplitude = max(amplitude, value)
                if (detail > 0) held = max(held, peak(frame, index / 47f))
            }
            val y = center - rise * .86f * d * d
            val extent = rise * (.06f + .36f * amplitude + .07f * hit)
            val cap = y - extent - 3f * unit - rise * .18f * max(0f, held - amplitude)
            val dx = w * (.03f + .45f * d)
            for (sideIndex in 0..1) {
                val x = if (sideIndex == 0) w * .5f - dx else w * .5f + dx
                val n = i * 8 + sideIndex * 4
                vertical(bars, n, x, y - extent, y + unit * 2f)
                vertical(caps, n, x, cap, cap - 1.5f * unit)
                if (detail > 0) vertical(reflections, n, x, y + 6f * unit, y + 6f * unit + extent * .42f)
            }
        }
        val count = half * 8
        if (detail > 0) {
            stroke.color = withAlpha(0xFF2C9AFF.toInt(), (111f * strength).toInt())
            stroke.strokeWidth = unit
            canvas.drawLines(reflections, 0, count, stroke)
        }
        stroke.color = withAlpha(0xFF47C8FF.toInt(), (225f * strength).toInt())
        stroke.strokeWidth = 1.45f * unit
        canvas.drawLines(bars, 0, count, stroke)
        stroke.color = withAlpha(0xFFD2FFFF.toInt(), (252f * strength).toInt())
        stroke.strokeWidth = 1.8f * unit
        canvas.drawLines(caps, 0, count, stroke)
    }

    private fun vertical(lines: FloatArray, start: Int, x: Float, top: Float, bottom: Float) {
        lines[start] = x
        lines[start + 1] = top
        lines[start + 2] = x
        lines[start + 3] = bottom
    }
}
