package com.mek.carmusic

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A draft is owned by one dialog. Dismissal without Apply has no effect on the player. */
internal class LyricStyleEditor(
    context: Context, private val theme: MusicTheme, private val scale: Float,
    initialMode: LyricMode, initialAppearance: LyricAppearance,
) : LinearLayout(context) {
    var mode = initialMode
        private set
    var appearance = initialAppearance
        private set
    private val preview = FrameLayout(context)
    private val page = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = ScrollView(context).apply { addView(page) }
    private val tabs = LinearLayout(context)
    private val selections = mutableListOf<() -> Unit>()
    private val sample = Lyrics(listOf("黄昏绕过街角", "雨停在那座桥", "把月光装进口袋", "让晚风替我开场", "沿着星光去远方", "天亮前再唱一遍").mapIndexed { i, line ->
        LyricLine(i * 3200L, line, singer = LyricSinger.entries[i % 3])
    })
    private val translated = Lyrics(listOf(
        LyricLine(0, "夜の街", translation = "夜晚的街道", romanization = "Yoru no machi"),
        LyricLine(3200, "星を探して", translation = "寻找星光", romanization = "Hoshi o sagashite"),
        LyricLine(6400, "月をポケットに", translation = "把月光装进口袋", romanization = "Tsuki o poketto ni"),
        LyricLine(9600, "風の中へ", translation = "走进风里", romanization = "Kaze no naka e"),
        LyricLine(12800, "朝が来るまで", translation = "直到天亮", romanization = "Asa ga kuru made"),
    ))
    private var sampleView: FullscreenLyricsView? = null
    private var startedNanos = 0L
    private var lastSampleMs = 0L
    private val ticker = VisualTicker(this, VisualKind.LYRICS) { now ->
        if (startedNanos == 0L) startedNanos = now
        val elapsed = (now - startedNanos) / 1_000_000L
        if (elapsed - lastSampleMs >= 100L) {
            sampleView?.updatePosition(3200L + (elapsed + 3950L) % 9600L)
            lastSampleMs = elapsed
        }
        sampleView?.setEnergy(.28f, 1f - elapsed % 640L / 640f)
    }

    private fun dp(n: Int) = (n * scale * resources.displayMetrics.density).toInt()
    private fun title(value: String, size: Float, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size * scale
        includeFontPadding = false
        setTextColor(if (bold) theme.text else theme.muted)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
    }

    init {
        orientation = VERTICAL
        setPadding(dp(16), 0, dp(16), 0)
        preview.background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xff183044.toInt(), 0xff0b101d.toInt(), 0xff292044.toInt())).apply {
            cornerRadius = dp(16).toFloat()
        }
        preview.clipToOutline = true
        preview.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(preview, LayoutParams(-1, dp(147)))
        listOf("排版", "外观", "动效", "双语").forEachIndexed { i, text ->
            tabs.addView(title(text, 17f, true).apply { setOnClickListener { selectTab(i) } },
                LayoutParams(0, dp(48), 1f).apply { setMargins(dp(2), dp(8), dp(2), dp(9)) })
        }
        addView(tabs)
        addView(scroll, LayoutParams(-1, 0, 1f))
        selectTab(0)
        renderSample()
    }

    private fun renderSample() {
        ticker.stop()
        preview.removeAllViews()
        sampleView = null
        if (mode == LyricMode.SPECTRUM_ONLY) {
            preview.addView(title("纯频谱  ·  隐藏歌词", 19f, true).apply { setTextColor(appearance.activeColor) })
            return
        }
        val bilingual = mode == LyricMode.BILINGUAL
        val view = FullscreenLyricsView(context, scale = scale * .58f, lyricMode = mode)
        view.setAppearance(appearance)
        view.setTrackDuration(19200)
        view.setPlaying(!appearance.reducedMotion)
        view.setLyrics(if (bilingual) translated else sample, false)
        sampleView = view
        preview.addView(view, FrameLayout.LayoutParams(-1, -1))
        startedNanos = 0L
        lastSampleMs = 0L
        view.updatePosition(7150L)
        if (!appearance.reducedMotion) ticker.start()
    }

    // Keep Apply and Cancel in the same place when switching between short and long tabs.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fixedHeight = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST)
            MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightMeasureSpec), MeasureSpec.EXACTLY)
        else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, fixedHeight)
    }

    private fun section(text: String) {
        page.addView(title(text, 15f, true).apply {
            gravity = Gravity.START
            setPadding(dp(4), dp(9), dp(4), dp(10))
        })
    }

    private fun <T> options(
        items: List<T>, columns: Int, prefix: String, label: (T) -> String,
        selected: (T) -> Boolean, action: (T) -> Unit,
    ) {
        for (group in items.chunked(columns)) {
            val row = LinearLayout(context)
            for (item in group) {
                val name = label(item)
                val block = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(6), dp(9), dp(6), dp(9))
                    minimumHeight = dp(49)
                    contentDescription = "$prefix：$name"
                    if (item is LyricMode) tag = "lyric_mode_${item.name}"
                    setOnClickListener {
                        action(item)
                        selections.forEach { refresh -> refresh() }
                        renderSample()
                    }
                }
                val heading = title(name, if (columns > 2) 15f else 17f, true)
                if (item is LyricFont) heading.typeface = item.load(context)
                if (item is LyricInk) heading.setTextColor(item.active)
                block.addView(heading)
                if (item is LyricMode) {
                    block.addView(title(item.description, 12f).apply { setPadding(0, dp(4), 0, 0) })
                }
                selections += {
                    val on = selected(item)
                    val swatch = item is LyricInk
                    block.isSelected = on
                    block.background = GradientDrawable().apply {
                        setColor(when {
                            swatch -> 0xff111a28.toInt()
                            on -> blend(theme.panel, theme.accent, .17f)
                            else -> blend(theme.panel, theme.text, .055f)
                        })
                        cornerRadius = dp(12).toFloat()
                        if (on) setStroke(dp(2), theme.accent)
                    }
                    if (!swatch) heading.setTextColor(if (on) theme.accent else theme.text)
                }
                row.addView(block, LayoutParams(0, -1, 1f).apply { setMargins(dp(3), 0, dp(3), dp(7)) })
            }
            repeat(columns - group.size) { row.addView(View(context), LayoutParams(0, 1, 1f)) }
            page.addView(row, LayoutParams(-1, -2))
        }
    }

    private fun selectTab(index: Int) {
        for (i in 0 until tabs.childCount) {
            val tab = tabs.getChildAt(i) as TextView
            tab.isSelected = i == index
            tab.setTextColor(if (i == index) theme.accent else theme.muted)
            tab.background = if (i == index) theme.card(dp(12).toFloat(), true) else null
        }
        page.removeAllViews()
        selections.clear()
        scroll.scrollTo(0, 0)
        when (index) {
            0 -> options(LyricMode.entries, 2, "歌词模式", { it.label }, { mode == it }) { mode = it }
            1 -> {
                section("歌词颜色")
                options(LyricInk.entries, 3, "歌词颜色", { it.label }, { appearance.ink == it }) {
                    appearance = appearance.copy(ink = it)
                }
                section("字体")
                options(LyricFont.entries, 2, "歌词字体", { it.label }, { appearance.font == it }) {
                    appearance = appearance.copy(font = it)
                }
            }
            2 -> {
                section("逐字点亮  ·  选择效果后预览该排版")
                options(WordEffect.entries, 3, "逐字效果", { it.label }, { appearance.wordEffect == it }) {
                    mode = LyricMode.WORD
                    appearance = appearance.copy(wordEffect = it)
                }
                section("歌词动效")
                options(listOf(false, true), 2, "歌词动效", { if (it) "减少动效" else "标准动效" },
                    { appearance.reducedMotion == it }) { appearance = appearance.copy(reducedMotion = it) }
                section("前奏和间奏  ·  识别到长间隔时暂隐歌词，入句前倒数")
                options(listOf(false, true), 2, "间奏", { if (it) "自动暂隐" else "保持歌词" },
                    { appearance.interludes == it }) { appearance = appearance.copy(interludes = it) }
            }
            3 -> {
                section("双语字幕  ·  使用歌词文件中的译文与罗马音")
                options(TranslationMode.entries, 2, "双语顺序", { it.label }, { appearance.translationMode == it }) {
                    mode = LyricMode.BILINGUAL
                    appearance = appearance.copy(translationMode = it)
                }
                section("副行字号")
                options(listOf(55, 65, 75, 85, 95, 105), 3, "副行字号", { "$it%" },
                    { appearance.translationSizePercent == it }) {
                    mode = LyricMode.BILINGUAL
                    appearance = appearance.copy(translationSizePercent = it)
                }
            }
        }
        selections.forEach { it() }
    }
}
