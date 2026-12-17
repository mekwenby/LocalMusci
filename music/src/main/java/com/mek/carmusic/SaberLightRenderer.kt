package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlin.math.max
import kotlin.math.sin

/** 圣剑解放. The same bands climb the outer edges with lyrics and converge on the blade in solo. */
internal class SaberLightRenderer(bitmap: Bitmap?) : LandscapeSceneRenderer(bitmap) {
    private val amber = 0xFFFFAD21.toInt()
    private val gold = 0xFFFFDE71.toInt()
    private val ivory = 0xFFFFFFD9.toInt()
    private val cobalt = 0xFF1346AE.toInt()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val gilt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, -49f, 0f, 30f, intArrayOf(
            ivory, 0xFFC67C11.toInt(), gold, ivory, 0xFFAE5509.toInt(), gold,
        ), null, Shader.TileMode.CLAMP)
    }
    private val steel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(-22f, 0f, 22f, 0f, intArrayOf(
            amber, ivory, 0xFFFFE792.toInt(), 0xFFFFFFFF.toInt(), ivory, gold, amber,
        ), floatArrayOf(0f, .09f, .48f, .5f, .75f, .93f, 1f), Shader.TileMode.CLAMP)
    }
    private val blue = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(-13f, 0f, 13f, 0f, intArrayOf(
            0xFF071335.toInt(), 0xFF386DEE.toInt(), cobalt, 0xFF080F37.toInt(),
        ), null, Shader.TileMode.CLAMP)
    }
    private val blade = Path().apply {
        moveTo(0f, -500f); lineTo(19f, -439f); lineTo(22f, -76f); lineTo(28f, -58f)
        lineTo(21f, -15f); lineTo(-21f, -15f); lineTo(-28f, -58f); lineTo(-22f, -76f)
        lineTo(-19f, -439f); close()
    }
    private val wing = Path().apply {
        moveTo(0f, -35f); quadTo(44f, -5f, 88f, -29f)
        lineTo(121f, -58f); lineTo(115f, -29f); lineTo(95f, -11f)
        lineTo(118f, -15f); lineTo(91f, 6f); lineTo(77f, 5f); lineTo(84f, 14f)
        quadTo(48f, 6f, 27f, 15f); lineTo(0f, 33f); close()
    }
    private val inlay = Path().apply {
        moveTo(11f, -19f); quadTo(53f, -2f, 102f, -29f)
        lineTo(80f, -8f); lineTo(95f, -9f); lineTo(80f, 0f)
        quadTo(43f, -4f, 18f, 11f); close()
    }
    private val bevel = Path().apply {
        moveTo(19f, -24f); quadTo(62f, -7f, 91f, -28f)
        lineTo(115f, -50f); lineTo(92f, -21f); quadTo(54f, -1f, 19f, -24f)
    }
    private val crest = Path().apply {
        moveTo(0f, -62f); lineTo(13f, -25f); lineTo(33f, -6f); lineTo(0f, 35f)
        lineTo(-33f, -6f); lineTo(-13f, -25f); close()
    }
    private val gem = Path().apply {
        moveTo(0f, -33f); lineTo(17f, -6f); lineTo(0f, 22f); lineTo(-17f, -6f); close()
    }
    private val stream = Path()
    private val flecks = Path()
    private val reflections = FloatArray(96 * 4)
    private val bands = FloatArray(48)
    private val seeds = FloatArray(256) { (it * .618034f + .21f) % 1f }

    override fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        for (i in bands.indices) bands[i] = band(frame, i / 47f)
        val cx = .5f * w
        val lake = .655f * h
        val guard = if (openStage) lake - .052f * h else lake
        val tip = if (openStage) .108f * h else .285f * h
        drawWater(canvas, lake, detail)
        glow(canvas, cx, guard, w * .47f, h * .125f, amber, .22f + .35f * beat)
        glow(canvas, cx, guard, w * .4f, u * (8f + 10f * hit), gold, .83f)
        if (openStage) {
            val radius = u * (90f + 82f * bass + 30f * hit)
            glow(canvas, cx, h * .31f, radius, h * .5f, amber, .67f + .33f * beat)
            glow(canvas, cx, h * .28f, radius * .47f, h * .48f, gold, .96f)
            glow(canvas, cx, h * .25f, u * (12f + 20f * hit), h * .46f, ivory, 1f)
        }
        drawStreams(canvas, guard, detail)
        drawMotes(canvas, guard, detail)
        val reach = guard - tip
        glow(canvas, cx, guard - reach * .5f, 67f * u, reach * .78f, gold, .84f)
        val saved = canvas.save()
        canvas.translate(cx, guard)
        canvas.scale(if (openStage) 1.2f * u else .78f * u, reach / 500f)
        canvas.drawPath(blade, steel)
        line.color = ivory
        line.strokeWidth = 1.55f
        canvas.drawPath(blade, line)
        canvas.restoreToCount(saved)
        glow(canvas, cx, tip, (83f + 100f * beat) * u, 3.5f * u, ivory, .96f)
        glow(canvas, cx, tip, 4f * u, (if (openStage) 32f + 49f * beat else 12f) * u, ivory, .94f)
        drawHilt(canvas, cx, guard)
    }

    private fun drawHilt(canvas: Canvas, x: Float, y: Float) {
        val save = canvas.save()
        canvas.translate(x, y)
        val scale = u * (if (openStage) 1.29f else .74f)
        canvas.scale(scale, scale)
        canvas.drawRoundRect(-13f, 7f, 13f, 111f, 6f, 6f, gilt)
        canvas.drawRect(-10f, 18f, 10f, 104f, blue)
        line.color = gold
        line.strokeWidth = 1.8f
        for (i in 0..5) {
            val top = 27f + i * 13f
            canvas.drawLine(-10f, top, 10f, top + 8f, line)
            canvas.drawLine(10f, top, -10f, top + 8f, line)
        }
        canvas.drawOval(-17f, 100f, 17f, 128f, gilt)
        canvas.drawCircle(0f, 113f, 8.5f, blue)
        for (i in 0..1) {
            if (i == 1) canvas.scale(-1f, 1f)
            canvas.drawPath(wing, gilt)
            line.color = ivory
            line.strokeWidth = 1.2f
            canvas.drawPath(wing, line)
            ink.color = cobalt
            canvas.drawPath(inlay, ink)
            ink.color = ivory
            canvas.drawPath(bevel, ink)
            line.color = gold
            canvas.drawLine(26f, -3f, 67f, -8f, line)
            canvas.drawCircle(64f, -8f, 2.2f, ink)
            glow(canvas, 118f, -55f, 27f, 3f, ivory, .35f + .65f * hit)
        }
        canvas.drawPath(crest, gilt)
        canvas.drawPath(gem, blue)
        line.color = ivory
        canvas.drawPath(gem, line)
        glow(canvas, 0f, -6f, 14f, 19f, 0xFF45DFFF.toInt(), .51f + .49f * beat)
        glow(canvas, 0f, -6f, 3f, 14f, ivory, .64f + .36f * hit)
        glow(canvas, 0f, -6f, 11f, 2f, ivory, .93f)
        canvas.restoreToCount(save)
    }

    // Bend the light around the lyric column within the first fifth of its ascent.
    private fun spread(p: Float): Float {
        val q = 1f - p
        return if (openStage) .09f + .91f * p else 1f - q * q * q * q * q * q * q * q
    }

    private fun drawStreams(canvas: Canvas, guard: Float, detail: Int) {
        val count = spectrumCount(detail, 48, 24, 12)
        val group = bands.size / count
        val top = if (openStage) .6f * h else .55f * h
        for (i in 0 until count) {
            var e = 0f
            for (j in 0 until group) e = max(e, bands[i * group + j])
            val direction = if (i % 2 == 0) -1f else 1f
            val f = (i / 2 + .5f) / (count / 2)
            val extent = w * direction * (if (openStage) .055f + .45f * f else .37f + .14f * f)
            val length = .15f + .63f * e + .12f * beat + .08f * sin(t * 1.7f + i)
            stream.rewind()
            stream.moveTo(.5f * w, guard)
            for (j in 1..18) {
                val p = j * length / 18f
                stream.lineTo(.5f * w + extent * spread(p), guard - top * p)
            }
            if (detail > 0) {
                line.strokeWidth = u * (6f + 11f * e)
                line.color = withAlpha(amber, (9f + 24f * e).toInt())
                canvas.drawPath(stream, line)
            }
            line.strokeWidth = u * (.65f + 1.7f * e)
            line.color = withAlpha(if (i % 3 == 0) ivory else gold, (42f + 146f * e).toInt())
            canvas.drawPath(stream, line)
            val x = .5f * w + extent * spread(length)
            val y = guard - top * length
            glow(canvas, x, y, 6f * u, (8f + 22f * e) * u, gold, .32f + e * .68f)
            ink.color = ivory
            canvas.drawCircle(x, y, u * (1f + 2f * e), ink)
        }
    }

    private fun drawMotes(canvas: Canvas, guard: Float, detail: Int) {
        flecks.rewind()
        for (i in 0 until spectrumCount(detail, 160, 84, 38)) {
            val e = bands[i % 48]
            val p = (seeds[i] + t * (.085f + .17f * seeds[i * 7 % 251])) % 1f
            val lateral = seeds[i * 19 % 253]
            val f = if (openStage) .035f + .44f * lateral else .35f + .15f * lateral
            val x = w * (.5f + (if (i % 2 == 0) f else -f) * spread(p)) + 13f * u * sin(t + i)
            val y = guard - p * .57f * h
            val r = u * (.8f + 2.8f * e) * sin(p * 3.14159f)
            val length = r * (1.5f + 3f * high)
            flecks.moveTo(x, y - length); flecks.lineTo(x + r, y)
            flecks.lineTo(x, y + length); flecks.lineTo(x - r, y); flecks.close()
        }
        ink.color = withAlpha(ivory, (175f + 80f * high).toInt())
        canvas.drawPath(flecks, ink)
    }

    private fun drawWater(canvas: Canvas, lake: Float, detail: Int) {
        val cx = w * .5f
        glow(canvas, cx, lake + h * .065f, w * (.1f + .08f * bass), h * .17f, amber, .34f + .3f * beat)
        glow(canvas, cx, lake, .49f * w, 12f * u, ivory, .55f + .34f * hit)
        for (i in 0 until spectrumCount(detail, 6, 4, 2)) {
            val p = (t * .18f + i * .167f) % 1f
            val rx = w * (.075f + .41f * p + .025f * bass)
            val ry = h * (.009f + .047f * p)
            val y = lake + ry + h * .041f * p
            line.color = withAlpha(gold, ((1f - p) * (73f + 110f * bass)).toInt())
            line.strokeWidth = u * (.8f + p + 1.7f * bass)
            canvas.drawArc(cx - rx, y - ry, cx + rx, y + ry, 8f, 164f, false, line)
        }
        val count = spectrumCount(detail, 96, 60, 32)
        for (i in 0 until count) {
            val p = i.toFloat() / count
            val phase = t * 2.7f + 24f * p
            val x = cx + w * (.035f + .148f * p) * (seeds[i] - .5f) + u * 15f * sin(phase)
            val y = lake + .215f * h * p + u * 4f * bass * sin(phase + i)
            val r = u * (7f + 31f * seeds[2 * i] + 26f * bands[i % 8] + 8f * sin(phase + i))
            reflections[4 * i] = x - r
            reflections[4 * i + 1] = y
            reflections[4 * i + 2] = x + r
            reflections[4 * i + 3] = y
        }
        line.color = withAlpha(gold, (62f + 98f * bass).toInt())
        line.strokeWidth = (1.6f + 1.2f * beat) * u
        canvas.drawLines(reflections, 0, count * 4, line)
    }
}
