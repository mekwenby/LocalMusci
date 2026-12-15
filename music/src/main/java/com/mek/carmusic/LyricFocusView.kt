package com.mek.carmusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Fixed lyric presentations. Text and hit areas use the same measured, wrapped layouts. */
class LyricFocusView(
    context: Context,
    @Suppress("UNUSED_PARAMETER") theme: MusicTheme,
    private val scale: Float,
    private val mode: LyricMode,
    private val seekTo: (Long) -> Unit = {},
) : View(context) {
    private var lyrics = Lyrics()
    private var appearance = LyricAppearance()
    private var activeIndex = -1
    private var positionMs = 0L
    private var updatedAtMs = 0L
    private var durationMs = 0L
    private var playing = false
    private var fontSizePercent = 100
    private var transitionStartMs = 0L
    private var transitionMs = 320f
    private var lineEndMs = 0L
    private var words: LyricWordPainter? = null
    private val anchorLocation = IntArray(2)
    private val plate = Paint(Paint.ANTI_ALIAS_FLAG)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var touchIndex = -1
    private var touchX = 0f
    private var touchY = 0f
    private val timed = mode == LyricMode.KARAOKE || mode == LyricMode.WORD
    private val neighbours = mode == LyricMode.FOCUS || mode == LyricMode.KARAOKE
    private val ticker = VisualTicker(this, VisualKind.LYRICS) { invalidate() }

    private class Row(
        val layout: StaticLayout,
        val index: Int,
        val color: Int,
        val ratio: Float,
    ) {
        var top = 0f
        var zoom = 1f
        var drawnTop = 0f
        var drawnZoom = 1f
        var prior: Row? = null
        val height get() = layout.height * zoom
        val drawnHeight get() = layout.height * drawnZoom
        val width = (0 until layout.lineCount).maxOfOrNull {
            layout.getLineRight(it) - layout.getLineLeft(it)
        } ?: 0f
    }

    private val rows = ArrayList<Row>(5)
    private var current: Row? = null
    private var outgoing: Row? = null
    private var fromTop = 0f
    private var fromZoom = 1f

    init {
        tag = "lyric_" + mode.name.lowercase()
        isClickable = true
        isFocusable = true
    }

    private fun dp(value: Float) = value * scale * resources.displayMetrics.density

    fun setLyrics(value: Lyrics) {
        lyrics = value
        activeIndex = -1
        touchIndex = -1
        contentDescription = null
        rebuild()
        invalidate()
    }

    fun setAppearance(value: LyricAppearance) {
        if (appearance == value) return
        appearance = value
        rebuild()
        invalidate()
    }

    fun setFontSizePercent(value: Int) {
        val percent = value.coerceIn(70, 160)
        if (fontSizePercent == percent) return
        fontSizePercent = percent
        rebuild()
        invalidate()
    }

    fun setTrackDuration(value: Long) {
        if (durationMs == value) return
        durationMs = value
        prepareTiming()
        invalidate()
    }

    fun setPlaying(value: Boolean) {
        if (playing == value) return
        val now = SystemClock.uptimeMillis()
        positionMs = positionAt(now)
        updatedAtMs = now
        playing = value
        if (playing) ticker.request() else {
            ticker.stop()
            finishTransition()
            invalidate()
        }
    }

    private fun positionAt(now: Long): Long =
        if (playing) positionMs + (now - updatedAtMs).coerceAtLeast(0L) else positionMs

    fun setPosition(positionMs: Long, durationMs: Long, playing: Boolean) {
        val now = SystemClock.uptimeMillis()
        val index = lyrics.currentIndex(positionMs)
        val lineChanged = index != activeIndex
        val stateChanged = playing != this.playing
        val moved = this.positionMs != positionMs
        val advance = this.playing && playing && !appearance.reducedMotion && activeIndex >= 0 &&
            index == activeIndex + 1 && abs(positionMs - positionAt(now)) < 750L
        val durationChanged = this.durationMs != durationMs
        this.positionMs = positionMs
        this.durationMs = durationMs
        this.playing = playing
        updatedAtMs = now
        if (lineChanged) {
            activeIndex = index
            contentDescription = activeLineText()?.let { "当前歌词：$it" }
            rebuild(advance)
        } else if (durationChanged) {
            prepareTiming()
        }
        // A normal progress sample updates the playback clock without repainting static text.
        val followsTime = timed || (mode == LyricMode.FLOAT && !appearance.reducedMotion)
        if (!playing && stateChanged) {
            ticker.stop()
            finishTransition()
        }
        if (lineChanged || stateChanged || (followsTime && (moved || durationChanged))) {
            if (playing) ticker.request() else invalidate()
        }
    }

    internal fun visibleLineTexts(): List<String> = rows.map { it.layout.text.toString() }
    internal fun activeLineText(): String? = lyrics.lines.getOrNull(activeIndex)?.text

    internal fun karaokeFraction(): Float {
        val line = lyrics.lines.getOrNull(activeIndex) ?: return 0f
        return LyricTiming.fraction(positionAt(SystemClock.uptimeMillis()), line.timeMs, lineEndMs)
    }

    fun readActiveLineAnchor(out: FloatArray): Boolean {
        val row = current ?: return false
        if (row.drawnHeight <= 0f) return false
        getLocationInWindow(anchorLocation)
        val top = anchorLocation[1] + row.drawnTop
        out[0] = top + row.drawnHeight * .5f
        out[1] = top
        out[2] = top + row.drawnHeight
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuild()
    }

    private fun finishTransition() {
        outgoing = null
        transitionStartMs = 0L
        for (i in rows.indices) rows[i].prior = null
    }

    private fun prepareTiming() {
        lineEndMs = LyricTiming.lineEndMs(lyrics.lines, activeIndex, durationMs)
        val layout = current?.layout
        words = if (timed && layout != null) {
            LyricWordPainter(layout, appearance, lyrics.lines[activeIndex], lineEndMs, mode == LyricMode.WORD)
        } else null
    }

    private fun rebuild(advance: Boolean = false) {
        finishTransition()
        val old = current
        val incoming = if (advance) rows.lastOrNull { it.index == activeIndex } else null
        val previous = if (advance && mode == LyricMode.FLOAT) rows.toList() else null
        rows.clear()
        current = null
        words = null
        val line = lyrics.lines.getOrNull(activeIndex) ?: return
        if (width <= 0 || height <= 0) return
        if (mode == LyricMode.BILINGUAL) {
            buildBilingual(line)
        } else {
            if (mode == LyricMode.FLOAT) neighbour(activeIndex - 2)
            if (neighbours || mode == LyricMode.FLOAT) neighbour(activeIndex - 1)
            current = row(line.text, activeIndex, appearance.activeColor)
            if (neighbours || mode == LyricMode.DUAL || mode == LyricMode.FLOAT) neighbour(activeIndex + 1)
            if (mode == LyricMode.FLOAT) neighbour(activeIndex + 2)
        }
        fitRows()
        prepareTiming()
        if (advance && old != null) {
            transitionStartMs = updatedAtMs
            transitionMs = ((lineEndMs - line.timeMs) * .43f).coerceIn(80f, 320f)
            if (previous != null) {
                for (row in rows) row.prior = previous.firstOrNull { it.index == row.index }
            }
            if (mode == LyricMode.DUAL && incoming != null) {
                outgoing = old
                fromTop = incoming.drawnTop
                fromZoom = incoming.drawnZoom
            }
        }
    }

    private fun neighbour(index: Int) {
        val text = lyrics.lines.getOrNull(index)?.text ?: return
        val ratio = when (mode) {
            LyricMode.DUAL -> .65f
            LyricMode.FLOAT -> if (abs(index - activeIndex) == 1) .71f else .52f
            else -> .72f
        }
        row(text, index, appearance.mutedColor, ratio)
    }

    private fun buildBilingual(line: LyricLine) {
        val ratio = appearance.translationSizePercent.coerceIn(50, 110) / 100f
        val translation = line.translation
        val order = appearance.translationMode
        if (order == TranslationMode.TRANSLATION_FIRST && translation.isNotBlank()) {
            row(translation, activeIndex, appearance.mutedColor, ratio)
        }
        current = row(line.text, activeIndex, appearance.activeColor)
        if (order == TranslationMode.ROMANIZED && line.romanization.isNotBlank()) {
            row(line.romanization, activeIndex, appearance.accentColor, ratio)
        }
        if ((order == TranslationMode.ORIGINAL_FIRST || order == TranslationMode.ROMANIZED) &&
            translation.isNotBlank()) {
            row(translation, activeIndex, appearance.mutedColor, ratio)
        }
    }

    private fun row(raw: String, index: Int, color: Int, ratio: Float = 1f): Row {
        val text = raw.ifBlank { "♪" }
        val base = when (mode) {
            LyricMode.SINGLE -> 40f
            LyricMode.DUAL, LyricMode.WORD -> 35f
            LyricMode.CINEMA -> 27f
            LyricMode.FLOAT -> 29f
            else -> 31f
        }
        val margin = dp(18f)
        val lineWidth = max(1, (width - min(width * .14f, margin * 2f)).toInt())
        val animateScale = mode == LyricMode.DUAL || mode == LyricMode.FLOAT
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = appearance.face
            textSize = base * scale * resources.displayMetrics.scaledDensity * fontSizePercent / 100f
            if (!animateScale) textSize *= ratio
            setShadowLayer(dp(4f), 0f, dp(1f), 0xb3000000.toInt())
        }
        // The upcoming row must wrap at exactly the same positions as the lead when it rises.
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, lineWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setLineSpacing(dp(3f), 1f)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
        return Row(layout, index, color, if (animateScale) ratio else 1f).also { rows.add(it) }
    }

    private fun fitRows() {
        val gap = min(height * .048f, dp(if (mode == LyricMode.DUAL) 16f else 10f))
        val margin = min(height * .10f, dp(13f))
        val gaps = gap * (rows.size - 1)
        var natural = 0f
        for (row in rows) natural += row.layout.height * row.ratio
        val fit = min(1f, (height - 2f * margin - gaps) / max(1f, natural))
        val total = natural * fit + gaps
        var top = when {
            mode == LyricMode.CINEMA -> max(margin, height - max(margin, height * .105f) - total)
            neighbours || mode == LyricMode.FLOAT -> {
                var center = 0f
                for (row in rows) {
                    val h = row.layout.height * row.ratio * fit
                    if (row === current) {
                        center += h * .5f
                        break
                    }
                    center += h + gap
                }
                (height * .5f - center).coerceIn(margin, max(margin, height - margin - total))
            }
            else -> (height - total) * .5f
        }
        for (row in rows) {
            row.top = top
            row.zoom = row.ratio * fit
            row.drawnTop = row.top
            row.drawnZoom = row.zoom
            top += row.height + gap
        }
    }

    override fun onDraw(canvas: Canvas) {
        val lead = current ?: return
        val now = SystemClock.uptimeMillis()
        val effective = positionAt(now)
        val remaining = if (transitionStartMs == 0L) 0f else
            (1f - (now - transitionStartMs) / transitionMs).coerceIn(0f, 1f)
        val t = 1f - remaining * remaining * remaining
        val old = outgoing
        if (old != null && t < 1f) {
            old.drawnTop = old.top - (old.height + dp(8f)) * t
            drawRow(canvas, old, 1f - t, effective)
        }
        val floating = mode == LyricMode.FLOAT && !appearance.reducedMotion
        for (i in rows.indices) {
            val row = rows[i]
            var alpha = 1f
            row.drawnTop = row.top
            row.drawnZoom = row.zoom
            val prior = row.prior
            if (t < 1f && prior != null) {
                row.drawnTop = prior.drawnTop + (row.top - prior.drawnTop) * t
                row.drawnZoom = prior.drawnZoom + (row.zoom - prior.drawnZoom) * t
            } else if (t < 1f && old != null && row === lead) {
                row.drawnTop = fromTop + (row.top - fromTop) * t
                row.drawnZoom = fromZoom + (row.zoom - fromZoom) * t
                alpha = .65f + .35f * t
            } else if (t < 1f) {
                val fade = if (old == null) t else ((t - .55f) / .45f).coerceIn(0f, 1f)
                alpha = if (old == null) .36f + .64f * fade else fade
                row.drawnTop += dp(8f) * (1f - fade)
            }
            if (mode == LyricMode.FLOAT) {
                val depth = abs(row.index - activeIndex)
                alpha *= when (depth) {
                    0 -> 1f
                    1 -> .76f
                    else -> .40f
                }
                if (floating) {
                    val phase = (effective % 6000L) * .00104719755f + depth * .72f
                    row.drawnTop += sin(phase) * min(dp(4f), height * .021f) * t
                }
            }
            if (mode == LyricMode.CINEMA) drawPlate(canvas, row, alpha)
            drawRow(canvas, row, alpha, effective)
        }
        if (t >= 1f && transitionStartMs != 0L) finishTransition()
        if (playing && (t < 1f || floating || (timed && !appearance.reducedMotion && effective < lineEndMs))) {
            ticker.request()
        }
    }

    private fun drawPlate(canvas: Canvas, row: Row, alpha: Float) {
        val pad = min(width * .064f, dp(12f))
        val v = min(height * .056f, dp(5f))
        val x = (width - row.width * row.drawnZoom) * .5f - pad
        val y = row.drawnTop - v
        val bottom = row.drawnTop + row.drawnHeight + v
        val r = dp(4f)
        plate.color = 0xff050813.toInt()
        plate.alpha = (110 * alpha).toInt()
        canvas.drawRoundRect(x, y, width - x, bottom, r, r, plate)
    }

    private fun drawRow(canvas: Canvas, row: Row, alpha: Float, effective: Long) {
        if (alpha <= 0f) return
        val saved = canvas.save()
        canvas.translate((width - row.layout.width * row.drawnZoom) * .5f, row.drawnTop)
        canvas.scale(row.drawnZoom, row.drawnZoom)
        val painter = words
        if (row === current && painter != null) {
            painter.draw(canvas, effective)
        } else {
            row.layout.paint.color = row.color
            row.layout.paint.alpha = ((row.color ushr 24) * alpha).toInt().coerceIn(0, 255)
            row.layout.draw(canvas)
        }
        canvas.restoreToCount(saved)
    }

    private fun rowAt(y: Float): Int {
        val pad = min(dp(5f), height * .023f)
        for (i in rows.indices) {
            val row = rows[i]
            if (y >= row.drawnTop - pad && y <= row.drawnTop + row.drawnHeight + pad) return row.index
        }
        return -1
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchIndex = rowAt(event.y)
                touchX = event.x
                touchY = event.y
            }
            MotionEvent.ACTION_MOVE -> if (abs(event.x - touchX) > touchSlop || abs(event.y - touchY) > touchSlop) {
                touchIndex = -1
            }
            MotionEvent.ACTION_CANCEL -> touchIndex = -1
            MotionEvent.ACTION_UP -> {
                if (touchIndex >= 0 && rowAt(event.y) == touchIndex) performClick()
                touchIndex = -1
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        val target = if (touchIndex >= 0) touchIndex else activeIndex
        lyrics.lines.getOrNull(target)?.let { seekTo(it.timeMs) }
        return true
    }
}
