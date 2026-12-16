package com.mek.carmusic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** The city and the overhead gantries are static plates. The trains run between them. */
internal class CyberCityArtwork(context: Context) : FutureArtwork {
    private val night = BitmapFactory.decodeResource(context.resources, R.drawable.city_night)
    private val gantry = BitmapFactory.decodeResource(context.resources, R.drawable.city_gantry)
    private val coach = BitmapFactory.decodeResource(context.resources, R.drawable.city_car)
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lights = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shell = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(-108f, 0f, 110f, 0f,
            intArrayOf(0xff191528.toInt(), 0xff454054.toInt(), 0xff131326.toInt(),
                0xff0c0b16.toInt(), 0xff2f2538.toInt(), 0xff140e1a.toInt()),
            floatArrayOf(0f, .15f, .26f, .79f, .95f, 1f), Shader.TileMode.CLAMP)
    }
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 6f, 0f, 142f,
            intArrayOf(0xff17253c.toInt(), 0xff080813.toInt(), 0xff160b1a.toInt(), 0xff380c23.toInt()),
            null, Shader.TileMode.CLAMP)
    }
    private val red = bloom(0xffff305e.toInt())
    private val cyan = bloom(0xff3beaff.toInt())
    private val pink = bloom(0xffff4492.toInt())
    private val beam = Paint().apply {
        shader = LinearGradient(0f, 0f, 300f, 0f, 0xffff70a7.toInt(), 0x00ff317b, Shader.TileMode.CLAMP)
    }
    private val floor = RectF(0f, 0f, WIDTH, HEIGHT)
    private val pylons = RectF(500f, 440f, WIDTH, 850f)
    private val nose = Path().apply {
        moveTo(-110f, 20f)
        quadTo(-102f, 0f, -55f, 0f)
        lineTo(34f, 3f)
        cubicTo(92f, 4f, 85f, 35f, 107f, 121f)
        quadTo(117f, 169f, 91f, 213f)
        quadTo(4f, 235f, -84f, 211f)
        lineTo(-110f, 178f)
        close()
    }
    private val windshield = Path().apply {
        moveTo(-82f, 30f)
        quadTo(-80f, 6f, -42f, 7f)
        lineTo(48f, 10f)
        quadTo(81f, 12f, 84f, 49f)
        lineTo(104f, 135f)
        quadTo(17f, 150f, -59f, 128f)
        close()
    }
    private val lower = Path().apply {
        moveTo(-59f, 164f)
        quadTo(13f, 179f, 100f, 166f)
        lineTo(90f, 210f)
        quadTo(25f, 226f, -49f, 213f)
        close()
    }
    private val lamp = Path().apply {
        moveTo(-27f, -7f)
        lineTo(17f, -3f)
        lineTo(27f, 8f)
        lineTo(-19f, 5f)
        close()
    }
    private val vertices = FloatArray((MESH + 1) * 4)
    private val rainSeeds = Random(3921).let { r -> FloatArray(DROPS * 4) { r.nextFloat() } }
    private val rainLines = FloatArray(DROPS * 4)
    private val windows = floatArrayOf(
        60f, 295f, 171f, 310f, 119f, 531f, 207f, 709f, 431f, 531f, 490f, 561f,
        630f, 544f, 782f, 261f, 788f, 282f, 882f, 436f, 1007f, 352f, 1057f, 318f,
        1108f, 182f, 1178f, 172f, 1342f, 277f, 1445f, 241f, 1481f, 390f,
    )
    private var width = 0f
    private var height = 0f
    private var scale = 1f
    private var weather = .2f
    private var weatherTarget = .2f
    private var season = 0
    private var trackTime = 0L
    private var lastFrameMs = -1L

    override fun resize(w: Int, h: Int) {
        width = w.toFloat()
        height = h.toFloat()
        // Cover the entire toolbar and skyline. The city, tracks and train share one
        // uniform crop so the setting sun stays round and the train stays on its rails.
        scale = max(width / WIDTH, height / HEIGHT)
    }

    override fun changeTrack() {
        season = (season + 1) % 4
        weatherTarget = when (season) {
            1 -> .95f
            2 -> .42f
            3 -> .74f
            else -> .2f
        }
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame, cover: Bitmap?, progress: Float) {
        if (scale <= 0f || width <= 0f || height <= 0f) return
        if (frame.playing) {
            // Exclude the host's half-second spectrum decay while playback is paused.
            if (lastFrameMs >= 0L) trackTime += (frame.animMs - lastFrameMs).coerceAtLeast(0L)
            lastFrameMs = frame.animMs
            weather += (weatherTarget - weather) * (1f - exp(-frame.deltaSec.coerceIn(0f, .12f) * .76f))
        } else lastFrameMs = -1L
        val live = frame.playing && frame.hasSignal
        val bass = if (live) safe(frame.bass) else 0f
        val hit = if (live) safe(frame.audioPulse) else 0f
        val level = if (live) safe(frame.level) else 0f
        val detail = if (width < 520f) 0 else frame.detail
        val save = canvas.save()
        canvas.clipRect(0f, 0f, width, height)
        canvas.translate((width - WIDTH * scale) * .5f, (height - HEIGHT * scale) * .55f)
        canvas.scale(scale, scale)
        image.alpha = 255
        canvas.drawBitmap(night, null, floor, image)
        val seconds = trackTime / 1000f
        halo(canvas, red, 569f, 381f, 351f, 303f, 23f + 42f * bass + 25f * (1f - weather))
        halo(canvas, cyan, 107f, 487f, 363f, 540f, 13f + weather * 24f + level * 49f)
        halo(canvas, pink, 1350f, 425f, 409f, 309f, 7f + 34f * weather + hit * 15f)
        buildings(canvas, frame, seconds, live, detail)
        if (detail > 0) rain(canvas, seconds, 0, if (detail == 1) 60 else 116, 0, level)

        // One pass is 16 seconds at a constant speed in *world* depth. Draw the next
        // train first so the last car of the earlier train can hide its approaching cab.
        val front = 1.02f - (trackTime % 16_000L) * (SPACING / 16_000f)
        train(canvas, front + SPACING, detail, hit, level)
        train(canvas, front, detail, hit, level)
        image.alpha = 255
        canvas.drawBitmap(gantry, null, pylons, image)
        if (detail > 0) {
            reflection(canvas, front, hit)
            reflection(canvas, front + SPACING, hit)
        }
        halo(canvas, pink, 530f, 614f, 146f, 76f, 69f + 43f * hit)
        rain(canvas, seconds, 116, when (detail) { 0 -> 28; 1 -> 64; else -> 104 }, 1, level)
        if (detail == 2) rain(canvas, seconds, 220, 48, 2, level)
        canvas.restoreToCount(save)
    }

    private fun buildings(canvas: Canvas, frame: SpectrumFrame, t: Float, live: Boolean, detail: Int) {
        val bands = frame.displayBands
        val count = windows.size / 2
        for (i in 0 until count) {
            val x = windows[i * 2]
            val y = windows[i * 2 + 1]
            val level = if (live && bands.isNotEmpty()) safe(bands[i * bands.size / count]) else 0f
            val light = .55f + .45f * sin(t * (.68f + i * .057f) + i * 28.32f)
            val strength = (light * 36f + level * 162f)
            if (detail > 0) halo(canvas, cyan, x, y, 21f, 13f, strength * .69f)
            lights.color = withAlpha(0xffb8faff.toInt(), strength.toInt())
            val size = if (x > 320f && x < 940f) 1.5f else 3.6f
            canvas.drawRect(x - size, y - 1.5f, x + size, y + 1.5f, lights)
        }
        if (detail > 0) {
            // Obstruction lights on two roofs, blinking on alternating cycles.
            val pulse = .5f + .5f * sin(t * 2.3f)
            halo(canvas, red, 906f, 139f, 12f, 12f, 214f * pulse * pulse)
            halo(canvas, red, 925f, 139f, 11f, 11f, 162f * pulse * pulse)
        }
    }

    private fun rain(canvas: Canvas, t: Float, offset: Int, count: Int, layer: Int, level: Float) {
        var n = 0
        for (i in offset until offset + count) {
            val j = i * 4
            val velocity = (240f + 265f * layer) * (.64f + .73f * rainSeeds[j + 2])
            val y = (rainSeeds[j] * 790f + t * velocity) % 790f + 64f
            val size = (6f + 9f * layer) * (.44f + .96f * rainSeeds[j + 3])
            val slope = .21f + weather * .079f
            val x = rainSeeds[j + 1] * 1820f - slope * y
            rainLines[n++] = x
            rainLines[n++] = y
            rainLines[n++] = x - size * slope
            rainLines[n++] = y + size
        }
        lights.color = withAlpha(0xffcbeaff.toInt(), (29f + layer * 7f + 26f * weather + 16f * level).toInt())
        lights.strokeWidth = .66f + layer * .37f
        canvas.drawLines(rainLines, 0, n, lights)
    }

    private fun roof(u: Float) = 613f - u * (95f + 52f * u)
    private fun wheel(u: Float) = 613f + u * (20f + 60f * u)

    /** A hand-drawn coach material is projected onto each carriage side. The two
     * height curves follow the gradual rise of the elevated guideway in the foreground. */
    private fun train(canvas: Canvas, front: Float, detail: Int, hit: Float, level: Float) {
        if (front + CAR_COUNT * CAR_LENGTH <= .68f || front > 4.92f) return
        val mesh = if (detail == 0) 4 else MESH
        val stride = 2 * (mesh + 1)
        val opacity = ((4.92f - front) * .55f).coerceIn(0f, 1f)
        for (car in CAR_COUNT - 1 downTo 0) {
            val near = front + car * CAR_LENGTH
            if (near + CAR_LENGTH < .68f || near > 5.5f) continue
            for (i in 0..mesh) {
                val depth = near + CAR_LENGTH * (1f - i.toFloat() / mesh)
                val u = 1f / max(.63f, depth)
                val x = 490f + 735f * u
                vertices[2 * i] = x
                vertices[2 * i + 1] = roof(u)
                vertices[stride + 2 * i] = x
                vertices[stride + 2 * i + 1] = wheel(u)
            }
            val fog = ((5.48f - near) * .32f).coerceIn(0f, 1f) * opacity
            image.alpha = (255f * fog).toInt()
            canvas.drawBitmapMesh(coach, mesh, 1, vertices, 0, null, 0, image)
            if (detail == 0 || near > 3.7f) continue
            val middle = 1f / max(.6f, near + CAR_LENGTH * .5f)
            val x = 490f + 735f * middle
            val y = roof(middle) * .55f + wheel(middle) * .45f
            val pulse = .5f + .5f * sin(trackTime * .002f + car * 1.8f)
            halo(canvas, pink, x, y, 204f * middle, 67f * middle,
                (26f + 38f * pulse + 51f * level + 27f * hit) * fog)
        }
        if (front < .65f || front >= 4.92f) return
        val u = 1f / front
        val y = roof(u)
        val state = canvas.save()
        canvas.translate(490f + u * 805f, y)
        canvas.scale(u, (wheel(u) - y) / 224f)
        shell.alpha = (255f * opacity).toInt()
        glass.alpha = shell.alpha
        canvas.drawPath(nose, shell)
        canvas.drawPath(windshield, glass)
        ink.color = withAlpha(0xff0b0912.toInt(), (242f * opacity).toInt())
        canvas.drawPath(lower, ink)
        ink.strokeWidth = 1.6f
        ink.color = withAlpha(0xffa3def8.toInt(), (88f * opacity).toInt())
        canvas.drawLine(-66f, 9f, 43f, 12f, ink)
        canvas.drawLine(-85f, 33f, -63f, 126f, ink)
        if (detail > 0) {
            beam.alpha = (opacity * (139f + 80f * hit)).toInt()
            canvas.drawRect(54f, 151f, 354f, 154f, beam)
            canvas.drawRect(54f, 145f, 270f, 146f, beam)
            halo(canvas, red, 17f, 151f, 215f, 59f, 161f * opacity)
        }
        ink.color = withAlpha(0xffff618c.toInt(), (229f * opacity).toInt())
        ink.strokeWidth = 3f
        canvas.drawLine(-35f, 157f, 73f, 158f, ink)
        for (i in 0..1) {
            val x = if (i == 0) -35f else 79f
            halo(canvas, red, x, 151f, 78f, 37f, (194f + 61f * hit) * opacity)
            val saved = canvas.save()
            canvas.translate(x, 151f)
            if (i == 1) canvas.scale(-.91f, 1f)
            ink.color = withAlpha(0xffff577a.toInt(), (255f * opacity).toInt())
            canvas.drawPath(lamp, ink)
            canvas.scale(.86f, .72f)
            ink.color = withAlpha(0xffffecea.toInt(), (255f * opacity).toInt())
            canvas.drawPath(lamp, ink)
            canvas.restoreToCount(saved)
        }
        canvas.restoreToCount(state)
    }

    private fun reflection(canvas: Canvas, front: Float, hit: Float) {
        if (front < .66f || front > 3.9f) return
        val u = 1f / front
        val x = 490f + 705f * u
        val y = wheel(u) + 37f * u
        val alpha = (1f - (y - 753f) / 110f).coerceIn(0f, 1f)
        halo(canvas, pink, x, y, 62f * u, 125f * u, (82f + 46f * hit) * alpha)
        lights.strokeWidth = 1.4f
        for (j in 0 until 12) {
            val py = y + (j - 3f) * 4f * u
            val spread = 5f + 10f * rainSeeds[j]
            val px = x + 13f * sin(j * 7.9f + trackTime * .004f) * u
            lights.color = withAlpha(0xffff8d9e.toInt(), ((108f - 8f * j) * alpha * u).toInt())
            canvas.drawLine(px - spread, py, px + spread, py + 1.4f, lights)
        }
    }

    private fun bloom(color: Int) = Paint().apply {
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(color, withAlpha(color, 84), withAlpha(color, 0)),
            floatArrayOf(0f, .31f, 1f), Shader.TileMode.CLAMP)
    }

    private fun halo(canvas: Canvas, paint: Paint, x: Float, y: Float, rx: Float, ry: Float, intensity: Float) {
        if (intensity < 1f) return
        paint.alpha = intensity.toInt().coerceAtMost(255)
        val state = canvas.save()
        canvas.translate(x, y)
        canvas.scale(rx, ry)
        canvas.drawRect(-1f, -1f, 1f, 1f, paint)
        canvas.restoreToCount(state)
    }

    private fun safe(value: Float) = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    private companion object {
        const val WIDTH = 1536f
        const val HEIGHT = 1024f
        const val MESH = 8
        const val CAR_COUNT = 5
        const val CAR_LENGTH = .6f
        const val SPACING = 3.9f
        const val DROPS = 268
    }
}
