package com.mek.carmusic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import androidx.media3.common.util.UnstableApi
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/** Four broad bands from the existing mono PCM tap. Only the active row requests frames. */
@UnstableApi
internal class TrackMeter(context: Context, color: Int) : View(context) {
    private val ticker = VisualTicker(this, VisualKind.DISC, ::sample)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val input = FloatArray(512)
    private val bars = FloatArray(4)
    private val levels = FloatArray(4)
    private var running = false
    private var lastTick = 0L

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun bind(selected: Boolean, playing: Boolean) {
        visibility = if (selected) VISIBLE else GONE
        if (running == (selected && playing)) return
        running = selected && playing
        lastTick = 0L
        if (running) ticker.start() else ticker.stop()
        bars.fill(0f)
        invalidate()
    }

    private fun sample(now: Long) {
        levels.fill(0f)
        val rate = SpectrumAudioTap.sampleRate
        if (rate > 0 && SystemClock.elapsedRealtime() - SpectrumAudioTap.lastWriteMs < 300 &&
            SpectrumAudioTap.copyLatest(input, input.size)) {
            // Differences of three low-pass filters, split near 180 Hz, 900 Hz and 4 kHz.
            val low = 1f - exp(-1131f / rate)
            val mid = 1f - exp(-5655f / rate)
            val high = 1f - exp(-25133f / rate)
            var a = 0f
            var b = 0f
            var c = 0f
            for (x in input) {
                if (!x.isFinite()) continue
                a += low * (x - a)
                b += mid * (x - b)
                c += high * (x - c)
                levels[0] += abs(a)
                levels[1] += abs(b - a)
                levels[2] += abs(c - b)
                levels[3] += abs(x - c)
            }
        }
        val dt = if (lastTick == 0L) .033f else (now - lastTick) / 1_000_000_000f
        lastTick = now
        for (i in bars.indices) {
            val magnitude = levels[i] * (14f + 5f * i) / input.size
            val target = magnitude / (1f + magnitude)
            bars[i] += (target - bars[i]) * (1f - exp(-dt / if (target > bars[i]) .035f else .15f))
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val step = width / 4f
        val cy = height * .5f
        for (i in bars.indices) {
            if (!running && (i == 0 || i == 3)) continue
            val half = if (running) cy * (.12f + .88f * bars[i]) else cy * .57f
            val x = step * (i + .5f)
            val r = step * .31f
            canvas.drawRoundRect(x - r, cy - half, x + r, cy + half, r, r, paint)
        }
    }
}

/** Single covers keep the normal loader and placeholder. The other variants share its bounds. */
internal fun CoverView.bindPlaylistArt(playlist: UserPlaylist?) {
    val paths = playlist?.coverPaths.orEmpty()
    setCover(playlist?.coverPath ?: paths.firstOrNull())
    foreground = when {
        playlist?.id == -1L -> PlaylistArt(theme, emptyList())
        paths.size >= 2 -> PlaylistArt(theme, paths.take(4))
        else -> null
    }
}

private class PlaylistArt(private val theme: MusicTheme, private val paths: List<String>) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val edge = Path()
    private val heart = Path().apply {
        moveTo(0f, .27f)
        cubicTo(-.63f, -.15f, -.16f, -.45f, 0f, -.19f)
        cubicTo(.16f, -.45f, .63f, -.15f, 0f, .27f)
        close()
    }
    private val images = arrayOfNulls<Bitmap>(paths.size)
    private val crop = Rect()
    private val destination = RectF()
    private var requested = false

    override fun onBoundsChange(bounds: Rect) {
        val radius = min(bounds.width(), bounds.height()) * if (theme == MusicTheme.APPLE_MUSIC) .035f else .13f
        edge.rewind()
        edge.addRoundRect(RectF(bounds), radius, radius, Path.Direction.CW)
        if (paths.isEmpty() && !bounds.isEmpty) {
            paint.shader = LinearGradient(0f, 0f, bounds.width().toFloat(), bounds.height().toFloat(),
                blend(theme.accent, theme.secondary, .38f), blend(theme.accent, Color.BLACK, .4f), Shader.TileMode.CLAMP)
        }
    }

    override fun draw(canvas: Canvas) {
        val state = canvas.save()
        canvas.clipPath(edge)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (paths.isEmpty()) {
            canvas.drawRect(bounds, paint)
            canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
            canvas.scale(min(w, h), min(w, h))
            val gradient = paint.shader
            paint.shader = null
            paint.color = Color.WHITE
            canvas.drawPath(heart, paint)
            paint.shader = gradient
        } else {
            if (!requested) {
                requested = true
                paths.forEachIndexed { i, path ->
                    CoverLoader.load(path) { images[i] = it; invalidateSelf() }
                }
            }
            // With two available covers use a diagonal pairing. Center-crop every tile.
            for (i in 0..3) {
                val index = if (paths.size == 2 && i >= 2) 3 - i else i % paths.size
                val source = images[index] ?: continue
                val side = min(source.width, source.height)
                val left = (source.width - side) / 2
                val top = (source.height - side) / 2
                crop.set(left, top, left + side, top + side)
                val x = bounds.left + (i % 2) * w * .5f
                val y = bounds.top + (i / 2) * h * .5f
                destination.set(x, y, x + w * .5f, y + h * .5f)
                canvas.drawBitmap(source, crop, destination, paint)
            }
        }
        canvas.restoreToCount(state)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
