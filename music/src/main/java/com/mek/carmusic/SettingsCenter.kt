package com.mek.carmusic

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Shortcuts stay in reach as the settings page scrolls. All sections remain accessible. */
internal class SettingsCenter(
    context: Context,
    private val colors: MusicTheme,
    private val scale: Float,
) : LinearLayout(context) {
    private val tabs = LinearLayout(context)
    private val scroller = ScrollView(context)
    private val headings = ArrayList<View>()
    private var selected = -1
    val body = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        orientation = VERTICAL
        tag = "settings_center"
        setPadding(dp(15), 0, dp(15), 0)
        tabs.background = surface(blend(colors.panel, colors.text, .06f))
        tabs.setPadding(dp(3), dp(3), dp(3), dp(3))
        addView(tabs, LayoutParams(-1, -2))
        scroller.isVerticalScrollBarEnabled = false
        scroller.addView(body)
        scroller.setOnScrollChangeListener { _, _, y, _, _ ->
            val index = if (y > 0 && !scroller.canScrollVertically(1)) headings.lastIndex
                else headings.indexOfLast { it.top <= y + dp(5) }
            selectTab(index.coerceAtLeast(0))
        }
        addView(scroller, LayoutParams(-1, 0, 1f))
    }

    private fun dp(value: Int) = (value * scale * resources.displayMetrics.density).toInt()

    private fun surface(fill: Int) = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(fill)
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size * scale
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
        }

    private fun View.press(action: () -> Unit) {
        isFocusable = true
        foreground = RippleDrawable(ColorStateList.valueOf(withAlpha(colors.accent, 57)), null,
            surface(Color.WHITE))
        setOnClickListener { action() }
    }

    fun section(short: String, title: String) {
        val heading = label(title, 19f, colors.text, true).apply {
            isAccessibilityHeading = true
            setPadding(dp(4), dp(17), 0, dp(10))
        }
        headings += heading
        body.addView(heading)
        val tab = label(short, 15f, colors.muted, true).apply {
            minimumHeight = dp(44)
            gravity = Gravity.CENTER
            contentDescription = "前往$title"
            press { scroller.smoothScrollTo(0, heading.top) }
        }
        tabs.addView(tab, LayoutParams(0, -2, 1f))
        if (tabs.childCount == 1) selectTab(0)
    }

    private fun selectTab(index: Int) {
        if (selected == index || index !in 0 until tabs.childCount) return
        selected = index
        for (i in 0 until tabs.childCount) {
            val tab = tabs.getChildAt(i) as TextView
            tab.isSelected = i == index
            tab.background = if (i == index) surface(colors.panel) else null
            tab.setTextColor(if (i == index) colors.accent else colors.muted)
        }
    }

    fun note(value: String): TextView = label(value, 13f, colors.muted).apply {
        setPadding(dp(5), dp(3), dp(5), dp(8))
        setLineSpacing(dp(4).toFloat(), 1f)
        body.addView(this)
    }

    fun entry(icon: String, title: String, detail: String, action: () -> Unit): LinearLayout {
        val entry = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(66)
            setPadding(dp(9), dp(10), dp(8), dp(10))
            background = surface(blend(colors.panel, colors.text, .055f))
            addView(IconView(context, icon, colors.accent), LayoutParams(dp(37), dp(37)))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(8), 0, dp(4), 0)
                addView(label(title, 17f, colors.text, true))
                addView(label(detail, 13f, colors.muted).apply { setPadding(0, dp(4), 0, 0) })
            }, LayoutParams(0, -2, 1f))
            addView(IconView(context, "chevron-right", colors.muted), LayoutParams(dp(26), dp(26)))
            contentDescription = title
            tag = title
            press(action)
        }
        body.addView(entry, LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        return entry
    }

    /** Select on tap and update the highlight in place; entries use stable preference keys. */
    fun <T> options(
        key: String, title: String, choices: List<Pair<T, String>>, initial: T, change: (T) -> Unit,
    ) {
        body.addView(label(title, 16f, colors.text, true).apply {
            setPadding(dp(4), dp(5), dp(4), dp(8))
        })
        val strip = LinearLayout(context).apply {
            background = surface(blend(colors.panel, colors.text, .055f))
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        fun select(value: T) {
            for (i in choices.indices) {
                val item = strip.getChildAt(i) as TextView
                val checked = value == choices[i].first
                item.isSelected = checked
                item.setTextColor(if (checked) colors.accentText else colors.text)
                item.background = if (checked) surface(colors.accent) else null
            }
        }
        for ((value, name) in choices) {
            val item = label(name, 15f, colors.text, true).apply {
                minimumHeight = dp(48)
                gravity = Gravity.CENTER
                tag = "${key}_$value"
                contentDescription = "$title：$name"
                press {
                    if (!isSelected) {
                        select(value)
                        change(value)
                    }
                }
            }
            strip.addView(item, LayoutParams(0, -2, 1f))
        }
        select(initial)
        body.addView(strip, LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }
}
