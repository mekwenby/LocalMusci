package com.mek.carmusic

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Choose a fixed drawing budget without rebuilding the renderer when the power profile changes. */
internal fun spectrumCount(detail: Int, full: Int, saver: Int, minimum: Int): Int = when (detail) {
    0 -> minimum
    1 -> saver
    else -> full
}

/**
 * Shared stage for the four geometric and signal effects. Coordinates start at the center
 * of the visible stage. Keeping the depth clock separate from the pulse lets a hit accelerate
 * a particle or portal without pulling it backwards as the pulse decays.
 */
internal abstract class ReactiveStageRenderer : SpectrumRenderer {
    protected var halfWidth = 0f
    protected var halfHeight = 0f
    protected var ink = 1f
    protected var mini = false
    protected var solo = false
    protected var live = false
    protected var drive = 0f
    protected var bass = 0f
    protected var hit = 0f
    protected var time = 0f

    private val lyricShade = Paint()
    private var lastMs = -1L
    private var motion = 0.0
    private var bands = FloatArray(0)

    protected fun Float.unit() = if (isFinite()) coerceIn(0f, 1f) else 0f

    protected fun band(position: Float): Float {
        if (!live || bands.isEmpty()) return 0f
        val index = position.unit() * bands.lastIndex
        val left = index.toInt()
        val a = bands[left].unit()
        return a + (bands[min(left + 1, bands.lastIndex)].unit() - a) * (index - left)
    }

    protected fun pen() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    final override fun onSizeChanged(frame: SpectrumFrame) {
        halfWidth = frame.width * .5f
        if (halfWidth <= 0f || frame.height <= 0f) return
        val side = min(frame.width, frame.height)
        mini = side < frame.dp(125f)
        ink = max(.65f, min(frame.dp(1.4f), side * .0025f))
        val bg = frame.palette.background
        lyricShade.shader = RadialGradient(
            0f, 0f, 1f, intArrayOf(withAlpha(bg, 228), withAlpha(bg, 201), withAlpha(bg, 0)),
            floatArrayOf(0f, .62f, 1f), Shader.TileMode.CLAMP,
        )
        configure(frame.palette)
    }

    final override fun draw(canvas: Canvas, frame: SpectrumFrame) {
        if (halfWidth <= 0f || frame.height <= 0f) return
        solo = frame.spectrumOnly
        val top = frame.height * if (mini) .04f else .15f
        val bottom = when {
            mini -> frame.height * .96f
            frame.lyricsBottom > 0f -> frame.lyricsBottom.coerceIn(frame.height * .46f, frame.height * .90f)
            else -> frame.height * .72f
        }
        halfHeight = (bottom - top) * .5f
        live = frame.playing && frame.hasSignal
        bands = if (frame.displayBands.isEmpty()) frame.bands else frame.displayBands
        bass = if (live) frame.bass.unit() else 0f
        hit = if (live) frame.audioPulse.unit() else 0f
        drive = if (live) max(frame.beatEnv.unit(), (frame.level * 2.5f).unit()) else 0f
        // Fresh PCM may be digital silence. Settle at the current phase until sound returns.
        val moving = live && (drive > .002f || hit > .002f || bands.any { it.unit() > .01f })
        if (moving && lastMs >= 0L) {
            val dt = (frame.animMs - lastMs).coerceIn(0L, 100L)
            motion += dt * (.00070 + .00060 * drive + .00140 * hit)
        }
        lastMs = if (moving) frame.animMs else -1L
        time = motion.toFloat()

        canvas.drawColor(frame.palette.background)
        canvas.save()
        val center = top + halfHeight
        canvas.translate(halfWidth, center)
        render(canvas, frame)
        if (!solo && !mini) {
            // Soften crossing lights beneath the current row, even while the user scrubs.
            val offset = if (frame.anchorVisible) frame.anchorCenterY - center else 0f
            canvas.translate(0f, offset)
            canvas.scale(halfWidth * .97f, halfHeight * .55f)
            canvas.drawRect(-1f, -1f, 1f, 1f, lyricShade)
        }
        canvas.restore()
    }

    protected abstract fun configure(colors: LedPalette)
    protected abstract fun render(canvas: Canvas, frame: SpectrumFrame)
}

/** 日冕光环 — a black eclipse, twin mirrored spectra and curling jets of hot plasma. */
internal class RadialCoronaRenderer : ReactiveStageRenderer() {
    private val count = 144
    private val dx = FloatArray(count) { cos(2.0 * PI * it / count).toFloat() }
    private val dy = FloatArray(count) { sin(2.0 * PI * it / count).toFloat() }
    private val rays = FloatArray(count * 4)
    private val sparks = FloatArray(count * 2)
    private val loops = Path()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lens = Paint()
    private val rim = pen()
    private val flare = pen()
    private val filament = pen()

    override fun configure(colors: LedPalette) {
        val gold = colors.accent
        val amber = colors.secondary
        val rose = colors.hot
        val light = blend(gold, Color.WHITE, .68f)
        lens.shader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(light, withAlpha(amber, 118), withAlpha(rose, 0)),
            floatArrayOf(0f, .31f, 1f), Shader.TileMode.CLAMP,
        )
        glow.shader = RadialGradient(
            0f, 0f, 1.78f,
            intArrayOf(
                withAlpha(rose, 0), withAlpha(rose, 20), withAlpha(amber, 120),
                light, withAlpha(amber, 186), withAlpha(rose, 60), withAlpha(rose, 0),
            ),
            floatArrayOf(.38f, .49f, .548f, .562f, .59f, .716f, 1f), Shader.TileMode.CLAMP,
        )
        rim.shader = SweepGradient(
            0f, 0f, intArrayOf(light, gold, rose, amber, light, gold, rose, amber, light), null,
        )
        flare.shader = rim.shader
        filament.color = light
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        // A wider eclipse frames the words. In the unobstructed view the sun is circular.
        val radius = min(halfWidth, halfHeight) * .623f
        val rx = if (solo || mini) radius else halfWidth * .695f
        val ry = if (solo || mini) radius else halfHeight * .57f
        val breathe = 1f + .034f * bass + .052f * hit
        if ((solo || mini) && frame.detail > 0) {
            // Two anamorphic flares continue the rim across the wide in-car display.
            lens.alpha = (126 + 78 * drive + 48 * hit).toInt()
            for (side in -1..1 step 2) {
                canvas.save()
                canvas.translate(side * rx * breathe, 0f)
                canvas.scale(side * (halfWidth - rx), ink * (8f + drive * 5f + hit * 12f))
                canvas.drawRect(0f, -1f, 1f, 1f, lens)
                canvas.scale(1f, .14f)
                canvas.drawRect(0f, -1f, 1f, 1f, lens)
                canvas.restore()
            }
        }
        canvas.save()
        canvas.scale(rx * breathe, ry * breathe)
        glow.alpha = (133 + 81 * drive + 41 * hit).toInt()
        canvas.drawCircle(0f, 0f, 1.78f, glow)
        canvas.rotate((time * 4.5f) % 360f)
        val hair = (ink / min(rx, ry)).coerceIn(.004f, .033f)
        val stride = if (mini) 2 else spectrumCount(frame.detail, 1, 2, 3)
        var n = 0
        var glitter = 0
        loops.rewind()
        for (i in 0 until count step stride) {
            val x = dx[i]
            val y = dy[i]
            val power = band(1f - abs(2f * i / count - 1f))
            val flicker = .5f + .5f * sin(time * 2.7f + i * 2.4f)
            val length = 1.035f + power * (.37f + flicker * .33f + .20f * hit)
            rays[n++] = x * 1.015f
            rays[n++] = y * 1.015f
            rays[n++] = x * length
            rays[n++] = y * length
            if (frame.detail > 0 && power > .12f && i % 3 == 0) {
                val distance = length + .048f + .072f * flicker
                sparks[glitter++] = x * distance
                sparks[glitter++] = y * distance
            }
            if (i % (if (frame.detail == 1) 16 else 8) == 0) {
                // Both feet of each loop sit on the photosphere. The control points lift
                // away from the surface and lean into the angular motion of the rim.
                val next = (i + 5) % count
                val height = 1.06f + power * (.6f + .18f * hit)
                val curl = .16f * sin(time * 1.7f + i)
                loops.moveTo(x, y)
                loops.cubicTo(
                    x * height - y * curl, y * height + x * curl,
                    dx[next] * height - y * curl, dy[next] * height + x * curl,
                    dx[next], dy[next],
                )
            }
        }
        flare.strokeWidth = hair * 3.3f
        flare.alpha = (54 + drive * 55).toInt()
        if (frame.detail > 0) canvas.drawLines(rays, 0, n, flare)
        flare.strokeWidth = hair
        flare.alpha = (124 + 80 * drive + 48 * hit).toInt()
        canvas.drawLines(rays, 0, n, flare)
        canvas.drawPath(loops, flare)
        rim.strokeWidth = hair * 2.7f
        rim.alpha = 238
        canvas.drawCircle(0f, 0f, 1f, rim)
        rim.alpha = 98
        rim.strokeWidth = hair * .72f
        canvas.drawCircle(0f, 0f, .94f, rim)
        filament.strokeWidth = hair * 1.8f
        filament.alpha = (150 + 95 * hit).toInt()
        if (glitter > 0) canvas.drawPoints(sparks, 0, glitter, filament)
        filament.strokeWidth = hair
        canvas.drawArc(-1f, -1f, 1f, 1f, -15f, 44f, false, filament)
        canvas.drawArc(-1f, -1f, 1f, 1f, 165f, 44f, false, filament)
        canvas.restore()
    }
}

/** 时光隧道 — faceted gates and banks of lights advancing along the tunnel walls. */
internal class TimeTunnelRenderer : ReactiveStageRenderer() {
    private val portal = Path()
    private val rails = FloatArray(8 * 4)
    private val cornersX = floatArrayOf(-.69f, .69f, 1f, 1f, .69f, -.69f, -1f, -1f)
    private val cornersY = floatArrayOf(-1f, -1f, -.53f, .53f, 1f, 1f, .53f, -.53f)
    private val streaks = FloatArray(96 * 4)
    private val haze = Paint()
    private val neon = pen()
    private val lamps = pen()

    override fun configure(colors: LedPalette) {
        val cyan = colors.accent
        val pink = colors.secondary
        val gold = colors.hot
        haze.shader = RadialGradient(
            0f, 0f, 1.2f,
            intArrayOf(withAlpha(cyan, 0), withAlpha(cyan, 21), withAlpha(pink, 48), withAlpha(pink, 0)),
            floatArrayOf(.18f, .53f, .78f, 1f), Shader.TileMode.CLAMP,
        )
        neon.shader = LinearGradient(
            -1f, -.25f, 1f, .25f, intArrayOf(cyan, blend(cyan, pink, .48f), pink),
            null, Shader.TileMode.CLAMP,
        )
        lamps.shader = LinearGradient(
            0f, -1f, 0f, 1f, intArrayOf(pink, gold, cyan), null, Shader.TileMode.CLAMP,
        )
        portal.rewind()
        for (i in cornersX.indices) {
            val x = cornersX[i]
            val y = cornersY[i]
            if (i == 0) portal.moveTo(x, y) else portal.lineTo(x, y)
            rails[i * 4] = x * .08f
            rails[i * 4 + 1] = y * .08f
            rails[i * 4 + 2] = x * 1.09f
            rails[i * 4 + 3] = y * 1.09f
        }
        portal.close()
    }

    override fun render(canvas: Canvas, frame: SpectrumFrame) {
        val hair = (ink / min(halfWidth, halfHeight)).coerceIn(.002f, .02f)
        val gates = if (mini) 7 else spectrumCount(frame.detail, 13, 9, 6)
        val beams = if (mini) 5 else spectrumCount(frame.detail, 12, 8, 4)
        val far = if (solo || mini) .074f else .22f
        val speed = time * .143f
        canvas.save()
        canvas.scale(halfWidth, halfHeight * .96f)
        haze.alpha = (109 + 98 * drive + 48 * hit).toInt()
        if (frame.detail > 0) canvas.drawRect(-1f, -1f, 1f, 1f, haze)
        neon.alpha = if (solo) 88 else 47
        neon.strokeWidth = hair
        canvas.drawLines(rails, neon)
        for (i in 0 until gates) {
            val phase = (speed + i.toFloat() / gates) % 1f
            val power = band(i.toFloat() / (gates - 1))
            val size = far + (1.08f - far) * phase * phase
            val fade = min(1f, (1f - phase) * 13f)
            val strength = fade * phase * (.34f + .55f * power + .22f * hit)
            canvas.save()
            canvas.scale(size, size)
            neon.strokeWidth = hair * (1.1f + 2.4f * power + 1.1f * hit)
            neon.alpha = (255 * strength).toInt().coerceIn(0, 255)
            canvas.drawPath(portal, neon)
            neon.strokeWidth *= 3.7f
            neon.alpha = (58 * strength).toInt()
            if (frame.detail > 0) canvas.drawPath(portal, neon)
            canvas.restore()
        }
        // One frequency per light, with a tapered travel distance towards the vanishing point.
        var n = 0
        for (wall in 0..7) {
            val next = (wall + 1) % 8
            for (j in 0 until beams) {
                val p = (j + .5f) / beams
                val x = cornersX[wall] + p * (cornersX[next] - cornersX[wall])
                val y = cornersY[wall] + p * (cornersY[next] - cornersY[wall])
                val phase = (j * .618f + wall * .35f + speed * 1.63f) % 1f
                val energy = band((wall % 4 + p) * .25f)
                val depth = far + phase * phase * (1.02f - far)
                val tail = (.018f + energy * (.21f + .15f * hit)) * phase * min(1f, (1f - phase) * 11f)
                streaks[n++] = x * depth
                streaks[n++] = y * depth
                streaks[n++] = x * (depth - tail)
                streaks[n++] = y * (depth - tail)
            }
        }
        lamps.alpha = (31 + drive * 18).toInt()
        lamps.strokeWidth = hair * 5f
        if (frame.detail == 2) canvas.drawLines(streaks, 0, n, lamps)
        lamps.alpha = (112 + 82 * drive + 60 * hit).toInt()
        lamps.strokeWidth = hair * (1f + hit * .8f)
        canvas.drawLines(streaks, 0, n, lamps)
        canvas.restore()
    }
}
