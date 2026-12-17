package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A valley of mirrored frequency bars. Only the reflections change on the planted swords. */
internal class BladeRidgeRenderer(bitmap: Bitmap?) : BladeSceneRenderer(bitmap) {
    private val bars = FloatArray(48 * 8)
    private val tips = FloatArray(48 * 8)
    private val echoes = FloatArray(48 * 8)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
    private var crestTime = -1f
    private var crestPower = 0f
    private var previousHit = 0f

    override fun layoutScene() {
        crestTime = -1f
        previousHit = 0f
    }

    override fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        val base = if (openStage) h * .72f else foot - .05f * h
        val span = min(h, w * 1.45f)
        val rise = span * if (openStage) .13f else .096f
        val center = w * .5f
        if (!reactive) crestTime = -1f
        else if (hit > .15f && hit > previousHit && t - crestTime > .23f) {
            crestTime = t
            crestPower = min(1f, .4f + .36f * bass + .5f * hit)
        }
        previousHit = hit
        val wave = (t - crestTime) * 1.85f
        val strength = lyricOpacity(frame, base - rise * .87f)
        glow(canvas, center, h * .60f, w * .54f, h * (.021f + .035f * beat),
            (67f + 84f * bass + 77f * hit) * strength)
        glow(canvas, center, base, w * .42f, u * (9f + 11f * hit), (83f + 119f * bass) * strength)

        val half = spectrumCount(detail, 48, 32, 16)
        for (i in 0 until half) {
            val d = (i + .5f) / half
            val y = base - rise * (.8f * d - .094f * sin(10f * d))
            var energy = 0f
            // Preserve isolated notes even when a power profile combines adjacent bins.
            for (j in i * 48 / half until (i + 1) * 48 / half) {
                energy = max(energy, band(frame, j / 47f))
            }
            val crest = crestPower * max(0f, 1f - abs(d - wave) * 5f)
            val length = rise * (.13f + energy * .82f + .33f * crest + hit * .09f) *
                (.77f + .23f * d) * lyricOpacity(frame, y - rise * .5f)
            val dx = d * center
            for (sign in -1..1 step 2) {
                val x = center + sign * dx
                val n = i * 8 + (sign + 1) * 2
                val lean = sign * length * .11f
                bars[n] = x
                bars[n + 1] = y
                bars[n + 2] = x + lean
                bars[n + 3] = y - length
                tips[n] = x + lean * .55f
                tips[n + 1] = y - length * .55f
                tips[n + 2] = x + lean
                tips[n + 3] = y - length - u * 2f
                if (detail > 0) {
                    echoes[n] = x
                    echoes[n + 1] = y + u * 3f
                    echoes[n + 2] = x - lean * .31f
                    echoes[n + 3] = y + length * .31f + u * 3f
                }
            }
        }
        val width = max(.9f, center * .42f / half)
        if (detail > 0) {
            stroke.color = withAlpha(0xFFFF581B.toInt(), (106f * strength).toInt())
            stroke.strokeWidth = width * .66f
            canvas.drawLines(echoes, 0, half * 8, stroke)
        }
        stroke.color = withAlpha(0xFFFF7528.toInt(), ((170f + 78f * beat) * strength).toInt())
        stroke.strokeWidth = width
        canvas.drawLines(bars, 0, half * 8, stroke)
        stroke.color = withAlpha(0xFFFFF1BC.toInt(), ((193f + 62f * high) * strength).toInt())
        stroke.strokeWidth = width * .65f
        canvas.drawLines(tips, 0, half * 8, stroke)

        // Depth comes from fixed angles and different distances from the ridge.
        if (detail > 0) {
            for (i in 0 until 7 * detail) {
                val f = fraction(i * .618034f + .19f)
                val d = abs(2f * f - 1f)
                val y = base + rise * (.46f - .81f * d)
                sword(canvas, f * w, y, rise * (.35f + .47f * fraction(i * .327f)),
                    42f * fraction(i * .75488f) - 21f, band(frame, d), .72f * strength)
            }
        }
        val y = base + .074f * span
        val height = span * if (openStage) .35f else .30f
        val light = .15f + .41f * mid + .44f * hit
        for (sign in -1..1 step 2) {
            if (detail > 0) {
                sword(canvas, center + sign * .27f * w, y, height * .54f, sign * 12f, light, .88f)
            }
            sword(canvas, center + sign * .398f * w, y, height * if (sign < 0) 1f else .91f,
                -sign * 9f, .15f + .52f * bass + .33f * hit)
        }
    }
}
