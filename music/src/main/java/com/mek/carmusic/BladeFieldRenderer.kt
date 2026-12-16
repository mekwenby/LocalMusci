package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A sunset seen through turning wheels, with a separate, frequency-lit foreground. */
internal class BladeFieldRenderer(private val bitmap: Bitmap? = null) : LyraClassicRenderer() {
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    private val crop = RectF()
    private val sky = Paint()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val light = Paint().apply {
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(0xFFFFF9C9.toInt(), 0xBFFF8D24.toInt(), 0x00FE2A0A),
            floatArrayOf(0f, .28f, 1f), Shader.TileMode.CLAMP)
    }
    private val cog = Path().apply {
        fillType = Path.FillType.EVEN_ODD
        for (i in 0 until 26) {
            val a = i * 6.2831853f / 26f
            if (i == 0) moveTo(91f, 0f) else lineTo(91f * cos(a), 91f * sin(a))
            lineTo(100f * cos(a + .024f), 100f * sin(a + .024f))
            lineTo(100f * cos(a + .115f), 100f * sin(a + .115f))
            lineTo(91f * cos(a + .139f), 91f * sin(a + .139f))
        }
        close()
        for (i in 0 until 8) {
            val angle = i * 45f
            arcTo(-75f, -75f, 75f, 75f, angle + 4f, 37f, true)
            arcTo(-26f, -26f, 26f, 26f, angle + 35f, -25f, false)
            close()
        }
        addCircle(0f, 0f, 13f, Path.Direction.CW)
    }

    // The silhouette and the warm reflected facet share the same local coordinates.
    private val silhouette = Path().apply {
        moveTo(-1f, 0f)
        lineTo(-3f, -67f)
        lineTo(-5f, -71f)
        lineTo(-15f, -69f)
        lineTo(-12f, -74f)
        lineTo(-2f, -77f)
        lineTo(-1.5f, -93f)
        lineTo(-3.5f, -96f)
        lineTo(0f, -100f)
        lineTo(3.5f, -96f)
        lineTo(1.5f, -93f)
        lineTo(2f, -77f)
        lineTo(12f, -74f)
        lineTo(15f, -69f)
        lineTo(5f, -71f)
        lineTo(3f, -67f)
        lineTo(1f, 0f)
        close()
    }
    private val facet = Path().apply {
        moveTo(0f, 0f)
        lineTo(0f, -74f)
        lineTo(3f, -67f)
        lineTo(1f, 0f)
        close()
        moveTo(-12f, -74f)
        lineTo(0f, -77f)
        lineTo(12f, -74f)
        lineTo(0f, -72f)
        close()
    }
    private class Field {
        val metal = Path()
        val reflection = Path()
        val blue = Path()
        val axes = FloatArray(48 * 4)
    }
    // Each quality level has a complete, immutable display path after a resize.
    private val normal = Array(3) { Field() }
    private val expanded = Array(3) { Field() }
    private val goldLines = FloatArray(48 * 4)
    private val blueLines = FloatArray(48 * 4)
    private val sparks = FloatArray(48 * 4)
    private val current = Path()
    private var u = 1f

    override fun resize() {
        u = max(.6f, side * .0017f)
        bitmap?.let {
            val scale = max(w / it.width, h / it.height)
            val x = (w - it.width * scale) * .5f
            val y = (h - it.height * scale) * .58f
            crop.set(x, y, x + it.width * scale, y + it.height * scale)
        }
        sky.shader = LinearGradient(0f, 0f, 0f, h,
            intArrayOf(0xFF120D20.toInt(), 0xFF782232.toInt(), 0xFFD74B25.toInt(), 0xFFFFBC52.toInt(),
                0xFFB1351F.toInt(), 0xFF571423.toInt(), 0xFF0F0A17.toInt()),
            floatArrayOf(0f, .31f, .50f, .58f, .60f, .69f, 1f), Shader.TileMode.CLAMP)
        layoutField(normal, false)
        layoutField(expanded, true)
    }

    private fun layoutField(fields: Array<Field>, solo: Boolean) {
        val matrix = Matrix()
        val positions = FloatArray(4)
        for (field in fields) {
            field.metal.rewind()
            field.reflection.rewind()
            field.blue.rewind()
        }
        for (i in 0 until 48) {
            // The two closest silhouettes bracket the lyric column. The rest recede toward the glow.
            val f = when (i) {
                0 -> .145f
                1 -> .842f
                else -> fraction(i * .618034f + .305f)
            }
            val depth = if (i < 2) 1f else fraction(i * .75488f + .13f) * .83f
            val edge = abs(2f * f - 1f)
            val perspective = depth * depth
            val x = w * f
            val y = h * (.675f + .110f * perspective + .013f * sin(f * 17f) - edge * .028f)
            val height = min(h, w * 1.45f) * (.035f + perspective * .288f) *
                (if (solo) 1.22f else .48f + .64f * edge)
            val angle = when (i) {
                0 -> 12f
                1 -> -10f
                else -> 41f * fraction(.3491f * i) - 20f
            }
            matrix.setScale(height * (.006f + .0014f * fraction(i * .327f)), height * .01f)
            matrix.postRotate(angle)
            matrix.postTranslate(x, y)
            positions[0] = 0f
            positions[1] = -3f
            positions[2] = 0f
            positions[3] = -71f
            matrix.mapPoints(positions)
            for (detail in fields.indices) {
                if (i >= spectrumCount(detail, 48, 32, 20)) continue
                val field = fields[detail]
                if (i % 7 == 1) field.blue.addPath(silhouette, matrix)
                else {
                    field.metal.addPath(silhouette, matrix)
                    field.reflection.addPath(facet, matrix)
                }
                positions.copyInto(field.axes, i * 4)
            }
        }
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        val detail = if (compact) 0 else frame.detail.coerceIn(0, 2)
        if (bitmap != null && !bitmap.isRecycled) canvas.drawBitmap(bitmap, null, crop, image)
        else canvas.drawRect(0f, 0f, w, h, sky)
        val horizon = h * .60f
        val scale = side * if (openStage) 1.12f else 1f
        if (detail == 2) gear(canvas, w * .62f, h * .19f, scale * .124f, t * 5.1f, 69)
        if (detail > 0) gear(canvas, w * .105f, h * .38f, scale * .188f, -t * 4.1f, 112)
        gear(canvas, w * .92f, h * .29f, scale * .304f, t * 2.4f, 164)
        val flare = (92f + 74f * bass + 65f * hit) * lyricOpacity(frame, horizon)
        glow(canvas, w * .5f, horizon, w * .62f, h * (.081f + .08f * beat), flare)
        drawBlades(canvas, frame, detail)
        drawCurrents(canvas, frame, horizon, detail)
        drawSparks(canvas, frame, detail)
    }

    private fun gear(canvas: Canvas, x: Float, y: Float, radius: Float, angle: Float, alpha: Int) {
        val saved = canvas.save()
        canvas.translate(x, y)
        canvas.rotate(angle)
        canvas.scale(radius / 100f, radius / 100f)
        fill.color = withAlpha(0xFF1C0C18.toInt(), alpha)
        canvas.drawPath(cog, fill)
        line.color = withAlpha(0xFFFF9E57.toInt(), (43f + 56f * mid + 46f * hit).toInt())
        line.strokeWidth = .63f
        canvas.drawCircle(0f, 0f, 82f, line)
        canvas.drawCircle(0f, 0f, 20f, line)
        canvas.restoreToCount(saved)
    }

    private fun drawBlades(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        val field = if (openStage) expanded[detail] else normal[detail]
        fill.color = 0xF51B101D.toInt()
        canvas.drawPath(field.metal, fill)
        fill.color = withAlpha(0xFFFF9356.toInt(), (98f + 85f * mid).toInt())
        canvas.drawPath(field.reflection, fill)
        fill.color = withAlpha(0xFF1468CA.toInt(), (57f + 108f * high).toInt())
        canvas.drawPath(field.blue, fill)
        line.color = withAlpha(0xFF63DEFF.toInt(), (103f + 126f * high).toInt())
        line.strokeWidth = u * (1.16f + .76f * hit)
        canvas.drawPath(field.blue, line)
        val count = spectrumCount(detail, 48, 32, 20)
        var gold = 0
        var blue = 0
        val axes = field.axes
        for (i in 0 until count) {
            val k = i * 4
            val x = axes[k]
            val y = axes[k + 1]
            val note = band(frame, i / (count - 1f))
            val sweep = phrase * max(0f, 1f - abs(x - frame.waveX) / (w * .18f))
            val distance = abs(2f * x / w - 1f)
            val crest = max(0f, 1f - abs(distance - (1f - hit)) * 4.5f) * hit
            val amount = min(1f, note * 1.26f + .22f * hit + .68f * crest + sweep)
            if (amount < .016f) continue
            val projection = i % 7 == 1
            val lines = if (projection) blueLines else goldLines
            val start = if (projection) blue else gold
            lines[start] = x
            lines[start + 1] = y
            lines[start + 2] = x + (axes[k + 2] - x) * amount
            lines[start + 3] = y + (axes[k + 3] - y) * amount
            if (projection) blue += 4 else gold += 4
        }
        if (detail > 0) {
            line.strokeWidth = u * (4f + 2f * beat)
            line.color = 0x62FF7C2B
            canvas.drawLines(goldLines, 0, gold, line)
            line.color = 0x8553C7FF.toInt()
            canvas.drawLines(blueLines, 0, blue, line)
        }
        line.strokeWidth = u * (1.13f + .65f * hit)
        line.color = 0xFFFFEAB0.toInt()
        canvas.drawLines(goldLines, 0, gold, line)
        line.color = 0xFFD6FCFF.toInt()
        canvas.drawLines(blueLines, 0, blue, line)
    }

    private fun drawCurrents(canvas: Canvas, frame: SpectrumFrame, horizon: Float, detail: Int) {
        for (i in 0..detail) {
            val phase = t * .95f + i * 2.1f
            val y = horizon + h * (.062f + i * .016f)
            val rise = h * (.036f + .047f * band(frame, .14f + .35f * i) + .025f * beat)
            current.rewind()
            current.moveTo(0f, y + rise * sin(phase))
            current.cubicTo(w * .3f, y - rise, w * .66f, y + rise * cos(phase), w, y - rise * sin(phase))
            val color = if (i == 1) 0xFF4CCFFF.toInt() else 0xFFFFAB53.toInt()
            line.color = withAlpha(color, ((90f + 87f * high + 73f * hit) * lyricOpacity(frame, y)).toInt())
            line.strokeWidth = u * if (i == 0) 1.54f else .85f
            canvas.drawPath(current, line)
        }
        if (phrase > 0f) {
            val x = frame.waveX
            val y = horizon + h * .047f
            val power = 249f * phrase * lyricOpacity(frame, y)
            glow(canvas, x, y, side * .036f, h * .17f, power)
            glow(canvas, x, y, w * .26f, u * 4f, power)
        }
    }

    private fun drawSparks(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        var n = 0
        for (i in 0 until spectrumCount(detail, 48, 28, 12)) {
            val seed = fraction(i * .41421f)
            val life = fraction(i * .75488f + t * (.075f + .095f * seed))
            val y = h * (.71f - life * (.25f + .37f * seed))
            val x = w * fraction(i * .61803f + life * .12f + .026f * sin(t * .81f + i))
            if (x > .22f * w && x < .78f * w && lyricOpacity(frame, y) < .6f) continue
            val streak = u * (1.3f + 3f * seed + 6f * hit) * (1f - life)
            sparks[n++] = x
            sparks[n++] = y
            sparks[n++] = x - streak * .54f
            sparks[n++] = y + streak
        }
        line.color = withAlpha(0xFFFFCA71.toInt(), (136f + 114f * high).toInt())
        line.strokeWidth = u * (1.15f + .86f * hit)
        canvas.drawLines(sparks, 0, n, line)
    }

    private fun glow(canvas: Canvas, x: Float, y: Float, width: Float, height: Float, opacity: Float) {
        val saved = canvas.save()
        canvas.translate(x, y)
        canvas.scale(width, height)
        light.alpha = opacity.toInt().coerceIn(0, 255)
        canvas.drawRect(-1f, -1f, 1f, 1f, light)
        canvas.restoreToCount(saved)
    }

    private fun fraction(v: Float) = v - floor(v)
}
