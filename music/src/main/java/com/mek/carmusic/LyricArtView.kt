package com.mek.carmusic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.icu.text.BreakIterator
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Timed lyric artwork. All typography, colors and animation live independently of the stage. */
internal class LyricArtView(
    context: Context,
    private val scale: Float,
    private val mode: LyricMode,
    private val seekTo: (Long) -> Unit,
) : View(context) {
    private var look = LyricAppearance()
    private var lyrics = Lyrics()
    private var index = -1
    private var playing = false
    private var position = 0L
    private var timestamp = 0L
    private var duration = 0L
    private var percent = 100
    private var energy = 0f
    private var attack = 0f
    private var text = ""
    private var current: StaticLayout? = null
    private var second: StaticLayout? = null
    private var before: StaticLayout? = null
    private var after: StaticLayout? = null
    private var previousGlyphs = CharArray(0)
    private var nextGlyphs = CharArray(0)
    private var page = emptyArray<StaticLayout>()
    private var previousPage = emptyArray<StaticLayout>()
    private var pageStart = -1
    private var lineTop = 0f
    private var lineBottom = 0f
    private val location = IntArray(2)
    private val ornament = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private val heavy by lazy { LyricFont.HEAVY.load(context) }
    private val serif by lazy { LyricFont.SERIF.load(context) }
    private val character = BreakIterator.getCharacterInstance(Locale.ROOT)
    private var stops = IntArray(0)
    private var glyphX = FloatArray(0)
    private var glyphY = FloatArray(0)
    private var columns = 1
    private var rows = 1
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var tapped = -1
    private val cx get() = width * .5f
    private val cy get() = height * .5f
    private val unit get() = min(width, height) * .003f
    private val active get() = look.activeColor
    private val accent get() = look.accentColor
    private val muted get() = look.mutedColor
    private val reduced get() = look.reducedMotion
    private val stars = if (mode == LyricMode.STARS) StrokeParticles() else null
    private val ticker = VisualTicker(this, VisualKind.LYRICS) { invalidate() }
    private val continuous = when (mode) {
        LyricMode.TYPEWRITER, LyricMode.VINYL, LyricMode.STARS, LyricMode.CONCERT, LyricMode.WAVE -> true
        else -> false
    }

    init {
        tag = "lyric_" + mode.name.lowercase(Locale.ROOT)
        isClickable = true
        isFocusable = true
    }

    fun setLyrics(value: Lyrics) {
        if (lyrics === value) return
        page = emptyArray()
        previousPage = emptyArray()
        lyrics = value
        index = -1
        tapped = -1
        contentDescription = null
        rebuild()
    }

    fun setPosition(positionMs: Long, durationMs: Long, playing: Boolean) {
        val stateChanged = playing != this.playing
        val moved = positionMs != position
        position = positionMs
        duration = durationMs
        timestamp = SystemClock.uptimeMillis()
        this.playing = playing
        if (stateChanged && !playing) ticker.stop()
        val next = lyrics.currentIndex(positionMs)
        if (index != next) {
            index = next
            contentDescription = activeLineText()?.let { "当前歌词：$it" }
            rebuild(reusePage = true)
        } else if (!reduced && index >= 0) {
            // After its entrance a poster, page, duet or vertical verse is static.
            val inIntro = positionMs - lyrics.lines[index].timeMs < 430L
            if (stateChanged || (moved && (continuous || (playing && inIntro)))) {
                if (playing) ticker.request() else invalidate()
            }
        }
    }

    fun setPlaying(value: Boolean) {
        if (playing == value) return
        val now = SystemClock.uptimeMillis()
        if (playing) position += now - timestamp
        timestamp = now
        playing = value
        if (playing) ticker.request() else {
            ticker.stop()
            invalidate()
        }
    }

    fun setTrackDuration(value: Long) {
        if (duration != value) {
            duration = value
            invalidate()
        }
    }

    fun setFontSizePercent(value: Int) {
        val size = value.coerceIn(70, 160)
        if (percent == size) return
        percent = size
        rebuild()
    }

    fun setAppearance(value: LyricAppearance) {
        if (look == value) return
        look = value
        rebuild()
    }

    fun setEnergy(level: Float, hit: Float) {
        if (!playing || reduced || (mode != LyricMode.CONCERT && mode != LyricMode.WAVE)) return
        energy = if (level.isFinite()) level.coerceIn(0f, 1f) else 0f
        attack = if (hit.isFinite()) hit.coerceIn(0f, 1f) else 0f
    }

    fun visibleLineTexts(): List<String> {
        val line = activeLineText() ?: return emptyList()
        if (mode == LyricMode.PAGE) {
            val first = index / 3 * 3
            return lyrics.lines.subList(first, min(lyrics.lines.size, first + 3)).map { it.text }
        }
        if (mode != LyricMode.DUET && mode != LyricMode.VINYL) return listOf(line)
        return lyrics.lines.subList(max(0, index - 1), min(lyrics.lines.size, index + 2))
            .map { it.text }.filter { it.isNotBlank() }
    }

    fun activeLineText(): String? = lyrics.lines.getOrNull(index)?.text

    fun readActiveLineAnchor(out: FloatArray): Boolean {
        if (current == null || out.size < 3) return false
        getLocationInWindow(location)
        out[0] = location[1] + (lineTop + lineBottom) * .5f
        out[1] = location[1] + lineTop
        out[2] = location[1] + lineBottom
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuild()
    }

    private fun font(px: Float, default: Typeface): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = if (look.font == LyricFont.AUTO) default else look.face
        textSize = px * scale * resources.displayMetrics.scaledDensity * percent / 100f
        setShadowLayer(max(1f, unit * 3f), 0f, unit, 0xC6000000.toInt())
    }

    /** Keep all lines, reducing size on measured overflow instead of truncating a wrapped verse. */
    private fun typeset(
        value: String,
        size: Float,
        default: Typeface = heavy,
        available: Float = .88f,
        limit: Float = .62f,
        alignment: Layout.Alignment = Layout.Alignment.ALIGN_CENTER,
    ): StaticLayout {
        val paint = font(size, default)
        val maxWidth = (width * available).toInt().coerceAtLeast(1)
        val maxHeight = height * limit
        paint.textSize = min(paint.textSize, maxHeight * .76f)
        fun measure() = StaticLayout.Builder.obtain(value, 0, value.length, paint, maxWidth)
            .setAlignment(alignment).setIncludePad(false)
            .setUseLineSpacingFromFallbacks(true)
            .setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED)
            .setLineSpacing(0f, 1.12f).build()
        var block = measure()
        repeat(8) {
            if (block.height <= maxHeight || paint.textSize <= 1f) return block
            paint.textSize = max(1f, paint.textSize * min(.91f, sqrt(maxHeight / block.height)))
            block = measure()
        }
        return block
    }

    private fun rebuild(reusePage: Boolean = false) {
        current = null
        second = null
        before = null
        after = null
        invalidate()
        if (!reusePage) pageStart = -1
        if (width <= 0 || height <= 0 || index !in lyrics.lines.indices) return
        text = lyrics.lines[index].text.ifBlank { "♪" }
        val layout = when (mode) {
            LyricMode.POSTER -> {
                val split = posterBreak(text)
                if (split <= 0) typeset(text, 59f) else {
                    second = typeset(text.substring(split).trim(), 34f, serif, .81f, .32f,
                        Layout.Alignment.ALIGN_OPPOSITE)
                    typeset(text.substring(0, split).trim(), 57f, heavy, .81f, .42f,
                        Layout.Alignment.ALIGN_NORMAL)
                }
            }
            LyricMode.CONCERT -> typeset(text, 55f, available = .90f, limit = .56f)
            LyricMode.VERTICAL -> typeset(text, 38f, serif)
            LyricMode.TYPEWRITER -> typeset(text, 33f, Typeface.MONOSPACE, .83f, .52f)
            LyricMode.STARS -> typeset(text, 42f)
            LyricMode.VINYL -> {
                before = vinylLayout(index - 1)
                after = vinylLayout(index + 1)
                previousGlyphs = before?.text?.toString().orEmpty().toCharArray()
                nextGlyphs = after?.text?.toString().orEmpty().toCharArray()
                typeset(text, 35f, serif, .84f, .30f)
            }
            LyricMode.DUET -> {
                before = duetLayout(index - 1)
                after = duetLayout(index + 1)
                checkNotNull(duetLayout(index))
            }
            LyricMode.PAGE -> {
                val start = index / 3 * 3
                if (pageStart != start) {
                    previousPage = if (pageStart >= 0 && start == pageStart + 3) page else emptyArray()
                    pageStart = start
                    page = Array(min(3, lyrics.lines.size - start)) { row ->
                        typeset(lyrics.lines[start + row].text.ifBlank { "♪" }, 30f, serif, .78f, .17f)
                    }
                }
                page[index - start]
            }
            else -> typeset(text, 40f, available = .83f, limit = .58f)
        }
        current = layout
        var extent = layout.height.toFloat() + (second?.let { it.height + height * .04f } ?: 0f)
        when (mode) {
            LyricMode.VERTICAL, LyricMode.WAVE, LyricMode.TYPEWRITER -> {
                stops = splitCharacters(text)
                if (mode == LyricMode.VERTICAL && stops.size <= 220) {
                    val count = stops.lastIndex
                    columns = ceil(sqrt(count * width / (height * 1.28f)) * .65f).toInt().coerceIn(1, count)
                    rows = (count + columns - 1) / columns
                    columns = (count + rows - 1) / rows
                    val size = min(width * .76f / (columns * 1.6f), height * .76f / (rows * 1.23f))
                    layout.paint.textSize = min(layout.paint.textSize, size)
                    extent = rows * layout.paint.textSize * 1.23f
                } else if (mode == LyricMode.WAVE) {
                    cachePositions(layout)
                }
            }
            LyricMode.STARS -> if (!reduced) stars?.sample(layout)
            else -> Unit
        }
        lineTop = (if (mode == LyricMode.PAGE) pageCenter(index - pageStart, page.size) else cy) - extent * .5f
        lineBottom = lineTop + extent
    }

    private fun splitCharacters(line: String): IntArray {
        character.setText(line)
        val offsets = IntArray(line.length + 1)
        var count = 0
        var offset = character.first()
        while (offset != BreakIterator.DONE) {
            offsets[count++] = offset
            offset = character.next()
        }
        return offsets.copyOf(count)
    }

    /** Prefer a clause ending, then whitespace, then dictionary boundaries close to the middle. */
    private fun posterBreak(line: String): Int {
        if (line.length < 5) return -1
        val words = BreakIterator.getWordInstance(Locale.CHINESE)
        words.setText(line)
        var best = -1
        var cost = Float.POSITIVE_INFINITY
        var i = words.first()
        while (i != BreakIterator.DONE) {
            if (i in 2..line.length - 2 && line[i] !in "，。！？；、,.!?…：") {
                val weight = when {
                    line[i - 1] in "，。！？；、,.!?…：\n" -> 0f
                    line[i - 1].isWhitespace() -> .11f
                    else -> .25f
                }
                val score = abs(i.toFloat() / line.length - .45f) + weight
                if (score < cost) {
                    best = i
                    cost = score
                }
            }
            i = words.next()
        }
        return best
    }

    private fun duetLayout(at: Int): StaticLayout? {
        val line = lyrics.lines.getOrNull(at) ?: return null
        val alignment = when (line.singer) {
            LyricSinger.A -> Layout.Alignment.ALIGN_NORMAL
            LyricSinger.B -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_CENTER
        }
        return typeset(line.text.ifBlank { "♪" }, if (at == index) 36f else 23f,
            if (at == index) heavy else Typeface.DEFAULT, .79f, if (at == index) .36f else .18f, alignment)
    }

    private fun cachePositions(layout: StaticLayout) {
        val count = stops.lastIndex
        // Complex scripts and very long lines retain the platform's shaping and bidi handling.
        if (count > 128 || text.any { it.code in 0x0590..0x109F }) {
            glyphX = FloatArray(0)
            return
        }
        glyphX = FloatArray(count)
        glyphY = FloatArray(count)
        for (i in 0 until count) {
            val line = layout.getLineForOffset(stops[i])
            glyphX[i] = layout.getPrimaryHorizontal(stops[i])
            glyphY[i] = layout.getLineBaseline(line).toFloat()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val block = current ?: return
        val line = lyrics.lines.getOrNull(index) ?: return
        val now = position + if (playing) SystemClock.uptimeMillis() - timestamp else 0L
        val end = LyricTiming.lineEndMs(lyrics.lines, index, duration)
        val progress = LyricTiming.fraction(now, line.timeMs, end)
        val elapsed = (now - line.timeMs).coerceAtLeast(0L)
        val phase = if (reduced) 0f else (now % 600_000L) * .001f
        val intro = if (reduced || !playing) 1f else min(1f, max(elapsed / 430f, progress * 4f))
        val enter = 1f - (1f - intro) * (1f - intro)
        when (mode) {
            LyricMode.POSTER -> drawPoster(canvas, block, enter)
            LyricMode.CONCERT -> drawConcert(canvas, block, enter, phase)
            LyricMode.VERTICAL -> drawVertical(canvas, block, enter)
            LyricMode.TYPEWRITER -> drawTypewriter(canvas, block, progress, phase)
            LyricMode.STARS -> {
                val exit = if (playing && !reduced) min(1f, max(progress - .86f, 0f) / .14f) else 0f
                val spread = max(1f - enter, exit * exit)
                drawBlock(canvas, block, lineTop, active, 1f - .51f * spread)
                if (!reduced) stars?.draw(canvas, block, cx, lineTop, accent, unit, spread, phase)
            }
            LyricMode.VINYL -> drawVinyl(canvas, block, phase)
            LyricMode.WAVE -> drawWave(canvas, block, phase)
            LyricMode.DUET -> {
                before?.let { drawSinger(canvas, it, index - 1, lineTop - height * .067f - it.height, 1f) }
                drawSinger(canvas, block, index, lineTop, enter)
                after?.let { drawSinger(canvas, it, index + 1, lineBottom + height * .067f, 1f) }
            }
            LyricMode.PAGE -> drawPage(canvas, enter)
            else -> drawBlock(canvas, block, lineTop, active)
        }
        if (playing && !reduced && (continuous || intro < 1f)) ticker.request()
    }

    private fun drawBlock(
        canvas: Canvas,
        layout: StaticLayout,
        y: Float,
        color: Int,
        opacity: Float = 1f,
        dx: Float = 0f,
    ) {
        val state = canvas.save()
        canvas.translate(cx - layout.width * .5f + dx, y)
        layout.paint.color = tint(color, opacity)
        layout.draw(canvas)
        canvas.restoreToCount(state)
    }

    private fun drawPoster(canvas: Canvas, block: StaticLayout, enter: Float) {
        val shift = width * .045f * (1f - enter)
        drawBlock(canvas, block, lineTop, active, .62f + .38f * enter, -shift)
        val subtitle = second
        if (subtitle != null) drawBlock(canvas, subtitle, lineBottom - subtitle.height, accent, .48f + .52f * enter, shift)
        ornament.color = accent
        val x = if (subtitle != null) width * .096f else cx - width * .075f * enter
        val y = if (subtitle != null) lineTop - height * .029f else lineBottom + height * .032f
        canvas.drawRoundRect(x, y, x + width * .15f * enter, y + unit * 2.2f, unit, unit, ornament)
    }

    private fun drawConcert(canvas: Canvas, block: StaticLayout, enter: Float, phase: Float) {
        val drive = if (reduced) 0f else min(1f, .86f * attack + .58f * energy)
        val zoom = 1f + drive * .047f - .09f * (1f - enter)
        val state = canvas.save()
        canvas.scale(zoom, zoom, cx, cy)
        val offset = unit * (2.3f + drive * 4f)
        drawBlock(canvas, block, lineTop + offset, accent, .47f, offset * .55f)
        drawBlock(canvas, block, lineTop, active)
        canvas.restoreToCount(state)
        for (i in 0..40) {
            val x = width * (.085f + .83f * i / 40f)
            val pulse = .5f + .5f * cos(i * .36f - phase * 4f)
            ornament.color = tint(accent, .19f + .56f * pulse + .25f * drive)
            val r = unit * (.66f + .59f * pulse + drive * .55f)
            canvas.drawCircle(x, lineTop - height * .056f, r, ornament)
            canvas.drawCircle(width - x, lineBottom + height * .056f, r, ornament)
        }
    }

    private fun drawVertical(canvas: Canvas, block: StaticLayout, enter: Float) {
        if (stops.size > 220) {
            drawBlock(canvas, block, lineTop, active)
            return
        }
        val paint = block.paint
        val size = paint.textSize
        paint.textAlign = Paint.Align.CENTER
        val base = lineTop + size * .615f - (paint.ascent() + paint.descent()) * .5f
        val pitch = size * 1.60f
        val right = cx + pitch * (columns - 1) * .5f
        for (i in 0 until stops.lastIndex) {
            val column = i / rows
            val fade = (enter * 1.36f - i.toFloat() / stops.lastIndex * .36f).coerceIn(0f, 1f)
            val y = base + i % rows * size * 1.23f - size * .26f * (1f - fade)
            paint.color = tint(active, .48f + .52f * fade)
            canvas.drawText(text, stops[i], stops[i + 1], right - column * pitch, y, paint)
        }
        paint.textAlign = Paint.Align.LEFT
        ornament.strokeWidth = max(1f, unit * .73f)
        ornament.color = tint(accent, .72f)
        val x = right + pitch * .58f
        canvas.drawLine(x, lineTop, x, lineTop + (lineBottom - lineTop) * enter, ornament)
        val seal = size * .19f
        val left = width - x
        canvas.drawRoundRect(left - seal, lineBottom - 2f * seal, left + seal, lineBottom, seal * .25f, seal * .25f, ornament)
    }

    private fun drawTypewriter(canvas: Canvas, block: StaticLayout, progress: Float, phase: Float) {
        val offset = stops[(1 + (progress * stops.lastIndex / .8f).toInt()).coerceAtMost(stops.lastIndex)]
        if (reduced || offset == text.length) drawBlock(canvas, block, lineTop, active) else {
            drawBlock(canvas, block, lineTop, muted, .4f)
            val state = canvas.save()
            canvas.translate(cx - block.width * .5f, lineTop)
            path.rewind()
            block.getSelectionPath(0, offset, path)
            canvas.clipPath(path)
            block.paint.color = active
            block.draw(canvas)
            canvas.restoreToCount(state)
        }
        if (!reduced) {
            val row = block.getLineForOffset(offset)
            val caret = cx - block.width * .5f + block.getPrimaryHorizontal(offset)
            ornament.color = tint(accent, .67f + .33f * cos(phase * 8f))
            canvas.drawRect(caret, lineTop + block.getLineTop(row), caret + unit * 1.57f,
                lineTop + block.getLineBottom(row), ornament)
        }
        val y = lineBottom + height * .093f
        val radius = min(height * .03f, width * .038f)
        ornament.style = Paint.Style.STROKE
        ornament.strokeWidth = unit
        ornament.color = tint(accent, .74f)
        canvas.drawLine(cx - width * .071f, y + radius, cx + width * .071f, y + radius, ornament)
        for (side in -1..1 step 2) {
            val x = cx + side * width * .071f
            canvas.drawCircle(x, y, radius, ornament)
            for (i in 0..2) {
                val a = i * 2.0944f + phase * 2f
                canvas.drawLine(x, y, x + radius * .58f * cos(a), y + radius * .58f * sin(a), ornament)
            }
        }
        ornament.style = Paint.Style.FILL
    }

    private fun vinylLayout(at: Int): StaticLayout? {
        val line = lyrics.lines.getOrNull(at) ?: return null
        return typeset(line.text.ifBlank { "♪" }, 22f, serif, .77f, .14f)
    }

    private fun drawVinyl(canvas: Canvas, block: StaticLayout, phase: Float) {
        drawBlock(canvas, block, lineTop, active)
        ornament.style = Paint.Style.STROKE
        for (side in -1..1 step 2) {
            val neighbor = if (side < 0) before else after
            val center = cy + height * .276f * side
            val bend = side * min(height * .056f, width * .09f)
            for (i in 0..3) {
                val y = center + height * (.114f + i * .012f) * side
                path.rewind()
                path.moveTo(width * .044f, y - bend)
                path.quadTo(cx, y + bend, width * .956f, y - bend)
                ornament.color = tint(if (i == 0) accent else muted, .52f - i * .12f)
                ornament.strokeWidth = unit * (if (i == 0) 1f else .57f)
                canvas.drawPath(path, ornament)
            }
            val u = sin(phase * 1.05f) * .88f * side
            ornament.style = Paint.Style.FILL
            ornament.color = accent
            canvas.drawCircle(cx + u * width * .456f, center + height * .114f * side - bend * u * u, unit * 2.35f, ornament)
            ornament.style = Paint.Style.STROKE
            if (neighbor == null) continue
            val paint = neighbor.paint
            paint.color = tint(muted, .81f)
            paint.textAlign = Paint.Align.CENTER
            for (row in 0 until neighbor.lineCount) {
                val y = center - neighbor.height * .5f + neighbor.getLineBaseline(row)
                path.rewind()
                path.moveTo(width * .065f, y - bend)
                path.quadTo(cx, y + bend, width * .935f, y - bend)
                val from = neighbor.getLineStart(row)
                val to = neighbor.getLineEnd(row)
                val chars = if (side < 0) previousGlyphs else nextGlyphs
                canvas.drawTextOnPath(chars, from, to - from, path, 0f, 0f, paint)
            }
            paint.textAlign = Paint.Align.LEFT
        }
        ornament.style = Paint.Style.FILL
    }

    private fun drawWave(canvas: Canvas, block: StaticLayout, phase: Float) {
        val h = block.paint.textSize * (if (reduced) 0f else .075f + energy * .14f + attack * .11f)
        val left = cx - block.width * .5f
        val y = cy - block.height * .5f
        if (glyphX.isEmpty()) {
            drawBlock(canvas, block, y, active)
            return
        }
        val paint = block.paint
        paint.color = active
        for (i in glyphX.indices) {
            val x = left + glyphX[i]
            val f = ((x + paint.textSize * .46f - cx) * 2f / block.width).coerceIn(-1f, 1f)
            val dy = h * sin(phase * 3.9f - f * 5.2f)
            val state = canvas.save()
            canvas.translate(x, y + glyphY[i] + dy)
            canvas.drawText(text, stops[i], stops[i + 1], 0f, 0f, paint)
            canvas.restoreToCount(state)
        }
    }

    private fun drawSinger(canvas: Canvas, block: StaticLayout, at: Int, y: Float, enter: Float) {
        val singer = lyrics.lines[at].singer
        val direction = when (singer) { LyricSinger.A -> -1f; LyricSinger.B -> 1f; else -> 0f }
        val shift = direction * (1f - enter) * width * .048f
        val color = when {
            singer == LyricSinger.B -> accent
            at == index -> active
            else -> muted
        }
        val alpha = if (at == index) .65f + .35f * enter else .63f
        drawBlock(canvas, block, y, color, alpha, shift)
        if (singer == null) return
        ornament.strokeWidth = unit * 2.1f
        for (side in -1..1 step 2) {
            if (direction != 0f && side.toFloat() != direction) continue
            val x = cx + side * width * .427f + shift
            ornament.color = tint(if (side < 0) active else accent, alpha)
            canvas.drawLine(x, y + block.height * .18f, x, y + block.height * .82f, ornament)
        }
    }

    private fun pageCenter(row: Int, count: Int) = cy + (row - (count - 1) * .5f) * height * .211f

    private fun drawRows(canvas: Canvas, rows: Array<StaticLayout>, selected: Int, opacity: Float = 1f) {
        for (i in rows.indices) {
            val layout = rows[i]
            val y = pageCenter(i, rows.size)
            val isCurrent = i == selected
            drawBlock(canvas, layout, y - layout.height * .5f, if (isCurrent) active else muted,
                opacity * if (isCurrent) 1f else .64f)
            if (isCurrent) {
                ornament.color = tint(accent, opacity)
                canvas.drawCircle(width * .068f, y, unit * 2.3f, ornament)
            }
        }
    }

    private fun drawPage(canvas: Canvas, enter: Float) {
        val turn = if (previousPage.isNotEmpty() && index == pageStart) enter else 1f
        val end = width * (1f - turn)
        val fold = width * .095f * sin(turn * 3.14159f)
        val upper = height * .143f
        val lower = height - upper
        ornament.strokeWidth = max(1f, unit * .78f)
        ornament.color = tint(accent, .48f)
        canvas.drawLine(width * .092f, upper, width * .908f, upper, ornament)
        canvas.drawLine(width * .092f, lower, width * .908f, lower, ornament)
        if (turn < 1f) {
            var state = canvas.save()
            canvas.clipRect(0f, 0f, end, height.toFloat())
            canvas.scale(1f - .34f * turn, 1f, 0f, cy)
            drawRows(canvas, previousPage, -1, 1f - turn)
            canvas.restoreToCount(state)
            state = canvas.save()
            canvas.clipRect(end, 0f, width.toFloat(), height.toFloat())
            drawRows(canvas, page, index - pageStart)
            canvas.restoreToCount(state)
            path.rewind()
            path.moveTo(end, upper)
            path.lineTo(end - fold, upper - fold * .4f)
            path.lineTo(end - fold * .52f, lower - fold * .48f)
            path.lineTo(end, lower)
            path.close()
            ornament.color = tint(accent, .57f)
            canvas.drawPath(path, ornament)
        } else {
            drawRows(canvas, page, index - pageStart)
        }
        val corner = min(width, height) * .035f
        val right = width * .908f
        path.rewind()
        path.moveTo(right, lower - corner)
        path.lineTo(right - corner, lower - corner)
        path.lineTo(right - corner, lower)
        path.close()
        ornament.color = tint(accent, .74f)
        canvas.drawPath(path, ornament)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                tapped = when {
                    current == null -> -1
                    mode == LyricMode.PAGE && page.isNotEmpty() -> {
                        val pos = ((downY - pageCenter(0, page.size)) / (height * .211f) + .5f).toInt()
                        pageStart + pos.coerceIn(0, page.lastIndex)
                    }
                    mode != LyricMode.DUET && mode != LyricMode.VINYL -> index
                    before != null && downY < lineTop - height * .033f -> index - 1
                    after != null && downY > lineBottom + height * .033f -> index + 1
                    else -> index
                }
            }
            MotionEvent.ACTION_MOVE -> if (abs(event.x - downX) > slop || abs(event.y - downY) > slop) tapped = -1
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> tapped = -1
            MotionEvent.ACTION_UP -> if (tapped >= 0) performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        val target = if (tapped >= 0) tapped else index
        tapped = -1
        lyrics.lines.getOrNull(target)?.let { seekTo(it.timeMs) }
        return true
    }
}

private fun tint(color: Int, opacity: Float): Int =
    (color and 0x00FFFFFF) or ((Color.alpha(color) * opacity.coerceIn(0f, 1f)).toInt() shl 24)

/** Sample the actual typeset strokes once per line, including fallback fonts and emoji. */
private class StrokeParticles {
    private val mask = Bitmap.createBitmap(192, 84, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(mask)
    private val pixels = IntArray(mask.width * mask.height)
    private val x = FloatArray(240)
    private val y = FloatArray(x.size)
    private var count = 0
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)

    fun sample(layout: StaticLayout) {
        mask.eraseColor(Color.TRANSPARENT)
        val factor = min(mask.width.toFloat() / layout.width, mask.height.toFloat() / max(1, layout.height))
        val state = canvas.save()
        canvas.scale(factor, factor)
        layout.paint.color = Color.WHITE
        layout.draw(canvas)
        canvas.restoreToCount(state)
        mask.getPixels(pixels, 0, mask.width, 0, 0, mask.width, mask.height)
        count = 0
        // Coprime stride walks every pixel without collecting only the upper rows.
        for (i in pixels.indices) {
            val p = i * 6121 % pixels.size
            if (Color.alpha(pixels[p]) < 138) continue
            x[count] = (p % mask.width + .5f) / factor
            y[count] = (p / mask.width + .5f) / factor
            count++
            if (count == x.size) break
        }
    }

    fun draw(canvas: Canvas, layout: StaticLayout, center: Float, lineTop: Float, color: Int, unit: Float, spread: Float, time: Float) {
        val left = center - layout.width * .5f
        val radius = layout.width * (.017f + spread * .38f)
        for (i in 0 until count) {
            val a = i * 2.39996f + time * .51f
            val distance = radius * (.15f + .85f * (i % 31) / 30f)
            val blink = .5f + .5f * sin(time * 3.2f + i * 5.8f)
            dot.color = tint(color, .17f + .46f * blink + .36f * spread)
            val px = left + x[i] + cos(a) * distance
            val py = lineTop + y[i] + sin(a) * distance
            canvas.drawCircle(px, py, unit * (.37f + .58f * blink + .36f * spread), dot)
        }
    }
}
