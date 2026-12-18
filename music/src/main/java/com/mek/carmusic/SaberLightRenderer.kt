package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** 圣剑解放. The same bands climb the outer edges with lyrics and converge on the blade in solo. */
internal class SaberLightRenderer(bitmap: Bitmap?) : LandscapeSceneRenderer(bitmap) {
    private companion object {
        const val MAX_SEGMENTS = 13
    }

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
    // Sample the narrow core and the amber halo together across each ribbon.
    private val beam = Paint().apply {
        shader = LinearGradient(-1f, 0f, 1f, 0f, intArrayOf(
            0x00FFAD21, 0x48FFC45C, Color.WHITE, Color.WHITE, 0x48FFC45C, 0x00FFAD21,
        ), floatArrayOf(0f, .40f, .46f, .54f, .60f, 1f), Shader.TileMode.CLAMP)
    }
    private val fineBeam = Paint().apply {
        shader = LinearGradient(-1f, 0f, 1f, 0f, intArrayOf(0x00FFFFFF, Color.WHITE, Color.WHITE, 0x00FFFFFF),
            floatArrayOf(0f, .28f, .72f, 1f), Shader.TileMode.CLAMP)
    }
    private val flare = Paint().apply {
        shader = RadialGradient(0f, 0f, 1f, gold, withAlpha(gold, 0), Shader.TileMode.CLAMP)
    }
    private val bands = FloatArray(48)
    private val streams = LightQuads(bands.size * MAX_SEGMENTS)
    private val tips = LightQuads(bands.size)
    private val dots = FloatArray(bands.size * 3)
    private val flecks = LightQuads(160)
    private val reflections = FloatArray(96 * 4)
    private val seeds = FloatArray(256) { (it * .618034f + .21f) % 1f }

    override fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        for (i in bands.indices) bands[i] = band(frame, i.toFloat() / bands.lastIndex)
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
        val count = spectrumCount(detail, bands.size, 24, 12)
        val group = bands.size / count
        val top = if (openStage) .6f * h else .55f * h
        val cx = .5f * w
        for (i in 0 until count) {
            var e = 0f
            for (j in 0 until group) e = max(e, bands[i * group + j])
            val direction = if (i % 2 == 0) -1f else 1f
            val f = (i / 2 + .5f) / (count / 2)
            val extent = w * direction * (if (openStage) .055f + .45f * f else .37f + .14f * f)
            val length = .15f + .63f * e + .12f * beat + .08f * sin(t * 1.7f + i)
            val radius = u * if (detail > 0) 3f + 5.5f * e else .5f + 1.25f * e
            val color = withAlpha(if (i % 3 == 0) ivory else gold, (42f + 146f * e).toInt())
            addStream(cx, guard, top, extent, length, radius, color)
            val x = cx + extent * spread(length)
            val y = guard - top * length
            val rx = 6f * u
            val ry = (8f + 22f * e) * u
            tips.add(x - rx, y - ry, x + rx, y - ry, x - rx, y + ry, x + rx, y + ry,
                withAlpha(Color.WHITE, (82f + e * 173f).toInt()))
            dots[i * 3] = x
            dots[i * 3 + 1] = y
            dots[i * 3 + 2] = u * (1f + 2f * e)
        }
        streams.draw(canvas, if (detail > 0) beam else fineBeam)
        tips.draw(canvas, flare)
        ink.color = ivory
        for (i in 0 until count) {
            canvas.drawCircle(dots[i * 3], dots[i * 3 + 1], dots[i * 3 + 2], ink)
        }
    }

    // In solo the fan is straight after its first bend. In lyric mode the curve is
    // nearly vertical past p=.6, so keep the first twelve bends fixed as the tip travels.
    private fun addStream(cx: Float, guard: Float, top: Float, extent: Float, length: Float,
                          radius: Float, color: Int) {
        var x = cx
        var y = guard
        var dx = 0f
        var dy = 0f
        for (j in 1..MAX_SEGMENTS) {
            val p = when {
                openStage -> if (j == 1) length / 18f else length
                j == MAX_SEGMENTS -> length
                else -> minOf(length, j * .05f)
            }
            val nextX = cx + extent * spread(p)
            val nextY = guard - top * p
            val vx = nextX - x
            val vy = nextY - y
            // Share the normal at each bend. Keep a very short tip parallel to the
            // previous edge so the two triangles cannot fold over as it grows.
            val distanceSq = vx * vx + vy * vy
            var nx = dx
            var ny = dy
            if (distanceSq > radius * radius || j == 1) {
                val scale = radius / sqrt(distanceSq)
                nx = -vy * scale
                ny = vx * scale
            }
            if (j == 1) { dx = nx; dy = ny }
            streams.add(x - dx, y - dy, x + dx, y + dy,
                nextX - nx, nextY - ny, nextX + nx, nextY + ny, color)
            x = nextX
            y = nextY
            dx = nx
            dy = ny
            if (p == length) break
        }
    }

    private fun drawMotes(canvas: Canvas, guard: Float, detail: Int) {
        val color = withAlpha(ivory, (175f + 80f * high).toInt())
        for (i in 0 until spectrumCount(detail, 160, 84, 38)) {
            val e = bands[i % bands.size]
            val p = (seeds[i] + t * (.085f + .17f * seeds[i * 7 % 251])) % 1f
            val lateral = seeds[i * 19 % 253]
            val f = if (openStage) .035f + .44f * lateral else .35f + .15f * lateral
            val x = w * (.5f + (if (i % 2 == 0) f else -f) * spread(p)) + 13f * u * sin(t + i)
            val y = guard - p * .57f * h
            val r = u * (.8f + 2.8f * e) * sin(p * 3.14159f)
            val length = r * (1.5f + 3f * high)
            flecks.add(x, y - length, x + r, y, x - r, y, x, y + length, color)
        }
        ink.color = Color.WHITE
        flecks.draw(canvas, ink)
    }

    // Four vertices per patch. The index and shader-coordinate patterns never change.
    private class LightQuads(capacity: Int) {
        private val xy = FloatArray(capacity * 8)
        private val colors = IntArray(capacity * 4)
        private val uv = FloatArray(xy.size)
        private val indices = ShortArray(capacity * 6)
        private var size = 0

        init {
            val corners = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
            val triangles = intArrayOf(0, 1, 2, 2, 1, 3)
            for (i in 0 until capacity) {
                corners.copyInto(uv, i * 8)
                for (j in triangles.indices) indices[i * 6 + j] = (i * 4 + triangles[j]).toShort()
            }
        }

        fun add(x0: Float, y0: Float, x1: Float, y1: Float,
                x2: Float, y2: Float, x3: Float, y3: Float, color: Int) {
            val k = size * 8
            xy[k] = x0; xy[k + 1] = y0
            xy[k + 2] = x1; xy[k + 3] = y1
            xy[k + 4] = x2; xy[k + 5] = y2
            xy[k + 6] = x3; xy[k + 7] = y3
            colors.fill(color, size * 4, size * 4 + 4)
            size++
        }

        fun draw(canvas: Canvas, paint: Paint) {
            canvas.drawVertices(Canvas.VertexMode.TRIANGLES, size * 8, xy, 0,
                uv, 0, colors, 0, indices, 0, size * 6, paint)
            size = 0
        }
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
