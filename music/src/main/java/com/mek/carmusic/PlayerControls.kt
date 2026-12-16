package com.mek.carmusic

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/** Native SeekBar semantics and gestures, with a larger touch surface than the painted track. */
internal class PlayerTimeline(
    context: Context, private val accent: Int, private val track: Int, scale: Float,
    private val style: MusicTheme? = null,
) : SeekBar(context) {
    private val unit = scale * resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private var ember: LinearGradient? = null
    private var pressedAt = 0L
    private var from = 0f
    private var target = 0f
    private var growth = 0f
    private val frames = VisualTicker(this, VisualKind.LYRICS) { invalidate() }
    private val waveform = FloatArray(106) { i ->
        .15f + .5f * kotlin.math.abs(kotlin.math.sin(i * .32f) * kotlin.math.cos(i * .11f)) +
            .28f * kotlin.math.abs(kotlin.math.sin(i * 7.51f))
    }

    init {
        max = 1000
        tag = "playback_seek"
        contentDescription = "播放进度"
        thumb = null
        progressDrawable = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        background = null
        val inset = (unit * 12).roundToInt()
        setPadding(inset, 0, inset, 0)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (style == MusicTheme.BLADE_WORLD && w > paddingLeft + paddingRight) {
            ember = LinearGradient(paddingLeft.toFloat(), 0f, (w - paddingRight).toFloat(), 0f,
                0xFFCC351F.toInt(), 0xFFFFBD64.toInt(), Shader.TileMode.CLAMP)
        }
    }

    fun highlight(active: Boolean) {
        pressedAt = SystemClock.uptimeMillis()
        from = growth
        target = if (active) 1f else 0f
        frames.request()
    }

    override fun onDetachedFromWindow() {
        frames.stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val t = ((SystemClock.uptimeMillis() - pressedAt) / 145f).coerceIn(0f, 1f)
        growth = from + (target - from) * (1f - (1f - t) * (1f - t))
        if (t < 1f) frames.request()
        val a = paddingLeft.toFloat()
        val b = (width - paddingRight).toFloat()
        val x = a + (b - a) * progress / max
        val y = height * .5f
        if (style == MusicTheme.ORBITAL || style == MusicTheme.TRAILS) {
            val orbital = style == MusicTheme.ORBITAL
            val count = if (orbital) 101 else waveform.size
            for (i in 0 until count) {
                val px = a + (b - a) * i / (count - 1)
                val h = unit * (1f + growth * .5f) * when {
                    !orbital -> 13f * waveform[i]
                    i % 5 == 0 -> 6f
                    else -> 3f
                }
                ink.color = if (isEnabled && px <= x) accent else track
                canvas.drawRoundRect(px - unit, y - h, px + unit, y + h, unit, unit, ink)
            }
            if (!isEnabled) return
            ink.color = accent
            val half = unit * (1.5f + growth * 2f)
            val hh = unit * (if (orbital) 10f else 16f)
            canvas.drawRoundRect(x-half, y-hh, x+half, y+hh, half, half, ink)
            if (orbital) canvas.drawCircle(x, y - 13f*unit, 3.5f*unit, ink)
            return
        }
        val r = unit * (2.3f + growth * 1.6f)
        ink.color = track
        canvas.drawRoundRect(a, y - r, b, y + r, r, r, ink)
        if (!isEnabled) return
        ink.color = accent
        ink.shader = ember
        canvas.drawRoundRect(a, y - r, x, y + r, r, r, ink)
        ink.shader = null
        if (ember != null) {
            canvas.drawCircle(x, y, unit * (8f + growth * 3f), ink)
            ink.color = 0xFFFFE3AC.toInt()
            canvas.drawCircle(x, y, unit * (4.3f + growth * 2f), ink)
            return
        }
        if (growth > 0f) {
            ink.alpha = (growth * 52).toInt()
            canvas.drawCircle(x, y, unit * 16, ink)
            ink.color = accent
        }
        if (style == MusicTheme.CITY) {
            val half = unit * (3.5f + growth * 1.5f)
            canvas.drawRoundRect(x-half, y-unit*9f, x+half, y+unit*9f, unit, unit, ink)
        } else canvas.drawCircle(x, y, unit * (6.6f + growth * 3f), ink)
    }
}

/** The first touch after hiding always wakes controls and can never seek, skip or pause. */
internal class ImmersivePlayer(context: Context, private val timeoutMs: Long) : FrameLayout(context) {
    private var header: View? = null
    private var transport: View? = null
    private var hidden = false
    private var waking = false
    private var touching = false
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    var playing = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) reveal()
            schedule()
        }

    fun bind(top: View, bottom: View) {
        header = top
        transport = bottom
        schedule()
    }

    private val hide = Runnable {
        if (!canHide()) return@Runnable
        hidden = true
        fade(header, true)
        fade(transport, true)
    }

    private fun canHide() = timeoutMs > 0L && playing && isShown && hasWindowFocus() && !touching &&
        !accessibility.isTouchExplorationEnabled

    private fun schedule() {
        removeCallbacks(hide)
        if (!hidden && canHide()) postDelayed(hide, timeoutMs)
    }

    private fun fade(view: View?, out: Boolean) {
        view ?: return
        view.animate().cancel()
        view.visibility = VISIBLE
        view.animate().alpha(if (out) 0f else 1f).setDuration(if (out) 240L else 160L)
            .withEndAction { if (hidden && out) view.visibility = GONE }.start()
    }

    private fun reveal() {
        if (!hidden) return
        hidden = false
        fade(header, false)
        fade(transport, false)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (timeoutMs == 0L) return super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            removeCallbacks(hide)
            touching = true
            waking = hidden
            reveal()
        }
        val consumed = waking || super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            waking = false
            touching = false
            schedule()
        }
        // Receive the end of gestures that start in empty space.
        return consumed || touching
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        schedule()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) schedule() else {
            touching = false
            removeCallbacks(hide)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hide)
        super.onDetachedFromWindow()
    }
}

/** Fade only the last few characters when the track title is wider than its header slot. */
internal class FadingSongTitle(context: Context, private val ink: Int, scale: Float) : TextView(context) {
    init {
        setTextColor(ink)
        textSize = 22f * scale
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        includeFontPadding = false
        isSingleLine = true
        ellipsize = null
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        paint.shader = if (width > 0 && paint.measureText(text.toString()) > width)
            android.graphics.LinearGradient(width * .79f, 0f, width.toFloat(), 0f, ink, withAlpha(ink, 0),
                android.graphics.Shader.TileMode.CLAMP)
        else null
    }
}

/** While dragging, draw a time and the target line in the player overlay without moving the layout. */
internal class SeekPreview(private val host: FrameLayout, private val scale: Float) {
    private val unit = host.resources.displayMetrics.density * scale
    private fun dp(value: Int) = (unit * value).roundToInt()
    private val label = TextView(host.context).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        textSize = 17f * scale
        setPadding(dp(15), dp(10), dp(15), dp(10))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        background = GradientDrawable().apply { cornerRadius = dp(15).toFloat(); setColor(0xF01A2230.toInt()) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val coordinates = IntArray(2)
    private var visible = false

    fun show(seek: SeekBar, time: String, line: String?) {
        if (!visible) {
            host.overlay.add(label)
            visible = true
        }
        label.text = if (line.isNullOrBlank()) time else "$time    $line"
        label.measure(View.MeasureSpec.makeMeasureSpec((host.width - dp(48)).coerceAtLeast(1), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        host.getLocationInWindow(coordinates)
        val hostTop = coordinates[1]
        seek.getLocationInWindow(coordinates)
        val bottom = coordinates[1] - hostTop
        val x = (host.width - label.measuredWidth) / 2
        label.layout(x, bottom - label.measuredHeight, x + label.measuredWidth, bottom)
    }

    fun hide() {
        host.overlay.remove(label)
        visible = false
    }
}
