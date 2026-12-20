package com.mek.carmusic

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** A live lyric viewport. The player owns time; this view only follows or browses it. */
class FullscreenLyricsView @JvmOverloads constructor(
    context: Context,
    private val theme: MusicTheme = MusicTheme.MINIMAL,
    private val scale: Float = 1f,
    lyricMode: LyricMode = LyricMode.SCROLL,
    private val seekTo: (Long) -> Unit = {},
) : LinearLayout(context) {
    private var lyrics = Lyrics()
    private var loading = false
    private var initialized = false
    private var builtMode: LyricMode? = null
    private var presentationMode: LyricMode = lyricMode
    private var selectedLine = -1
    private var followAfter = 0L
    private var pendingCenter = true
    private var viewport: ListView? = null
    private var adapter: BaseAdapter? = null
    private var staticLyrics: TextView? = null
    private var focusView: LyricFocusView? = null
    private var fontSizePercent = 100
    private var originalLyrics = lyrics
    private var appearance = LyricAppearance()
    private var artView: LyricArtView? = null
    private var inGap = false
    private var gapLabel: TextView? = null
    var onGapChanged: ((Boolean) -> Unit)? = null
    private var lastPosition = 0L
    private var hasPosition = false
    private var trackDurationMs = 0L
    private var playing = false
    private var touching = false
    private var lastActiveRowHeight = 0f
    private val anchorLocation = IntArray(2)

    /** Called with the new lyric index whenever playback moves to another line. */
    var onActiveLineChanged: ((Int) -> Unit)? = null

    /** Shown as an explicit action in the empty/static lyric state when set. */
    var onSearchLyrics: (() -> Unit)? = null

    private val resumeFollowing = Runnable {
        if (!touching && isAttachedToWindow) {
            followAfter = 0; pendingCenter = true; centerCurrent(true)
        }
    }
    private fun dp(value: Int) = (value * scale * resources.displayMetrics.density).toInt()
    private fun label(value: String, size: Float, color: Int = appearance.activeColor) = TextView(context).apply {
        text = value; textSize = size * scale; setTextColor(color); includeFontPadding = false
        gravity = Gravity.CENTER
        typeface = appearance.face
        setLineSpacing(dp(7).toFloat(), 1f)
        setShadowLayer(dp(5).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
    }

    private fun searchLyricsButton() = TextView(context).apply {
        text = "搜索歌词"
        textSize = 16f * scale
        setTextColor(theme.accent)
        includeFontPadding = false
        gravity = Gravity.CENTER
        minimumHeight = dp(46)
        setPadding(dp(22), dp(10), dp(22), dp(10))
        background = theme.control(dp(14).toFloat())
        isClickable = true
        isFocusable = true
        tag = "search_lyrics"
        contentDescription = "搜索歌词"
        setOnClickListener { onSearchLyrics?.invoke() }
    }

    fun setAppearance(value: LyricAppearance) {
        val next = value.resolved(context, presentationMode)
        if (appearance == next) return
        appearance = next
        focusView?.setAppearance(next)
        artView?.setAppearance(next)
        staticLyrics?.apply {
            typeface = next.face
            setTextColor(next.activeColor)
        }
        adapter?.notifyDataSetChanged()
        pendingCenter = true
    }

    fun setEnergy(level: Float, hit: Float) {
        artView?.setEnergy(level, hit)
    }

    init { orientation = VERTICAL; tag = "fullscreen_lyrics" }

    private fun lyricTextSize(baseSize: Float) = baseSize * fontSizePercent / 100f

    fun setFontSizePercent(value: Int) {
        val percent = value.coerceIn(70, 160)
        if (fontSizePercent == percent) return
        fontSizePercent = percent
        staticLyrics?.textSize = lyricTextSize(25f) * scale
        adapter?.notifyDataSetChanged()
        focusView?.setFontSizePercent(percent)
        artView?.setFontSizePercent(percent)
        val list = viewport ?: return
        pendingCenter = true
        list.requestLayout()
        list.post {
            if (isAttachedToWindow && viewport === list && !touching && followAfter <= SystemClock.uptimeMillis()) {
                centerCurrent(false)
            }
        }
    }

    fun setLyrics(value: Lyrics, isLoading: Boolean) {
        if (initialized && originalLyrics === value && loading == isLoading && builtMode == presentationMode) return
        initialized = true
        originalLyrics = value
        lyrics = if (presentationMode == LyricMode.BILINGUAL) value.paired() else value
        loading = isLoading
        builtMode = presentationMode
        if (inGap) onGapChanged?.invoke(false)
        inGap = false
        gapLabel?.let { overlay.remove(it) }
        gapLabel = null
        artView = null
        removeCallbacks(resumeFollowing)
        selectedLine = -1; followAfter = 0; pendingCenter = true; hasPosition = false; touching = false
        viewport = null; adapter = null; staticLyrics = null; focusView = null; removeAllViews()
        if (presentationMode == LyricMode.SPECTRUM_ONLY) {
            addView(View(context).apply { tag = "lyrics_hidden" }, LayoutParams(-1, 0, 1f))
            return
        }
        if (value.synced) {
            when (presentationMode) {
                LyricMode.SCROLL, LyricMode.LEFT -> buildSynced()
                LyricMode.FOCUS, LyricMode.SINGLE, LyricMode.KARAOKE, LyricMode.WORD,
                LyricMode.DUAL, LyricMode.FLOAT, LyricMode.BILINGUAL, LyricMode.CINEMA -> buildFocus()
                else -> buildArt()
            }
        } else {
            val scroll = ScrollView(context).apply {
                isFillViewport = true; isVerticalScrollBarEnabled = false
                setBackgroundColor(Color.TRANSPARENT)
            }
            val available = value.plainText.isNotBlank()
            val message = label(if (available) value.plainText else if (isLoading) "正在读取歌词…" else "暂无歌词\n\n可使用 MP3 内嵌歌词、同目录同名 .lrc 文件\n或联网搜索匹配歌词", if (available) lyricTextSize(25f) else 21f,
                if (available) appearance.activeColor else appearance.mutedColor).apply {
                tag = if (available) "static_lyrics" else "empty_lyrics"
                if (available) staticLyrics = this
                setPadding(dp(20), dp(32), dp(20), if (available || isLoading || onSearchLyrics == null) dp(32) else dp(14))
                gravity = if (!available) Gravity.CENTER else Gravity.TOP or Gravity.CENTER_HORIZONTAL
            }
            if (!available && !isLoading && onSearchLyrics != null) {
                val column = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    addView(message, LayoutParams(-1, -2))
                    addView(searchLyricsButton(), LayoutParams(-2, -2))
                }
                scroll.addView(column, FrameLayout.LayoutParams(-1, -2))
            } else {
                scroll.addView(message, FrameLayout.LayoutParams(-1, -2))
            }
            addView(scroll, LayoutParams(-1, 0, 1f))
        }
    }

    private fun buildSynced() {
        val leftAligned = presentationMode == LyricMode.LEFT
        val list = object : ListView(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked <= MotionEvent.ACTION_CANCEL) {
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        for (i in 0 until childCount) getChildAt(i).animate().cancel()
                    }
                    touching = event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE
                    this@FullscreenLyricsView.removeCallbacks(resumeFollowing)
                    followAfter = SystemClock.uptimeMillis() + 4_000; pendingCenter = true
                    if (!touching) this@FullscreenLyricsView.postDelayed(resumeFollowing, 4_000)
                }
                // AbsListView retains its native touch, click and accessibility behavior.
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            tag = "fullscreen_lyrics_list"; divider = null; dividerHeight = 0
            isVerticalScrollBarEnabled = false; cacheColorHint = android.graphics.Color.TRANSPARENT
            setBackgroundColor(Color.TRANSPARENT)
            clipToPadding = false; overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(59))
            setSelector(android.R.color.transparent)
        }
        viewport = list
        // Real spacer rows keep the scroll viewport at full height. Large list padding
        // would shrink AbsListView's effective viewport to a single lyric row.
        val topSpace = View(context).apply { layoutParams = AbsListView.LayoutParams(-1, 0) }
        val bottomSpace = View(context).apply { layoutParams = AbsListView.LayoutParams(-1, 0) }
        list.addHeaderView(topSpace, null, false)
        list.addFooterView(bottomSpace, null, false)
        adapter = object : BaseAdapter() {
            override fun getCount() = lyrics.lines.size
            override fun getItem(position: Int) = lyrics.lines[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View =
                ((convertView as? TextView) ?: label("", 26f).apply {
                    minimumHeight = dp(76)
                    // Leave the glowing edges to the spectrum and balance long verses across lines.
                    val inset = dp(if (leftAligned) 15 else 39)
                    setPadding(if (leftAligned) dp(6) else inset, dp(17), inset, dp(17))
                    breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
                    hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
                    compoundDrawablePadding = dp(15)
                }).apply {
                    animate().cancel()
                    translationY = 0f
                    text = lyrics.lines[position].text.ifBlank { "♪" }
                    tag = "lyric_line_$position"
                    textSize = lyricTextSize(if (leftAligned) 29f else 26f) * scale
                    typeface = appearance.face
                    gravity = if (leftAligned) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER
                    isActivated = position == selectedLine
                    contentDescription = if (isActivated) "当前歌词：$text" else text
                    setTextColor(if (isActivated) appearance.activeColor else appearance.mutedColor)
                    val distance = kotlin.math.abs(position - selectedLine)
                    alpha = when {
                        isActivated -> 1f
                        distance <= 1 || touching -> .79f
                        else -> .58f
                    }
                    pivotX = if (leftAligned) paddingLeft.toFloat() else list.width * .5f
                    val zoom = if (isActivated || appearance.reducedMotion) 1f else if (leftAligned) .85f else .92f
                    scaleX = zoom
                    scaleY = zoom
                    setShadowLayer(dp(if (isActivated) 9 else 5).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
                    if (leftAligned) {
                        val marker = GradientDrawable().apply {
                            setColor(if (isActivated) appearance.accentColor else Color.TRANSPARENT)
                            cornerRadius = dp(2).toFloat()
                            setBounds(0, 0, dp(4), dp(29))
                        }
                        setCompoundDrawables(marker, null, null, null)
                    }
                }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            removeCallbacks(resumeFollowing)
            followAfter = 0; pendingCenter = true
            lyrics.lines.getOrNull(position - list.headerViewsCount)?.let { seekTo(it.timeMs) }
        }
        list.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) {
                val spacerHeight = ((bottom - top) / 2).coerceAtLeast(0)
                topSpace.layoutParams = AbsListView.LayoutParams(-1, spacerHeight)
                bottomSpace.layoutParams = AbsListView.LayoutParams(-1, spacerHeight)
                pendingCenter = true
                list.post { if (isAttachedToWindow) centerCurrent(false) }
            }
        }
        addView(list, LayoutParams(-1, 0, 1f))
    }

    private fun buildFocus() {
        val view = LyricFocusView(context, theme, scale, presentationMode, seekTo)
        view.setAppearance(appearance)
        view.setFontSizePercent(fontSizePercent)
        view.setTrackDuration(trackDurationMs)
        view.setPlaying(playing)
        view.setLyrics(lyrics)
        focusView = view
        addView(view, LayoutParams(-1, 0, 1f))
    }

    private fun buildArt() {
        val view = LyricArtView(context, scale, presentationMode, seekTo)
        view.setAppearance(appearance)
        view.setFontSizePercent(fontSizePercent)
        view.setTrackDuration(trackDurationMs)
        view.setPlaying(playing)
        view.setLyrics(lyrics)
        artView = view
        addView(view, LayoutParams(-1, 0, 1f))
    }

    fun setPresentationMode(value: LyricMode) {
        if (presentationMode == value) return
        presentationMode = value
        val position = lastPosition
        setAppearance(appearance)
        val current = originalLyrics
        val isLoading = loading
        initialized = false
        setLyrics(current, isLoading)
        if (current.synced) updatePosition(position)
    }

    fun setPlaying(value: Boolean) {
        if (playing == value) return
        playing = value
        focusView?.setPlaying(value)
        artView?.setPlaying(value)
    }

    fun setTrackDuration(value: Long) {
        trackDurationMs = value
        focusView?.setTrackDuration(value)
        artView?.setTrackDuration(value)
    }

    internal val visibleLyricLines: List<String> get() = focusView?.visibleLineTexts() ?: artView?.visibleLineTexts().orEmpty()
    internal val activeLineTextValue: String? get() = focusView?.activeLineText() ?: artView?.activeLineText()
    internal val karaokeProgress: Float get() = focusView?.karaokeFraction() ?: 0f
    internal val presentation: LyricMode get() = presentationMode

    fun updatePosition(positionMs: Long) {
        if (!lyrics.synced) return
        if (presentationMode == LyricMode.SPECTRUM_ONLY) return
        updateGap(positionMs)
        if (!presentationMode.scrolling) {
            lastPosition = positionMs
            hasPosition = true
            val index = lyrics.currentIndex(positionMs)
            val changed = index != selectedLine
            if (changed) {
                selectedLine = index
                if (index >= 0) onActiveLineChanged?.invoke(index)
            }
            focusView?.setPosition(positionMs, trackDurationMs, playing)
            artView?.setPosition(positionMs, trackDurationMs, playing)
            return
        }
        val jumped = hasPosition && (positionMs < lastPosition - 100 || positionMs > lastPosition + 1_800)
        hasPosition = true; lastPosition = positionMs
        if (jumped) { followAfter = 0; pendingCenter = true }
        val index = lyrics.currentIndex(positionMs)
        val changed = index != selectedLine
        if (changed) {
            selectedLine = index
            if (index >= 0) onActiveLineChanged?.invoke(index)
            adapter?.notifyDataSetChanged(); pendingCenter = true
        }
        // Paused seeks and offset edits can reverse before the previous smooth scroll finishes.
        if (!touching && followAfter <= SystemClock.uptimeMillis() && pendingCenter) centerCurrent(playing && !jumped)
    }

    /**
     * Writes the active row's center, top and bottom (window coordinates) into [out] and returns
     * true when the row is visible. While auto-follow is centering, the list center is used as a
     * fallback; manual browsing hides the anchor so the stage does not spotlight the wrong line.
     */
    fun readActiveLineAnchor(out: FloatArray): Boolean {
        if (presentationMode == LyricMode.SPECTRUM_ONLY || inGap) return false
        artView?.let { return it.readActiveLineAnchor(out) }
        focusView?.let { return it.readActiveLineAnchor(out) }
        val list = viewport ?: return false
        if (!isAttachedToWindow || list.height == 0 || list.width == 0 || selectedLine < 0) return false
        val adapterPosition = selectedLine + list.headerViewsCount
        val first = list.firstVisiblePosition
        for (i in 0 until list.childCount) {
            if (first + i != adapterPosition) continue
            val child = list.getChildAt(i) ?: continue
            if (child.bottom <= 0 || child.top >= list.height) return false
            list.getLocationInWindow(anchorLocation)
            val listTop = anchorLocation[1].toFloat()
            lastActiveRowHeight = child.height.toFloat()
            out[0] = listTop + (child.top + child.bottom) * .5f
            out[1] = listTop + child.top
            out[2] = listTop + child.bottom
            return true
        }
        val now = SystemClock.uptimeMillis()
        if (!touching && followAfter <= now) {
            list.getLocationInWindow(anchorLocation)
            val listTop = anchorLocation[1].toFloat()
            val center = listTop + list.height * .5f
            val half = (lastActiveRowHeight * .5f).coerceAtLeast(list.height * .04f)
            out[0] = center
            out[1] = (center - half).coerceIn(listTop, listTop + list.height)
            out[2] = (center + half).coerceIn(listTop, listTop + list.height)
            return true
        }
        return false
    }

    private fun centerCurrent(animate: Boolean) {
        val list = viewport ?: return
        if (list.height == 0 || list.width == 0 || lyrics.lines.isEmpty()) return
        val at = selectedLine.coerceAtLeast(0)
        val row = adapter!!.getView(at, null, list)
        row.measure(MeasureSpec.makeMeasureSpec(list.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val offset = (list.height - row.measuredHeight) / 2
        val adapterPosition = at + list.headerViewsCount
        if (!animate || appearance.reducedMotion) {
            list.setSelectionFromTop(adapterPosition, offset)
        } else {
            list.smoothScrollToPositionFromTop(adapterPosition, offset, 420)
            if (presentationMode == LyricMode.LEFT) list.post {
                if (touching || viewport !== list || !isAttachedToWindow) return@post
                for (i in 0 until list.childCount) {
                    val child = list.getChildAt(i) as? TextView ?: continue
                    child.translationY = dp(10).toFloat()
                    child.animate().translationY(0f).setDuration(350L).setStartDelay(i * 28L).start()
                }
            }
        }
        pendingCenter = false
    }

    /** Hide only during an explicit rest, intro, or a conservative gap with a known next timestamp. */
    private fun updateGap(position: Long) {
        if (!appearance.interludes && !inGap) return
        val cue = if (appearance.interludes && !touching && followAfter <= SystemClock.uptimeMillis())
            LyricTiming.rest(lyrics.lines, position, trackDurationMs) else null
        val content = getChildAt(0) ?: return
        if (inGap != (cue != null)) {
            inGap = cue != null
            content.animate().cancel()
            val target = if (inGap) 0f else 1f
            if (appearance.reducedMotion || !playing) content.alpha = target
            else content.animate().alpha(target).setDuration(300).start()
            onGapChanged?.invoke(inGap)
        }
        if (cue == null) {
            gapLabel?.visibility = GONE
            return
        }
        val countdown = cue in 1L..3000L
        if (!countdown || width == 0 || height == 0) {
            gapLabel?.visibility = GONE
            return
        }
        val label = gapLabel ?: label("", 20f).apply {
            tag = "lyric_countdown"
            gapLabel = this
            this@FullscreenLyricsView.overlay.add(this)
        }
        label.visibility = VISIBLE
        val dots = when {
            cue > 2000L -> "●   ○   ○"
            cue > 1000L -> "●   ●   ○"
            else -> "●   ●   ●"
        }
        if (label.text != dots || label.width != width || label.height != height) {
            label.text = dots
            label.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            label.layout(0, 0, width, height)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(resumeFollowing)
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (followAfter > 0) postDelayed(resumeFollowing, (followAfter - SystemClock.uptimeMillis()).coerceAtLeast(0))
    }
}
