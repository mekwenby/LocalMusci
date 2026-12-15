package com.mek.carmusic

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.text.StaticLayout
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Distances are measured along the laid-out text, excluding the margins on either side
 * of each centered row. Reuse the complete shaped layout so ligatures, combining marks
 * and the line breaks stay in exactly the same place when the foreground changes.
 */
internal class LyricWordPainter(
    private val layout: StaticLayout,
    private val appearance: LyricAppearance,
    private val line: LyricLine,
    private val endMs: Long,
    wordMode: Boolean,
) {
    private val offsets = FloatArray(layout.lineCount + 1)
    private val lefts = FloatArray(layout.lineCount) { layout.getLineLeft(it) }
    private val rights = FloatArray(layout.lineCount) { layout.getLineRight(it) }
    private val rtl = BooleanArray(layout.lineCount) { layout.getParagraphDirection(it) < 0 }
    private val muted = withAlpha(appearance.mutedColor, 153)
    private val clips = Path()
    private val words = if (wordMode) line.estimatedWordTimings(endMs) else emptyList()
    private val starts = FloatArray(words.size)
    private val ends = FloatArray(words.size)
    private val total: Float
    private val glow = if (wordMode && appearance.wordEffect == WordEffect.GLOW) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            val accent = appearance.accentColor
            shader = RadialGradient(
                0f, 0f, 1f, accent, accent and 0x00ffffff, Shader.TileMode.CLAMP,
            )
        }
    } else null

    init {
        for (row in 0 until layout.lineCount) {
            val width = rights[row] - lefts[row]
            offsets[row + 1] = offsets[row] + max(0f, width)
        }
        total = offsets.last()
        for (i in words.indices) {
            starts[i] = distance(words[i].start)
            ends[i] = max(starts[i], distance(words[i].end))
        }
    }

    private fun distance(offset: Int): Float {
        if (offset <= 0) return 0f
        if (offset >= layout.text.length) return total
        val row = layout.getLineForOffset(offset)
        val x = layout.getPrimaryHorizontal(offset)
        val within = if (rtl[row]) rights[row] - x else x - lefts[row]
        return (offsets[row] + within).coerceIn(offsets[row], offsets[row + 1])
    }

    fun draw(canvas: Canvas, nowMs: Long) {
        val active = appearance.activeColor
        if (words.isEmpty() || nowMs >= endMs) {
            val fraction = LyricTiming.fraction(nowMs, line.timeMs, endMs)
            fill(canvas, fraction * total)
            return
        }
        // Binary search also handles a seek back into an earlier word.
        var low = 0
        var high = words.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (words[mid].timeMs <= nowMs) low = mid + 1 else high = mid - 1
        }
        if (high < 0) {
            drawRange(canvas, 0f, total, muted)
            return
        }
        val word = words[high]
        val next = words.getOrNull(high + 1)?.timeMs ?: endMs
        val stop = word.endMs?.takeIf { it > word.timeMs }?.coerceAtMost(next) ?: next
        val progress = LyricTiming.fraction(nowMs, word.timeMs, stop)
        val start = starts[high]
        val end = ends[high]
        if (appearance.reducedMotion || progress >= 1f || end <= start) {
            fill(canvas, end)
            return
        }
        if (appearance.wordEffect == WordEffect.FLOW) {
            val front = start + (end - start) * progress
            val tail = max(0f, front - layout.paint.textSize * .46f)
            drawRange(canvas, 0f, tail, active)
            drawRange(canvas, tail, front, appearance.accentColor)
            drawRange(canvas, front, total, muted)
            return
        }
        drawRange(canvas, 0f, start, active)
        drawRange(canvas, end, total, muted)
        val strength = sin(PI.toFloat() * progress)
        val saved = canvas.save()
        if (appearance.wordEffect == WordEffect.BOUNCE) {
            canvas.translate(0f, -layout.paint.textSize * .17f * strength)
        } else {
            drawGlow(canvas, start, end, strength)
        }
        drawRange(canvas, start, end, appearance.accentColor)
        canvas.restoreToCount(saved)
    }

    private fun fill(canvas: Canvas, progress: Float) {
        drawRange(canvas, 0f, progress, appearance.activeColor)
        drawRange(canvas, progress, total, muted)
    }

    private fun drawRange(canvas: Canvas, start: Float, end: Float, color: Int) {
        if (start >= end) return
        layout.paint.color = color
        if (start <= 0f && end >= total) {
            layout.draw(canvas)
            return
        }
        clips.rewind()
        for (row in 0 until layout.lineCount) {
            val a = max(start, offsets[row])
            val b = min(end, offsets[row + 1])
            if (a >= b) continue
            val left = if (rtl[row]) rights[row] - (b - offsets[row]) else lefts[row] + a - offsets[row]
            // Extend the outer edges to retain overhanging glyphs and their shadows.
            val reachesStart = a == offsets[row]
            val reachesEnd = b == offsets[row + 1]
            val touchesLeft = if (rtl[row]) reachesEnd else reachesStart
            val touchesRight = if (rtl[row]) reachesStart else reachesEnd
            val x1 = if (touchesLeft) 0f else left
            val x2 = if (touchesRight) layout.width.toFloat() else left + (b - a)
            clips.addRect(
                x1, layout.getLineTop(row).toFloat(), x2, layout.getLineBottom(row).toFloat(),
                Path.Direction.CW,
            )
        }
        val saved = canvas.save()
        canvas.clipPath(clips)
        layout.draw(canvas)
        canvas.restoreToCount(saved)
    }

    private fun drawGlow(canvas: Canvas, start: Float, end: Float, strength: Float) {
        val light = glow ?: return
        light.alpha = (76 + strength * 114).toInt()
        for (row in 0 until layout.lineCount) {
            val a = max(start, offsets[row])
            val b = min(end, offsets[row + 1])
            if (a >= b) continue
            val mid = (a + b) * .5f - offsets[row]
            val x = if (rtl[row]) rights[row] - mid else lefts[row] + mid
            val y = (layout.getLineTop(row) + layout.getLineBottom(row)) * .5f
            val saved = canvas.save()
            canvas.translate(x, y)
            canvas.scale((b - a) * .66f + layout.paint.textSize * .51f, layout.paint.textSize * .93f)
            canvas.drawCircle(0f, 0f, 1f, light)
            canvas.restoreToCount(saved)
        }
    }
}
