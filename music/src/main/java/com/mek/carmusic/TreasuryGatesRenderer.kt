package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sin

/** 千门齐射. Each onset releases one rank while the other two keep following their bands. */
internal class TreasuryGatesRenderer(bitmap: Bitmap?) : LandscapeSceneRenderer(bitmap) {
    // Distance from the centre, height and aperture radius in the 900 x 1200 composition.
    private val flanks = floatArrayOf(
        231f, 139f, 31f, 362f, 206f, 54f, 438f, 343f, 58f, 370f, 496f, 49f,
        434f, 630f, 74f, 266f, 671f, 55f, 374f, 808f, 78f,
    )
    private val vault = floatArrayOf(
        76f, 169f, 39f, 213f, 223f, 51f, 371f, 263f, 61f, 81f, 331f, 56f,
        255f, 388f, 71f, 416f, 471f, 85f, 134f, 532f, 71f, 326f, 642f, 95f, 420f, 798f, 69f,
    )
    private val energies = FloatArray(18)
    private val fired = LongArray(3) { -1000L }
    private var rank = 0
    private var lastPulse = 0f
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val portal = Paint().apply {
        shader = RadialGradient(0f, 0f, 68f, intArrayOf(
            0xFFFFFBCF.toInt(), 0xFFFFAB0C.toInt(), 0xFF86430A.toInt(), 0xC048260E.toInt(),
            0xA8FF9F00.toInt(), 0x00ED8A00,
        ), null, Shader.TileMode.CLAMP)
    }
    private val metal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, 132f, 0f, intArrayOf(
            0xFFFFFAB6.toInt(), 0xFFA6530B.toInt(), 0xFFFFDB75.toInt(), 0xFFFFFCE3.toInt(),
            0xFFD78A1A.toInt(), 0xFFFFF7B2.toInt(),
        ), null, Shader.TileMode.CLAMP)
    }
    private val seeds = FloatArray(256) {
        val value = sin(it * 316.753 + 10.17) * 5253.9
        (value - kotlin.math.floor(value)).toFloat()
    }
    private val arcs = Array(2) { direction ->
        Path().apply {
            for (i in 0..6) {
                val r = 30f + 33f * seeds[21 * direction + i]
                arcTo(-r, -r, r, r, 360f * seeds[7 * direction + i], 16f + 79f * seeds[i], true)
            }
        }
    }
    private val sparks = Path()
    private val trail = Path().apply {
        moveTo(-125f, 0f); lineTo(0f, -2f); lineTo(11f, 0f); lineTo(0f, 2f); close()
    }

    // Stretch the forged silhouettes in local coordinates instead of rebuilding paths per gate.
    private class Weapon(kind: Int) {
        val steel = Path()
        val light = Path()
        val shadow = Path()
        val enamel = Path()
        val color = if (kind == 1) 0xFF07697D.toInt() else 0xFFB51A14.toInt()

        init {
            val tip = if (kind == 1) 114f else 95f
            val width = if (kind == 1) 10f else 8f
            steel.addRect(-5f, -3f, 37f, 3f, Path.Direction.CW)
            if (kind == 0) {
                steel.polygon(18f, 0f, 39f, -10f, 52f, -7f, 42f, 0f, 52f, 7f, 39f, 10f)
                steel.polygon(40f, 0f, 74f, 7f, 132f, 0f)
                light.polygon(32f, 0f, 74f, -7f, 132f, 0f)
                shadow.polygon(50f, 0f, 74f, 4f, 126f, 0f)
            } else {
                steel.polygon(28f, -width, tip, -width * .88f, 132f, 0f, tip, width * .88f, 28f, width)
                light.polygon(34f, 0f, 37f, 1f - width, tip, -width * .77f, 132f, 0f)
                shadow.polygon(38f, 0f, tip, width * .6f, 132f, 0f)
                for (d in intArrayOf(-1, 1)) {
                    steel.polygon(21f, 0f, 27f, d * 14f, 20f, d * 30f, 32f, d * 23f,
                        33f, d * 14f, 46f, d * 8f, 47f, 0f)
                    light.polygon(21f, d * 29f, 30f, d * 15f, 46f, d * 8f, 30f, d * 21f)
                }
                light.polygon(22f, 0f, 33f, -11f, 46f, 0f, 33f, 11f)
                enamel.polygon(26f, 0f, 33f, -7f, 41f, 0f, 33f, 7f)
                enamel.polygon(41f, 0f, 50f, -3f, tip - 5f, 0f, 50f, 3f)
            }
            for (x in 4..24 step 5) light.addRect(x.toFloat(), -3f, x + 1.4f, 3f, Path.Direction.CW)
        }

        private fun Path.polygon(vararg xy: Float) {
            moveTo(xy[0], xy[1])
            for (i in 2 until xy.size step 2) lineTo(xy[i], xy[i + 1])
            close()
        }
    }
    private val arsenal = Array(3) { Weapon(it) }

    override fun drawScene(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        val points = if (openStage) vault else flanks
        val pairs = points.size / 3
        energies.fill(0f)
        for (i in 0 until 48) {
            val slot = (pairs * 2 - 1) - i * (pairs * 2) / 48
            energies[slot] = max(energies[slot], band(frame, i / 47f))
        }
        // Ignore the decaying tail of an onset. A sustained bass note widens the gates only.
        val sinceLast = frame.animMs - fired[(rank + 2) % 3]
        if (!reactive || sinceLast < 0L) {
            fired.fill(-1000L)
            rank = 0
        } else if (hit > .22f && hit > lastPulse + .055f && sinceLast >= 185L) {
            fired[rank] = frame.animMs
            rank = (rank + 1) % 3
        }
        lastPulse = hit
        glow(canvas, w * .5f, h * .665f, w * .59f, h * .15f, 0xFFE48C24.toInt(), .11f + .12f * bass)
        for (sideIndex in 0..1) {
            val saved = canvas.save()
            canvas.translate(w * .5f, 0f)
            if (sideIndex == 0) canvas.scale(-1f, 1f)
            glow(canvas, .48f * w, .39f * h, .2f * w, .43f * h, 0xFFFA9C0C.toInt(), .21f)
            for (i in 0 until spectrumCount(detail, 17, 10, 4)) {
                val x = w * (if (openStage) .078f + .433f * seeds[i * 4] else .32f + .177f * seeds[i * 4])
                val y = h * (.13f + .475f * seeds[i + 41])
                val energy = band(frame, seeds[i + 18])
                val alpha = (.44f + .43f * energy) * lyricOpacity(frame, y)
                val scale = (9f + 12f * seeds[i + 24]) * u / 64f
                val distant = canvas.save()
                canvas.translate(x, y)
                canvas.rotate(atan2(.717f * h - y, -x) * 57.29578f)
                canvas.scale(scale, scale)
                aperture(canvas, i, energy, 0f, alpha, -1)
                ink.color = withAlpha(0xFFFFE492.toInt(), (alpha * 255f).toInt())
                ink.strokeWidth = 7f
                canvas.drawLine(0f, 0f, 84f + 56f * energy, 0f, ink)
                canvas.restoreToCount(distant)
            }
            for (i in 0 until pairs) {
                val x = points[i * 3] * w / 900f
                val y = points[i * 3 + 1] * h / 1200f + 3f * u * sin(t + i)
                val scale = points[i * 3 + 2] * u / 64f
                val slot = 2 * i + sideIndex
                val angle = atan2(.726f * h - y, -.88f * x)
                val state = canvas.save()
                canvas.translate(x, y)
                canvas.rotate(angle * 57.29578f)
                canvas.scale(scale, scale)
                val visibility = lyricOpacity(frame, y + 120f * scale * sin(angle))
                val age = (frame.animMs - fired[slot % 3]) * .001f - .022f * (i % 4)
                gate(canvas, slot, energies[slot], age, visibility, detail)
                canvas.restoreToCount(state)
            }
            canvas.restoreToCount(saved)
        }
        drawSparks(canvas, frame, detail)
    }

    private fun aperture(canvas: Canvas, index: Int, energy: Float, swell: Float, alpha: Float, detail: Int) {
        val saved = canvas.save()
        val opening = .72f + .17f * energy + .06f * bass + .2f * swell + .06f * beat
        canvas.scale(.62f * opening, opening)
        if (detail >= 0) glow(canvas, 0f, 0f, 136f, 136f, 0xFFFF9705.toInt(), (.45f + energy * .4f) * alpha)
        portal.alpha = (255f * alpha).toInt()
        canvas.drawRect(-68f, -68f, 68f, 68f, portal)
        val ripples = if (detail < 0) 1 else spectrumCount(detail, 5, 3, 2)
        for (i in 0 until ripples) {
            val p = (t * .49f + index * .37f + i.toFloat() / ripples) % 1f
            rim.color = withAlpha(0xFFFFC036.toInt(), (205f * alpha * (1f - p)).toInt())
            rim.strokeWidth = 1.6f + 3f * (1f - p)
            canvas.drawCircle(0f, 0f, 8f + 68f * p, rim)
        }
        if (detail < 0) {
            rim.color = withAlpha(0xFFFFD17A.toInt(), (210f * alpha).toInt())
            rim.strokeWidth = 4f
            canvas.drawCircle(0f, 0f, 53f, rim)
        } else {
            canvas.rotate(index * 47f + t * 47f)
            rim.color = withAlpha(0xFFFFFBD9.toInt(), (228f * alpha).toInt())
            rim.strokeWidth = 2.3f
            canvas.drawPath(arcs[0], rim)
            if (detail > 0) {
                canvas.rotate(-t * 94f)
                rim.color = withAlpha(0xFFFFBD48.toInt(), (202f * alpha).toInt())
                rim.strokeWidth = 1.5f
                canvas.drawPath(arcs[1], rim)
            }
        }
        canvas.restoreToCount(saved)
    }

    private fun gate(canvas: Canvas, index: Int, energy: Float, age: Float, visibility: Float, detail: Int) {
        val swell = (1f - abs(age - .08f) / .24f).coerceIn(0f, 1f)
        aperture(canvas, index, energy, swell, .62f + .38f * visibility, detail)
        val launch = ((age - .08f) / .28f).coerceIn(0f, 1f)
        val reveal = ((age - .36f) / .18f).coerceIn(0f, 1f)
        val p = if (launch < 1f) launch else 0f
        val travel = (if (openStage) 276f else 137f) * p * p
        val alpha = visibility * (if (launch < 1f) 1f - p * p * p else reveal)
        val saved = canvas.save()
        canvas.translate(travel, 0f)
        if (p > 0f) {
            glow(canvas, 0f, 0f, 100f + travel, 8f, 0xFFFFB300.toInt(), p * .9f * visibility)
            ink.color = withAlpha(0xFFFFF5AD.toInt(), (sin(p * PI) * visibility * 224).toInt())
            canvas.drawPath(trail, ink)
        }
        val length = 84f + 74f * energy + 12f * beat + 23f * swell
        val zoom = if (launch < 1f) 1f + p * .26f else .24f + .76f * reveal
        canvas.scale(length * zoom / 132f, 1f + p * .26f)
        val weapon = arsenal[index % 3]
        val opacity = (255f * alpha).toInt()
        metal.alpha = opacity
        canvas.drawPath(weapon.steel, metal)
        ink.color = withAlpha(0xFFFFFACD.toInt(), opacity)
        canvas.drawPath(weapon.light, ink)
        ink.color = withAlpha(0xFF612C13.toInt(), opacity)
        canvas.drawPath(weapon.shadow, ink)
        if (index % 3 != 0) {
            ink.color = withAlpha(weapon.color, opacity)
            canvas.drawPath(weapon.enamel, ink)
        }
        if (detail > 0) {
            glow(canvas, 132f, 0f, 24f, 1.6f, 0xFFFFF2A2.toInt(), .96f * alpha)
            glow(canvas, 132f, 0f, 2f, 13f, 0xFFFFEB92.toInt(), beat * alpha)
        }
        canvas.restoreToCount(saved)
        glow(canvas, 0f, 0f, 45f, 15f, 0xFFFFDF51.toInt(), .8f)
        if (detail > 0) glow(canvas, 0f, 0f, 9f, 88f, 0xFFFFF4B5.toInt(), .74f)
    }

    private fun drawSparks(canvas: Canvas, frame: SpectrumFrame, detail: Int) {
        sparks.rewind()
        for (i in 0 until spectrumCount(detail, 163, 84, 32)) {
            val p = (t * (.06f + seeds[i] * .15f) + seeds[i + 27]) % 1f
            val x = w * seeds[i + 86] + 16f * u * sin(6f * p + i)
            val y = h * (.758f - p * .638f)
            if (abs(x - w * .5f) < w * .33f && lyricOpacity(frame, y) < .9f) continue
            val r = u * (.5f + seeds[i + 51] * 2f) * sin(p * PI.toFloat())
            sparks.moveTo(x, y - 2.5f * r); sparks.lineTo(x + r, y)
            sparks.lineTo(x, y + 2.5f * r); sparks.lineTo(x - r, y); sparks.close()
        }
        ink.color = withAlpha(0xFFFFDF86.toInt(), (143f + high * 112f).toInt())
        canvas.drawPath(sparks, ink)
    }
}
