package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** A pearl arch over the island. Each pair of neighbouring lights samples a different band. */
internal class SaberAvalonRenderer(bitmap: Bitmap?) : LandscapeSceneRenderer(bitmap) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = Path()
    private val rays = FloatArray(96 * 4)
    private val glints = FloatArray(96 * 4)
    private val seeds = FloatArray(384) { ((it * 0.61803398875 + .41) % 1).toFloat() }
    private val petal = Path().apply {
        moveTo(0f, 0f)
        cubicTo(-7f, -3f, -9f, -12f, -2f, -17f)
        lineTo(0f, -14f)
        cubicTo(6f, -22f, 12f, -9f, 0f, 0f)
    }
    private val gold = 0xFFFFE7A6.toInt()
    private val lilac = 0xFFD2BBFF.toInt()
    private val pink = 0xFFFFBADD.toInt()

    override fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        val center = w * .5f
        val horizon = h * .672f
        val radiusX = w * (if (openStage) .425f else .386f)
        val radiusY = h * (if (openStage) .422f else .188f)
        val shimmer = .28f + .31f * bass + .18f * beat
        glow(canvas, center, h * .626f, w * .39f, h * .113f, 0xFFFA91C8.toInt(), shimmer)
        glow(canvas, center, horizon, w * .28f, u * (6f + 11f * hit), gold, .48f + .34f * hit)
        val count = spectrumCount(detail, 96, 72, 48)
        val crown = horizon - radiusY
        arc.rewind()
        for (i in 0 until count) {
            val f = i.toFloat() / (count - 1)
            val theta = PI.toFloat() * f
            val dx = -cos(theta)
            val dy = -sin(theta)
            val x = center + dx * radiusX
            val y = horizon + dy * radiusY
            if (i == 0) arc.moveTo(x, y) else arc.lineTo(x, y)
            val energy = band(frame, abs(2f * f - 1f))
            val swell = .5f + .5f * sin(7.4f * f - 2.6f * t)
            val length = (if (openStage) 1.85f else .88f) * u *
                (6f + 37f * energy + 9f * beat + 8f * swell + if (i % 4 == 0) 14f else 0f)
            val j = i * 4
            rays[j] = x
            rays[j + 1] = y
            rays[j + 2] = x + dx * length
            rays[j + 3] = y + dy * length
            val star = (if (i % 4 == 0) 5f else 1.5f) + energy * 4f
            glints[j] = rays[j + 2] - star * u
            glints[j + 1] = rays[j + 3]
            glints[j + 2] = rays[j + 2] + star * u
            glints[j + 3] = rays[j + 3]
            if (i % 4 == 0) {
                val size = (2f + energy * 4f + 1.8f * hit) * u
                glow(canvas, x, y, 6f * size, 6f * size, lilac, .45f + .35f * energy)
                fill.color = withAlpha(gold, 226)
                canvas.drawCircle(x, y, size, fill)
            }
        }
        line.style = Paint.Style.STROKE
        line.strokeWidth = 1.65f * u
        line.color = withAlpha(gold, 208)
        canvas.drawPath(arc, line)
        line.strokeWidth = 2.25f * u
        line.color = withAlpha(lilac, (110f + 122f * mid).toInt())
        canvas.drawLines(rays, 0, count * 4, line)
        line.color = withAlpha(gold, (163f + 90f * high).toInt())
        canvas.drawLines(glints, 0, count * 4, line)
        val starY = crown - u * (if (openStage) 88f else 32f)
        glow(canvas, center, starY, 116f * u, 98f * u, pink, .52f + .41f * bass)
        glow(canvas, center, starY, 122f * u, 4f * u, gold, .98f)
        glow(canvas, center, starY, 4f * u, (54f + hit * 24f) * u, -1, .96f)
        fill.color = -1
        canvas.drawCircle(center, starY, u * (5f + 4f * beat), fill)
        // Keep the reflected flecks below the waterline, clear of the playback controls.
        line.strokeWidth = u * 1.8f
        for (i in 0 until spectrumCount(detail, 62, 38, 20)) {
            val phase = (seeds[i] + t * .26f) % 1f
            val x = w * (.14f + .72f * seeds[5 * i + 1])
            val y = horizon + h * (.016f + .096f * phase)
            val power = band(frame, i / 62f)
            val extent = u * (4f + 24f * power + 10f * bass) * (.5f + phase)
            line.color = withAlpha(if (i % 3 == 0) lilac else gold, (sin(phase * PI.toFloat()) * (55f + 131f * power)).toInt())
            canvas.drawLine(x - extent, y, x + extent, y, line)
        }
        petals(canvas, frame, detail)
    }

    private fun petals(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        for (i in 0 until spectrumCount(detail, 77, 46, 24)) {
            val seed = seeds[i * 3 + 1]
            val depth = seeds[i * 4 + 3]
            val life = (seeds[i] + t * (.042f + seed * .054f)) % 1f
            val x = w * ((seeds[i * 5 + 2] + .22f * life + .077f * sin(t * .75f + i * 3.4f)) % 1f)
            val y = h * (.085f + .70f * life)
            if (!openStage && y < h * .49f && x > w * .17f && x < w * .83f) continue
            val energy = band(frame, seed)
            val angle = t * (1.15f + depth) + i
            val scale = u * (.2f + .96f * depth * depth + .25f * high)
            val opacity = sin(life * PI.toFloat()) * (.50f + .45f * energy)
            if (detail > 0 && i % 6 == 0) glow(canvas, x, y, 32f * scale, 32f * scale, pink, opacity * .79f)
            val saved = canvas.save()
            canvas.translate(x, y)
            canvas.rotate(66f * sin(angle) + 22f)
            canvas.scale(scale * (.16f + .84f * abs(cos(angle))), scale)
            fill.color = withAlpha(if (i % 3 == 0) lilac else if (i % 3 == 1) pink else -1, (255f * opacity).toInt())
            canvas.drawPath(petal, fill)
            canvas.restoreToCount(saved)
        }
    }
}
