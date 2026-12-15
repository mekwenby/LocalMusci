package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Two sheets of light passing through one another. The texture is a cross section of
 * the light, generated once. Only the mesh, fine threads and spray move with the music.
 */
internal class AuroraTideRenderer : SpectrumRenderer {
    private companion object {
        const val N = 96
        const val STRIDE = (N + 1) * 2
        const val PARTICLES = 144
    }

    private val sky = Paint()
    private val haze = Array(2) { Paint() }
    private val mesh = FloatArray(STRIDE * 3)
    private val ridge = FloatArray(N + 1)
    private val edges = FloatArray(N + 1) { abs(2f * (it.toFloat() / N) - 1f) }
    private val fold = FloatArray(N + 1)
    private val energy = FloatArray(N + 1)
    private val sparks = FloatArray((N + 1) * 4)
    private val veil = Paint(Paint.FILTER_BITMAP_FLAG)
    private val thread = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val dust = Paint(Paint.ANTI_ALIAS_FLAG)
    private val seeds = Random(1307).let { random -> FloatArray(PARTICLES * 3) { random.nextFloat() } }
    private lateinit var texture: Bitmap
    private var mini = false
    private var unit = 1f

    override fun onSizeChanged(frame: SpectrumFrame) {
        val w = frame.width
        val h = frame.height
        if (w <= 0f || h <= 0f) return
        val p = frame.palette
        mini = minOf(w, h) < frame.dp(125f)
        unit = (minOf(w, h) / 580f).coerceAtLeast(if (mini) .65f else 1f)
        val hsv = FloatArray(3)
        Color.colorToHSV(p.accent, hsv)
        val cool = hsv[0] in 155f..265f
        val left = blend(p.accent, if (cool) 0xff35ffed.toInt() else 0xffffd778.toInt(), .84f)
        val right = blend(p.accent, if (cool) 0xffad50ff.toInt() else 0xffff376c.toInt(), .80f)
        sky.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(p.background,
            blend(p.background, p.accent, .09f), p.background), null, Shader.TileMode.CLAMP)
        for (i in haze.indices) {
            val tint = if (i == 0) left else right
            haze[i].shader = RadialGradient(0f, 0f, 1f, intArrayOf(tint, withAlpha(tint, 80),
                withAlpha(tint, 0)), floatArrayOf(0f, .42f, 1f), Shader.TileMode.CLAMP)
        }
        val colors = intArrayOf(p.accent, left, p.accent, right, blend(right, p.hot, .38f))
        val stops = floatArrayOf(0f, .15f, .44f, .84f, 1f)
        if (!::texture.isInitialized) texture = lightTexture(colors, stops)
        thread.shader = LinearGradient(0f, 0f, w, 0f, IntArray(colors.size) {
            blend(colors[it], Color.WHITE, .58f)
        }, stops, Shader.TileMode.CLAMP)
        dust.color = p.hot
    }

    private fun lightTexture(colors: IntArray, stops: FloatArray): Bitmap {
        val bitmap = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val ink = Paint().apply {
            shader = LinearGradient(0f, 0f, 256f, 0f, colors, stops, Shader.TileMode.CLAMP)
        }
        for (y in 0 until 256) {
            val d = abs((y - 127.5f) / 128f)
            // Narrow bright rim with a long, translucent falloff on the inside of the fold.
            val glow = if (y < 128) exp(-d * 5f) else (1f - d) * (1f - d)
            ink.alpha = (125f * glow + 130f * exp(-d * 24f)).toInt()
            canvas.drawRect(0f, y.toFloat(), 256f, y + 1f, ink)
        }
        return bitmap
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame) {
        val w = frame.width
        val h = frame.height
        if (w <= 0f || h <= 0f || !::texture.isInitialized) return
        val live = frame.playing && frame.hasSignal
        val expanded = frame.spectrumOnly || mini
        val bottom = if (mini) h * .95f else frame.lyricsBottom.takeIf { it > 0f } ?: (h * .72f)
        val t = frame.animMs / 1000f
        val bass = if (live) safe(frame.bass) else 0f
        val hit = if (live) safe(frame.audioPulse) else 0f
        val change = if (live) safe(frame.pulseEnv) else 0f
        val bands = frame.displayBands
        var high = 0f
        if (live) {
            for (i in bands.size * 2 / 3 until bands.size) high = maxOf(high, safe(bands[i]))
        }
        for (i in 0..N) {
            energy[i] = if (!live || bands.isEmpty()) 0f else {
                // Sample a full equalizer on each shore so even a narrow tone leaves two ripples.
                val band = (1f - edges[i]) * bands.lastIndex
                val j = band.toInt()
                val a = safe(bands[j])
                val b = safe(bands[minOf(bands.lastIndex, j + 1)])
                a + (b - a) * (band - j)
            }
        }
        canvas.drawRect(0f, 0f, w, h, sky)
        if (frame.detail > 0) for (i in haze.indices) {
            canvas.save()
            canvas.translate(w * (if (i == 0) .105f else .915f),
                bottom * (.68f + .105f * sin(.54f * t + i * 3f) - bass * .12f))
            canvas.scale(w * .57f, bottom * .69f)
            haze[i].alpha = (72f + 47f * bass + 21f * hit).toInt()
            canvas.drawCircle(0f, 0f, 1f, haze[i])
            canvas.restore()
        }

        val firstLayer = if (frame.detail == 0) 0 else 1
        for (layer in firstLayer downTo 0) {
            val phase = if (layer == 0) t * .81f else 2.3f - t * .58f
            val amplitude = .13f + bass * .14f + hit * .042f
            for (i in 0..N) {
                val u = i.toFloat() / N
                val x = u * w
                val edge = edges[i]
                val reach = if (expanded) 1f else .055f + .945f * edge * edge
                val wave = sin(8.5f * u + phase) + .36f * sin(14f * u - phase * 1.4f + layer)
                val ripple = (energy[maxOf(i - 1, 0)] + 2f * energy[i] + energy[minOf(i + 1, N)]) * .25f
                val lift = if (expanded) .62f else .949f - edge * edge * .32f
                val distance = abs(u - frame.waveX / w)
                val crest = change * maxOf(0f, 1f - 5f * distance)
                val y = bottom * (lift + reach * (wave * amplitude - ripple * .11f) -
                    .057f * crest + layer * .043f)
                val curl = sin(u * 11.5f - phase + layer * 1.7f)
                val thickness = bottom * (.12f + reach * (.19f + ripple * .15f + high * .08f))
                ridge[i] = y
                fold[i] = curl * thickness
                for (row in 0..2) {
                    val k = row * STRIDE + i * 2
                    mesh[k] = x
                    mesh[k + 1] = when (row) {
                        0 -> y - thickness * .45f
                        1 -> y
                        else -> y + thickness * (.65f + .35f * curl)
                    }
                }
            }
            val alpha = if (layer == 0) 1f else .56f
            veil.alpha = ((220f + hit * 35f) * alpha).toInt()
            canvas.drawBitmapMesh(texture, N, 2, mesh, 0, null, 0, veil)
            val count = if (mini) 3 else spectrumCount(frame.detail, 11, 5, 3)
            for (j in 0..count) {
                val q = j.toFloat() / count
                val offset = q * (.18f + q * .61f)
                path.rewind()
                for (i in 0..N step (if (frame.detail == 2) 1 else 2)) {
                    val y = ridge[i] + fold[i] * offset
                    if (i == 0) path.moveTo(0f, y) else path.lineTo(w * i / N, y)
                }
                thread.alpha = ((if (j == 0) 238f else (1f - .85f * q) * (126f + 64f * high)) * alpha).toInt()
                thread.strokeWidth = unit * if (j == 0) 1.42f else .54f
                canvas.drawPath(path, thread)
            }
        }
        if (!mini) {
            // Short filaments show individual frequencies even when the longer waves overlap.
            var n = 0
            for (i in 0..N) {
                val value = energy[i]
                if (value < .04f) continue
                val u = i.toFloat() / N
                val reach = if (expanded) 1f else edges[i]
                val length = bottom * value * reach * (.084f + .066f * hit)
                sparks[n++] = u * w
                sparks[n++] = ridge[i] - unit * 3f
                sparks[n++] = u * w
                sparks[n++] = ridge[i] - unit * 3f - length
            }
            thread.strokeWidth = unit * 1.12f
            thread.alpha = (96f + 84f * hit).toInt()
            canvas.drawLines(sparks, 0, n, thread)
            drawSpray(canvas, w, bottom, t, high, hit, expanded, spectrumCount(frame.detail, PARTICLES, 72, 24))
        }
    }

    private fun drawSpray(canvas: Canvas, w: Float, bottom: Float, t: Float, high: Float, hit: Float, expanded: Boolean, count: Int) {
        for (j in 0 until count) {
            val size = seeds[j * 3]
            val u = seeds[j * 3 + 1]
            val age = (seeds[j * 3 + 2] + t * (.065f + size * .1f)) % 1f
            val i = (u * N).toInt()
            val x = u * w + w * .017f * sin(age * 6.28f + j)
            val y = ridge[i] - bottom * age * (.14f + .46f * size + .10f * high)
            val visibility = if (expanded) 1f else (.1f + 1.25f * abs(2f * u - 1f)).coerceAtMost(1f)
            val flare = (high * .54f + energy[i] * .46f + hit * .52f).coerceAtMost(1f)
            dust.alpha = ((100f + 155f * flare) * visibility * sin(age * 3.14159f)).toInt()
            canvas.drawCircle(x, y, unit * (.35f + size * (.8f + flare)), dust)
        }
    }

    private fun safe(value: Float) = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
}
