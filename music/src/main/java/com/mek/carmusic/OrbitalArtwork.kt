package com.mek.carmusic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.util.SparseArray
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val AMBER = 0xffff892f.toInt()
private const val LIGHT = 0xffffd9a6.toInt()
private const val STEEL = 0xffccd4d9.toInt()
private const val TAU = 6.2831855f

/** Four immutable textures shared by the picker and player, without retaining the Activity. */
private object OrbitalTextures {
    private val textures = SparseArray<Bitmap>(4)
    @Synchronized fun load(context: Context, id: Int): Bitmap =
        textures[id] ?: requireNotNull(BitmapFactory.decodeResource(context.resources, id)).also { textures.put(id, it) }
}

private fun Float.unit() = if (isFinite()) coerceIn(0f, 1f) else 0f

/** Local units follow the 960-pixel steel bezel. Independent dial, glass and meter layers. */
internal class OrbitalArtwork(context: Context, val mode: OrbitalMode) : FutureArtwork {
    private val bezel = OrbitalTextures.load(context, R.drawable.orbital_bezel)
    private val rotor = OrbitalTextures.load(context, R.drawable.orbital_rotor)
    private val moon = if (mode == OrbitalMode.MOON || mode == OrbitalMode.COVER)
        OrbitalTextures.load(context, R.drawable.orbital_moon) else null
    private val globe = if (mode == OrbitalMode.PLANET) OrbitalPlanet(
        OrbitalTextures.load(context, R.drawable.orbital_planet),
    ) else null
    private val bitmap = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val frameBounds = RectF(-480f, -480f, 480f, 480f)
    private val rotorBounds = RectF(-354f, -354f, 354f, 354f)
    private val window = RectF(-264f, -264f, 264f, 264f)
    private val coverCrop = Rect()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val legend = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        color = STEEL
    }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(LIGHT, 0x9bff862e.toInt(), 0x00ff862e),
            floatArrayOf(0f, .21f, 1f), Shader.TileMode.CLAMP)
    }
    private val shadow = Paint().apply {
        shader = RadialGradient(0f, 0f, 535f, intArrayOf(0xff020303.toInt(), 0xd5000000.toInt(), 0),
            floatArrayOf(0f, .63f, 1f), Shader.TileMode.CLAMP)
    }
    private val meterLamps = Path()
    private val meterRails = Path()
    private val meterOn = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 294f, 0f, -250f, intArrayOf(AMBER, AMBER, LIGHT, 0xffff5a23.toInt()),
            floatArrayOf(0f, .49f, .78f, 1f), Shader.TileMode.CLAMP)
    }
    private val levels = FloatArray(2)
    private val peaks = FloatArray(2)
    private val ticks = FloatArray(66 * 4)
    private val spectrum = FloatArray(96 * 4)
    private val scope = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = SweepGradient(0f, 0f, intArrayOf(0x05ff8c37, 0x00ff8c37, 0x1aff8c37, 0xabff9f45.toInt()),
            floatArrayOf(0f, .68f, .84f, 1f))
    }
    private val clock = if (mode == OrbitalMode.CLOCK) Calendar.getInstance() else null
    private var cx = 0f
    private var cy = 0f
    private var scale = 0f
    private var meterX = 0f
    private var compact = false
    private var lastMs = -1L
    private var spin = 0f
    private var speed = 0f

    init {
        for (i in 0..26) {
            val y = 293f - 20.6f * i
            meterLamps.addRoundRect(-34f, y - 6f, 34f, y + 6f, 2.5f, 2.5f, Path.Direction.CW)
        }
        for (x in -1..1 step 2) for (y in -1..1 step 2) {
            meterRails.moveTo(88f * x, 330f * y)
            meterRails.lineTo(88f * x, 370f * y)
            meterRails.lineTo(48f * x, 370f * y)
        }
        for (i in 0..65) {
            val angle = PI.toFloat() * (i - 32.5f) / 66f
            val len = if (i % 5 == 0) 12f else 5f
            ticks[4 * i] = 513f * sin(angle)
            ticks[4 * i + 1] = 513f * cos(angle)
            ticks[4 * i + 2] = (513f + len) * sin(angle)
            ticks[4 * i + 3] = (513f + len) * cos(angle)
        }
    }

    override fun resize(w: Int, h: Int) {
        cx = w * .5f
        cy = h * .49f
        scale = min(w / 1680f, h / 1072f)
        if (scale <= 0f) return
        meterX = w * .371f / scale
        compact = scale < .27f
    }

    override fun changeTrack() {
        levels.fill(0f)
        peaks.fill(0f)
        speed = 0f
        spin = 0f
        lastMs = -1L
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame, cover: Bitmap?, progress: Float) {
        if (scale <= 0f) return
        val dt = if (lastMs < 0L) 0f else (frame.animMs - lastMs).coerceIn(0L, 120L) * .001f
        lastMs = frame.animMs
        val live = frame.playing && frame.hasSignal
        val pulse = if (live) frame.audioPulse.unit() else 0f
        val bass = if (live) frame.bass.unit() else 0f
        val target = if (frame.playing) 1f + .35f * bass + .62f * pulse else 0f
        speed += (target - speed) * (1f - exp(-dt / .11f))
        spin = (spin + speed * dt) % 720f
        val saved = canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(scale, scale)
        if (!compact) canvas.drawCircle(0f, 0f, 535f, shadow)
        fill.color = 0xff040607.toInt()
        canvas.drawCircle(0f, 0f, 274f, fill)
        when (mode) {
            OrbitalMode.COVER -> if (cover != null && !cover.isRecycled) {
                val x = (cover.width - min(cover.width, cover.height)) / 2
                val y = (cover.height - min(cover.width, cover.height)) / 2
                coverCrop.set(x, y, cover.width - x, cover.height - y)
                canvas.drawBitmap(cover, coverCrop, window, bitmap)
            } else drawMoon(canvas, pulse)
            OrbitalMode.MOON -> drawMoon(canvas, pulse)
            OrbitalMode.PLANET -> globe?.draw(canvas, spin, pulse, compact || frame.detail == 0)
            OrbitalMode.CLOCK -> drawClock(canvas)
            OrbitalMode.RADAR -> drawRadar(canvas, frame, pulse)
            OrbitalMode.SPECTRUM -> drawSpectrum(canvas, frame, pulse)
        }
        canvas.drawBitmap(bezel, null, frameBounds, bitmap)
        if (spin != 0f && !compact) {
            canvas.save()
            canvas.rotate((spin * 6f) % 360f)
            canvas.drawBitmap(rotor, null, rotorBounds, bitmap)
            canvas.restore()
        }
        drawProgress(canvas, progress.unit(), pulse)
        for (channel in 0..1) {
            val measured = if (channel == 0) frame.leftLevel else frame.rightLevel
            // Opposite-phase channels can cancel out completely in the mono FFT.
            val energy = if (frame.playing) measured.unit() else 0f
            val attack = if (energy > levels[channel]) .028f else .122f
            val gain = if (dt == 0f && live && levels[channel] == 0f) 1f else 1f - exp(-dt / attack)
            levels[channel] += (energy - levels[channel]) * gain
            peaks[channel] = max(levels[channel], peaks[channel] - dt * if (live) .56f else 2.8f)
            drawMeter(canvas, channel)
        }
        canvas.restoreToCount(saved)
    }

    private fun drawMoon(canvas: Canvas, pulse: Float) {
        val image = moon ?: return
        canvas.save()
        canvas.rotate(5f * sin(spin * TAU / 40f))
        canvas.drawBitmap(image, null, window, bitmap)
        glow(canvas, 118f, -110f, 30f + 56f * pulse, (46 + 108 * pulse).toInt())
        canvas.restore()
    }

    private fun glow(canvas: Canvas, x: Float, y: Float, radius: Float, opacity: Int) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(radius, radius)
        halo.alpha = opacity
        canvas.drawCircle(0f, 0f, 1f, halo)
        canvas.restore()
    }

    private fun drawMeter(canvas: Canvas, channel: Int) {
        val side = if (channel == 0) -1f else 1f
        canvas.save()
        canvas.translate(side * meterX, 0f)
        line.strokeWidth = if (compact) 5f else 2.5f
        line.color = 0xff555c60.toInt()
        canvas.drawPath(meterRails, line)
        legend.textSize = if (compact) 62f else 43f
        canvas.drawText(if (channel == 0) "L" else "R", 0f, -298f, legend)
        fill.color = 0xff30363b.toInt()
        canvas.drawPath(meterLamps, fill)
        val lit = (levels[channel] * 27f + .5f).toInt()
        if (lit > 0) {
            canvas.save()
            canvas.clipRect(-35f, 303f - 20.6f * lit, 35f, 303f)
            canvas.drawPath(meterLamps, meterOn)
            canvas.restore()
        }
        val peak = (peaks[channel] * 27f + .5f).toInt()
        if (peak > lit) {
            val y = 293f - (peak - 1) * 20.6f
            fill.color = LIGHT
            canvas.drawRoundRect(-34f, y - 6f, 34f, y + 6f, 2.5f, 2.5f, fill)
        }
        if (!compact) {
            line.color = 0xff909598.toInt()
            for (i in 0..5) {
                val y = 293f - 103f * i
                canvas.drawLine(-57f * side, y, -71f * side, y, line)
            }
            line.color = 0xff5d6065.toInt()
            canvas.drawCircle(0f, 441f, 8.8f, line)
            canvas.drawLine(-6.8f, 445f, 6.8f, 437f, line)
        }
        canvas.restore()
    }

    private fun drawProgress(canvas: Canvas, fraction: Float, pulse: Float) {
        if (!compact) {
            line.strokeWidth = 3f
            line.color = 0xff515a5f.toInt()
            canvas.drawLines(ticks, line)
            line.color = 0xfff39950.toInt()
            canvas.drawLines(ticks, 22 * 4, 22 * 4, line)
        }
        if (fraction <= 0f) return
        line.strokeWidth = if (compact) 10f else 4f
        line.color = AMBER
        canvas.drawArc(-491f, -491f, 491f, 491f, -90f, fraction * 360f, false, line)
        val x = sin(fraction * TAU) * 491f
        val y = -cos(fraction * TAU) * 491f
        glow(canvas, x, y, 30f + 11f * pulse, 181)
        fill.color = LIGHT
        canvas.drawCircle(x, y, 6f, fill)
    }

    private fun drawClock(canvas: Canvas) {
        val now = clock ?: return
        now.timeInMillis = System.currentTimeMillis()
        val sec = now.get(Calendar.SECOND)
        val minute = now.get(Calendar.MINUTE) + sec / 60f
        val hour = now.get(Calendar.HOUR) + minute / 60f
        line.color = 0xff49443f.toInt()
        line.strokeWidth = 2f
        canvas.drawCircle(0f, 0f, 217f, line)
        for (i in 0 until 60) {
            val angle = TAU * i / 60f
            val major = i % 5 == 0
            val r = if (major) 220f else 234f
            line.strokeWidth = if (major) 6f else 2.5f
            line.color = if (major) LIGHT else 0xff7a8187.toInt()
            canvas.drawLine(r * sin(angle), -r * cos(angle), 244f * sin(angle), -244f * cos(angle), line)
        }
        legend.textSize = 43f
        canvas.drawText("12", 0f, -154f, legend)
        canvas.drawText("3", 173f, 16f, legend)
        canvas.drawText("6", 0f, 186f, legend)
        canvas.drawText("9", -173f, 16f, legend)
        hand(canvas, hour * 30f, 119f, 17f, STEEL)
        hand(canvas, minute * 6f, 185f, 10f, Color.WHITE)
        hand(canvas, sec * 6f, 211f, 4f, AMBER)
        fill.color = AMBER
        canvas.drawCircle(0f, 0f, 14f, fill)
        fill.color = Color.BLACK
        canvas.drawCircle(0f, 0f, 6f, fill)
    }

    private fun hand(canvas: Canvas, angle: Float, length: Float, width: Float, color: Int) {
        canvas.save()
        canvas.rotate(angle)
        line.strokeWidth = width
        line.color = color
        canvas.drawLine(0f, 27f, 0f, -length, line)
        canvas.restore()
    }

    private fun drawRadar(canvas: Canvas, frame: SpectrumFrame, pulse: Float) {
        val sweep = (spin / 4.5f) % 1f
        line.strokeWidth = 2.5f
        line.color = 0xff6d482a.toInt()
        for (i in 1..4) canvas.drawCircle(0f, 0f, i * 60f, line)
        for (i in 0..7) {
            val angle = i * TAU / 8f
            canvas.drawLine(0f, 0f, 242f * cos(angle), 242f * sin(angle), line)
        }
        canvas.save()
        canvas.rotate(360f * sweep)
        canvas.drawCircle(0f, 0f, 241f, scope)
        line.color = LIGHT
        canvas.drawLine(0f, 0f, 240f, 0f, line)
        canvas.restore()
        fill.color = AMBER
        canvas.drawCircle(0f, 0f, 8f + 7f * pulse, fill)
        val bands = frame.displayBands
        if (!frame.playing || !frame.hasSignal || bands.isEmpty()) return
        val blips = if (compact || frame.detail == 0) 7 else 14
        for (i in 0 until blips) {
            val level = bands[i * bands.size / blips].unit()
            if (level < .036f) continue
            val turn = (i * .618034f) % 1f
            val brightness = 1f - ((sweep - turn + 1f) % 1f)
            val radius = 41f + level * 178f
            val x = radius * cos(TAU * turn)
            val y = radius * sin(TAU * turn)
            if (!compact) glow(canvas, x, y, 29f, (161 * brightness).toInt())
            fill.color = withAlpha(LIGHT, (67 + 185 * brightness).toInt())
            canvas.drawCircle(x, y, 4.5f + 5f * level, fill)
        }
    }

    private fun drawSpectrum(canvas: Canvas, frame: SpectrumFrame, pulse: Float) {
        val count = if (compact || frame.detail == 0) 48 else 96
        val bands = frame.displayBands
        val live = frame.playing && frame.hasSignal && bands.isNotEmpty()
        val radius = 77f + 9f * pulse
        for (i in 0 until count) {
            val band = min(i, count - i) * 2 * (bands.size - 1) / count
            val level = if (live) bands[band].unit() else 0f
            val angle = TAU * i / count
            val x = sin(angle)
            val y = cos(angle)
            val end = radius + 9f + level * 149f
            spectrum[4 * i] = x * radius
            spectrum[4 * i + 1] = y * radius
            spectrum[4 * i + 2] = x * end
            spectrum[4 * i + 3] = y * end
        }
        line.color = 0xff664326.toInt()
        line.strokeWidth = 2f
        canvas.drawCircle(0f, 0f, 240f, line)
        canvas.drawCircle(0f, 0f, 171f, line)
        line.color = withAlpha(AMBER, 51)
        line.strokeWidth = 13f
        canvas.drawLines(spectrum, 0, count * 4, line)
        line.color = AMBER
        line.strokeWidth = if (count == 48) 7f else 4f
        canvas.drawLines(spectrum, 0, count * 4, line)
        line.color = LIGHT
        canvas.drawCircle(0f, 0f, radius - 13f, line)
        glow(canvas, 0f, 0f, 52f + 22f * pulse, 155)
    }
}

/**
 * The front hemisphere of a sphere, with longitude/latitude UVs. The texture moves through
 * the fixed projection, compressing at the limb. Rings are split at the horizon for occlusion.
 */
private class OrbitalPlanet(private val map: Bitmap) {
    private val columns = 40
    private val rows = 24
    private val vertices = FloatArray(2 * (columns + 1) * (rows + 1))
    private val uv = FloatArray(vertices.size)
    private val indices = ShortArray(columns * rows * 6)
    private val projection = Matrix()
    private val texture = BitmapShader(map, Shader.TileMode.REPEAT, Shader.TileMode.CLAMP)
    private val surface = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        shader = texture
    }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(81f, -74f, 271f,
            intArrayOf(0x42fff4c6, 0x001f1713, 0x900b101b.toInt(), 0xf7020308.toInt()),
            floatArrayOf(0f, .36f, .66f, 1f), Shader.TileMode.CLAMP)
    }
    private val limb = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 151f,
            intArrayOf(0x00ffcd94, 0x05ffb262, 0x61ffd29a, 0x00ffca8d),
            floatArrayOf(0f, .88f, .96f, 1f), Shader.TileMode.CLAMP)
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        shader = LinearGradient(-240f, 0f, 240f, 0f,
            intArrayOf(0xff93634e.toInt(), LIGHT, 0xff9a6547.toInt(), LIGHT),
            null, Shader.TileMode.CLAMP)
    }

    init {
        var p = 0
        var n = 0
        for (y in 0..rows) {
            val v = y.toFloat() / rows
            val lat = (v - .5f) * PI.toFloat()
            for (x in 0..columns) {
                val u = x.toFloat() / columns
                val lon = (u - .5f) * PI.toFloat()
                uv[p] = u * map.width * .5f
                vertices[p++] = 145f * cos(lat) * sin(lon)
                uv[p] = v * map.height
                vertices[p++] = 145f * sin(lat)
                if (x == columns || y == rows) continue
                val a = y * (columns + 1) + x
                val b = a + columns + 1
                indices[n++] = a.toShort()
                indices[n++] = b.toShort()
                indices[n++] = (a + 1).toShort()
                indices[n++] = (a + 1).toShort()
                indices[n++] = b.toShort()
                indices[n++] = (b + 1).toShort()
            }
        }
    }

    fun draw(canvas: Canvas, time: Float, pulse: Float, reduced: Boolean) {
        canvas.save()
        canvas.rotate(-19f)
        rings(canvas, 180f, pulse, reduced)
        projection.setTranslate(map.width * ((time / 36f) % 1f), 0f)
        texture.setLocalMatrix(projection)
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, vertices.size, vertices, 0,
            uv, 0, null, 0, indices, 0, indices.size, surface)
        canvas.drawCircle(0f, 0f, 145f, shade)
        canvas.drawCircle(0f, 0f, 151f, limb)
        rings(canvas, 0f, pulse, reduced)
        canvas.restore()
    }

    private fun rings(canvas: Canvas, start: Float, pulse: Float, reduced: Boolean) {
        val count = if (reduced) 4 else 9
        for (i in 0 until count) {
            val r = 174f + 68f * i / (count - 1)
            ring.strokeWidth = if (i == 1) 11f else if (reduced) 4f else 2.6f
            ring.alpha = (if (i == 1) 109f else 134 + 58 * pulse).toInt()
            canvas.drawArc(-r, -r * .24f, r, r * .24f, start, 180f, false, ring)
        }
    }
}
