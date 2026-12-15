package com.mek.carmusic

import android.content.Context
import android.graphics.*
import android.view.View

/** The whole record and cover share one transform; the tonearm stays on the deck. */
class RecordView(context: Context) : View(context) {
    var theme = MusicTheme.MINIMAL
        set(value) { field = value; updateMaterial(); invalidate() }
    var cover: Bitmap? = null
        set(value) {
            field = value
            value?.let {
                val side = minOf(it.width, it.height)
                coverSource.set((it.width - side) / 2, (it.height - side) / 2, (it.width + side) / 2, (it.height + side) / 2)
            }
            invalidate()
        }
    var playing = false
        set(value) { if (field == value) return; field = value; updateAnimation() }
    var pageVisible = false
        set(value) { if (field == value) return; field = value; updateAnimation() }
    var recordAngle = 0f
        private set
    fun restoreAngle(angle: Float) { recordAngle = angle % 360f; invalidate() }
    private val ticker = VisualTicker(this, VisualKind.DISC, ::rotateDisc)
    private var lastFrame = 0L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
    private val grooves = Picture()
    private var metal: Shader? = null
    private var pivotMetal: Shader? = null
    private val recordClip = Path()
    private val armPath = Path()
    private val coverSource = Rect()
    private val coverDestination = RectF()
    private var placeholderShader: Shader? = null
    private var materialShader: Shader? = null
    private var gleamShader: Shader? = null
    private var radius = 0f
    private var centerX = 0f
    private var centerY = 0f
    private var pivotX = 0f
    private var pivotY = 0f
    private var armEndX = 0f
    private var armEndY = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        radius = minOf(w * .399f, h * .486f)
        centerX = w * .47f; centerY = h * .5f
        val r = radius; val cx = centerX; val cy = centerY
        updateMaterial()
        if (r <= 0f) return
        // A fixed reflection over the rotating printed disc, with warm metal on the platter.
        gleamShader = SweepGradient(cx, cy, intArrayOf(
            0x00FFF6E7, 0x00FFF6E7, 0x2CFFF6DF, 0x09FFF6E7, 0x00FFF6E7,
            0x00FFF6E7, 0x0AFFF6E7, 0x30FFF8E0, 0x04FFF6E7, 0x00FFF6E7),
            floatArrayOf(0f, .035f, .108f, .132f, .22f, .525f, .567f, .605f, .68f, 1f))
        val brass = intArrayOf(0xFF8A6445.toInt(), 0xFFFDE6BA.toInt(), 0xFFAD865D.toInt(),
            0xFFFFF7D9.toInt(), 0xFF8A6445.toInt())
        metal = SweepGradient(cx, cy, brass, null)
        val texture = grooves.beginRecording(w, h)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        for (i in 55..98) {
            paint.strokeWidth = if (i % 9 == 0) r * .0045f else maxOf(.6f, r * .00185f)
            paint.color = if (i % 3 == 0) 0x26FFFBEF else 0x4B090500
            texture.drawCircle(cx, cy, r * i * .01f, paint)
        }
        grooves.endRecording()
        recordClip.reset(); recordClip.addCircle(cx, cy, r, Path.Direction.CW)
        coverDestination.set(cx - r, cy - r, cx + r, cy + r)
        pivotX = cx + r * 1.08f; pivotY = cy - r * .88f
        pivotMetal = SweepGradient(pivotX, pivotY, brass, null)
        armEndX = cx + r * .76f; armEndY = cy + r * .28f
        armPath.reset(); armPath.moveTo(pivotX, pivotY); armPath.lineTo(cx + r * .9f, cy - r * .05f); armPath.lineTo(armEndX, armEndY)
    }
    private fun updateMaterial() {
        if (radius <= 0f) return
        placeholderShader = RadialGradient(centerX, centerY, radius,
            intArrayOf(blend(theme.panel, theme.accent, .42f), blend(theme.panel, theme.secondary, .2f), theme.panel),
            floatArrayOf(0f, .62f, 1f), Shader.TileMode.CLAMP)
        materialShader = RadialGradient(centerX, centerY, radius,
            intArrayOf(0x00000000, 0x08000000, 0x9F0C0908.toInt(), 0xB70B0807.toInt(), 0xE9000000.toInt()),
            floatArrayOf(0f, .505f, .535f, .94f, 1f), Shader.TileMode.CLAMP)
    }
    private fun updateAnimation() {
        lastFrame = 0L
        if (playing && pageVisible) ticker.start() else ticker.stop()
    }
    private fun rotateDisc(frameTimeNanos: Long) {
        val previous = lastFrame
        lastFrame = frameTimeNanos
        if (previous == 0L) return
        recordAngle = (recordAngle + (frameTimeNanos - previous) / 1_000_000_000f * 36f) % 360f
        invalidate()
    }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) lastFrame = 0L
    }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) lastFrame = 0L
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = radius
        if (r <= 0f) return
        val cx = centerX; val cy = centerY
        canvas.save(); canvas.rotate(recordAngle, cx, cy); canvas.clipPath(recordClip)
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = Color.WHITE
        cover?.takeIf { !it.isRecycled }?.let { bitmap ->
            canvas.drawBitmap(bitmap, coverSource, coverDestination, paint)
        } ?: run {
            paint.shader = placeholderShader; canvas.drawCircle(cx, cy, r, paint); paint.shader = null
            paint.color = theme.accent; paint.textAlign = Paint.Align.CENTER; paint.textSize = r * .58f
            canvas.drawText("♪", cx, cy + r * .18f, paint)
        }
        canvas.restore()
        paint.color = Color.WHITE
        paint.shader = materialShader
        canvas.drawCircle(cx, cy, r, paint)
        paint.shader = null
        canvas.drawPicture(grooves)
        paint.shader = gleamShader
        canvas.drawCircle(cx, cy, r, paint)
        paint.style = Paint.Style.STROKE
        paint.shader = metal
        paint.strokeWidth = maxOf(1f, r * .011f)
        canvas.drawCircle(cx, cy, r * .994f, paint)
        paint.strokeWidth = maxOf(.8f, r * .004f)
        canvas.drawCircle(cx, cy, r * .958f, paint)
        canvas.drawCircle(cx, cy, r * .52f, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(cx, cy, r * .034f, paint)
        paint.shader = null
        paint.color = Color.BLACK
        canvas.drawCircle(cx, cy, r * .014f, paint)
        val px = pivotX; val py = pivotY
        val ex = armEndX; val ey = armEndY
        paint.style = Paint.Style.FILL
        paint.color = 0xBD060402.toInt()
        canvas.drawCircle(px, py + r * .012f, r * .104f, paint)
        paint.shader = pivotMetal
        paint.color = Color.WHITE
        canvas.drawCircle(px, py, r * .093f, paint)
        paint.shader = null
        paint.color = 0xFF2C221C.toInt()
        canvas.drawCircle(px, py, r * .073f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = r * .055f
        paint.color = 0xA0000000.toInt()
        canvas.drawPath(armPath, paint)
        paint.strokeWidth = r * .033f
        paint.color = Color.WHITE
        paint.shader = metal
        canvas.drawPath(armPath, paint)
        paint.shader = null
        paint.color = 0xA2FFF4D0.toInt()
        paint.strokeWidth = r * .007f
        canvas.drawPath(armPath, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.shader = pivotMetal
        canvas.drawCircle(px, py, r * .05f, paint)
        paint.shader = null
        canvas.save()
        canvas.rotate(28f, ex, ey)
        paint.color = 0xFF1B1713.toInt()
        canvas.drawRoundRect(ex - r * .047f, ey - r * .082f, ex + r * .047f, ey + r * .112f, r * .017f, r * .017f, paint)
        paint.color = theme.accent
        canvas.drawRoundRect(ex - r * .036f, ey - r * .066f, ex + r * .036f, ey + r * .053f, r * .011f, r * .011f, paint)
        canvas.drawRect(ex - r * .034f, ey + r * .081f, ex + r * .034f, ey + r * .095f, paint)
        canvas.restore()
    }
}
