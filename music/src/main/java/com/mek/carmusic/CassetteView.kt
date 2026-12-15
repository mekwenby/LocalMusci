package com.mek.carmusic

import android.content.Context
import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import kotlin.math.sqrt

/** A cream cassette deck. The caller owns its artwork; this view only reads the bitmap. */
class CassetteView(context: Context) : View(context) {
    var cover: Bitmap? = null
        set(value) {
            field = value
            coverSource.setEmpty()
            if (value != null && !value.isRecycled) {
                val side = minOf(value.width, value.height)
                coverSource.set((value.width - side) / 2, (value.height - side) / 2,
                    (value.width + side) / 2, (value.height + side) / 2)
            }
            invalidate()
        }
    var title = ""
        set(value) {
            if (field == value) return
            field = value
            updateTitle()
            invalidate()
        }
    var progress = 0f
        set(value) {
            val next = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
            if (field == next) return
            field = next
            updateTape()
            if (!playing || !pageVisible) invalidate()
        }
    var playing = false
        set(value) { if (field == value) return; field = value; updateAnimation() }
    var pageVisible = false
        set(value) { if (field == value) return; field = value; updateAnimation() }

    val reelAngle: Float get() = currentAngle

    fun restoreAngle(angle: Float) {
        currentAngle = if (angle.isFinite()) (angle % 360f + 360f) % 360f else 0f
        invalidate()
    }

    private var currentAngle = 0f
    private val ticker = VisualTicker(this, VisualKind.DISC, ::rotateReels)
    private var lastFrameNanos = 0L
    private var drawingScale = 0f
    private var drawingLeft = 0f
    private var drawingTop = 0f
    private var leftTapeRadius = 111f
    private var rightTapeRadius = 66f
    private var displayedTitle = "本地音乐"

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFF1D8.toInt()
        textSize = 61f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val coverSource = Rect()
    private val coverDestination = RectF(106f, 107f, 307f, 308f)
    private val coverClip = Path().apply {
        addRoundRect(coverDestination, 13f, 13f, Path.Direction.CW)
    }
    private val windowClip = Path().apply {
        addRoundRect(222f, 265f, 889f, 444f, 17f, 17f, Path.Direction.CW)
    }
    private val tapePath = Path()
    private val material = Picture()
    private val shellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 47f, 0f, 590f,
            intArrayOf(0xFFFFF5DE.toInt(), 0xFFF0DFC1.toInt(), 0xFFE3D0AD.toInt()),
            floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
    }
    private val trayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 15f, 0f, 620f,
            intArrayOf(0xFFFFF5E3.toInt(), 0xFFCCB38D.toInt(), 0xFFF3E5CD.toInt()),
            floatArrayOf(0f, .18f, 1f), Shader.TileMode.CLAMP)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 94f, 0f, 247f,
            intArrayOf(0xFFE36530.toInt(), 0xFFCA481F.toInt()), null, Shader.TileMode.CLAMP)
    }
    private val windowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 258f, 0f, 448f,
            intArrayOf(0xFF302B23.toInt(), 0xFF756A58.toInt(), 0xFF3F382D.toInt()),
            floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
    }
    private val tapePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 113f,
            intArrayOf(0xFF35271D.toInt(), 0xFF68503B.toInt(), 0xFF3D2C20.toInt()),
            floatArrayOf(0f, .7f, 1f), Shader.TileMode.CLAMP)
    }
    private val hubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(-44f, -62f, 45f, 62f,
            intArrayOf(0xFFFFF8E7.toInt(), 0xFFE1CCA7.toInt(), 0xFFFAECCE.toInt()),
            floatArrayOf(0f, .6f, 1f), Shader.TileMode.CLAMP)
    }
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(238f, 280f, 880f, 424f,
            intArrayOf(0x1BFFFFFF, 0x04FFFFFF, 0x34FFFFFF, 0x08FFFFFF),
            floatArrayOf(0f, .48f, .59f, 1f), Shader.TileMode.CLAMP)
    }
    private val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(106f, 107f, 307f, 308f,
            intArrayOf(0xFFE5AD6C.toInt(), 0xFFC86437.toInt(), 0xFF6B6950.toInt()),
            floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
    }

    init {
        updateTitle()
        updateTape()
        val canvas = material.beginRecording(DESIGN_WIDTH, DESIGN_HEIGHT)
        drawMaterial(canvas)
        material.endRecording()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        drawingScale = minOf(w / DESIGN_WIDTH.toFloat(), h / DESIGN_HEIGHT.toFloat())
        drawingLeft = (w - DESIGN_WIDTH * drawingScale) * .5f
        drawingTop = (h - DESIGN_HEIGHT * drawingScale) * .5f
    }

    private fun updateTitle() {
        val clean = title.replace('\n', ' ').replace('\r', ' ').trim().ifEmpty { "本地音乐" }
        displayedTitle = TextUtils.ellipsize(clean, titlePaint, 475f, TextUtils.TruncateAt.END).toString()
    }

    private fun updateTape() {
        // Tape occupies annular area: radius changes with the square root of elapsed length.
        val innerArea = 66f * 66f
        val tapeArea = 111f * 111f - innerArea
        leftTapeRadius = sqrt(innerArea + tapeArea * (1f - progress))
        rightTapeRadius = sqrt(innerArea + tapeArea * progress)
        tapePath.reset()
        tapePath.moveTo(405f, 351f + leftTapeRadius)
        tapePath.quadTo(540f, 438f, 733f, 351f + rightTapeRadius)
    }

    private fun drawMaterial(canvas: Canvas) {
        // The casing, paper grain and screws are recorded once; only reels and metadata redraw.
        for (i in 6 downTo 1) {
            fillRound(canvas, 12f - i, 17f + i * 2f, 988f + i, 624f + i * 2f,
                52f + i, Color.argb(3, 85, 58, 25))
        }
        fillRound(canvas, 10f, 8f, 990f, 624f, 53f, 0xFFFFF4E1.toInt())
        canvas.drawRoundRect(22f, 21f, 978f, 615f, 44f, 44f, trayPaint)
        fillRound(canvas, 37f, 38f, 963f, 603f, 36f, 0xFFB79B70.toInt())
        fillRound(canvas, 43f, 44f, 957f, 596f, 34f, 0xFFD7BF96.toInt())
        canvas.drawRoundRect(48f, 46f, 952f, 590f, 31f, 31f, shellPaint)
        strokeRound(canvas, 49f, 47f, 951f, 589f, 30f, 0xB0FFF9E9.toInt(), 3f)

        // Fine moulding lines and paper grain stay below the contrast of the useful content.
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f
        for (y in 57..579 step 5) {
            paint.color = if (y % 2 == 0) 0x0DFFFFFF else 0x06765434
            canvas.drawLine(72f, y.toFloat(), 928f, y.toFloat(), paint)
        }
        paint.style = Paint.Style.FILL
        fillRound(canvas, 82f, 92f, 918f, 464f, 22f, 0xFFEBDAB9.toInt())
        strokeRound(canvas, 82f, 92f, 918f, 464f, 22f, 0x669F8054, 1.5f)
        val labelShape = Path().apply {
            moveTo(108f, 94f); lineTo(892f, 94f); lineTo(916f, 118f)
            lineTo(916f, 246f); lineTo(84f, 246f); lineTo(84f, 118f); close()
        }
        canvas.drawPath(labelShape, labelPaint)
        paint.color = 0x16FFF6E5; paint.strokeWidth = 1f
        for (y in 98..243 step 4) canvas.drawLine(100f, y.toFloat(), 901f, y.toFloat(), paint)
        fillRound(canvas, 845f, 136f, 908f, 202f, 10f, 0xFFEBD4A9.toInt())
        strokeRound(canvas, 846f, 137f, 907f, 201f, 9f, 0xAAFFF3D7.toInt(), 1.5f)
        paint.color = 0xFF6C452A.toInt(); paint.textSize = 45f; paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        canvas.drawText("A", 876.5f, 185f, paint)

        fillRound(canvas, 210f, 250f, 902f, 455f, 25f, 0xFFAF9671.toInt())
        strokeRound(canvas, 210f, 250f, 902f, 455f, 25f, 0xD9FFF3D8.toInt(), 3f)
        fillRound(canvas, 216f, 257f, 895f, 449f, 20f, 0xFF30291F.toInt())
        canvas.drawRoundRect(222f, 265f, 889f, 444f, 17f, 17f, windowPaint)

        val lowerLip = Path().apply {
            moveTo(284f, 485f); lineTo(716f, 485f); quadTo(727f, 485f, 731f, 497f)
            lineTo(765f, 590f); lineTo(235f, 590f); lineTo(269f, 497f)
            quadTo(273f, 485f, 284f, 485f); close()
        }
        paint.color = 0x38FFF8E7
        canvas.drawPath(lowerLip, paint)
        paint.style = Paint.Style.STROKE; paint.color = 0x70FFF5DC; paint.strokeWidth = 4f
        canvas.drawPath(lowerLip, paint)
        paint.style = Paint.Style.FILL
        drawHole(canvas, 291f, 556f, 17f)
        drawHole(canvas, 709f, 556f, 17f)
        fillRound(canvas, 368f, 529f, 395f, 560f, 9f, 0xFF674E2D.toInt())
        strokeRound(canvas, 368f, 529f, 395f, 560f, 9f, 0x80B59B70.toInt(), 2f)
        fillRound(canvas, 605f, 529f, 632f, 560f, 9f, 0xFF674E2D.toInt())
        strokeRound(canvas, 605f, 529f, 632f, 560f, 9f, 0x80B59B70.toInt(), 2f)
        fillRound(canvas, 453f, 551f, 547f, 590f, 10f, 0xFFD0B58A.toInt())
        strokeRound(canvas, 453f, 551f, 547f, 590f, 10f, 0x88AE8E5C.toInt(), 2f)
        // Moulded finger grips at the bottom corners and a scale moulded into the window.
        for (side in 0..1) {
            val x = if (side == 0) 123f else 799f
            for (i in 0..9) {
                val y = 491f + i * 7.5f
                fillRound(canvas, x, y, x + 78f, y + 4f, 2f, 0x629D7B48)
                fillRound(canvas, x, y, x + 78f, y + 1.8f, 1f, 0xBFFFF6DC.toInt())
            }
        }
        for (i in 0..12) {
            val x = 525f + 7.25f * i
            val length = if (i % 3 == 0) 19f else 10f
            fillRound(canvas, x, 305f, x + 2f, 305f + length, 1f, 0xBCD9CDB9.toInt())
        }
        fillRound(canvas, 524f, 345f, 614f, 350f, 2f, 0x9122180F.toInt())
        fillRound(canvas, 524f, 350f, 614f, 351.5f, 1f, 0x61FFDBB9)
        for (i in 0..2) {
            val shade = when (i) {
                0 -> 0xFFFFAE4F.toInt()
                1 -> 0xFFE67836.toInt()
                else -> 0xFFB53D1D.toInt()
            }
            val x = 104f + i * 31f
            fillRound(canvas, x, 340f, x + 23f, 438f, 2f, shade)
        }
        drawScrew(canvas, 81f, 80f)
        drawScrew(canvas, 919f, 80f)
        drawScrew(canvas, 81f, 550f)
        drawScrew(canvas, 919f, 550f)
    }

    private fun drawHole(canvas: Canvas, x: Float, y: Float, radius: Float) {
        paint.style = Paint.Style.FILL; paint.color = 0xCCFFF5DE.toInt()
        canvas.drawCircle(x, y + 1f, radius + 2f, paint)
        paint.color = 0xFF443019.toInt(); canvas.drawCircle(x, y, radius, paint)
        paint.color = 0xFF604526.toInt(); canvas.drawCircle(x, y - 2f, radius - 3f, paint)
    }

    private fun drawScrew(canvas: Canvas, x: Float, y: Float) {
        paint.style = Paint.Style.FILL; paint.color = 0x55A2865C
        canvas.drawCircle(x, y + 2f, 18f, paint)
        paint.color = 0xFFFFF4DA.toInt(); canvas.drawCircle(x, y, 17f, paint)
        paint.color = 0xFFBFA57D.toInt(); canvas.drawCircle(x, y, 13f, paint)
        paint.style = Paint.Style.STROKE; paint.color = 0xFFF7E8C7.toInt(); paint.strokeWidth = 2f
        canvas.drawCircle(x, y, 12f, paint)
        paint.strokeWidth = 4f; paint.color = 0xFF6F6046.toInt(); paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(x - 7f, y, x + 7f, y, paint)
        canvas.drawLine(x, y - 7f, x, y + 7f, paint)
        paint.style = Paint.Style.FILL; paint.strokeCap = Paint.Cap.BUTT
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (drawingScale <= 0f) return
        canvas.save()
        canvas.translate(drawingLeft, drawingTop)
        canvas.scale(drawingScale, drawingScale)
        if (isPressed) canvas.scale(.987f, .987f, 500f, 320f)
        canvas.drawPicture(material)
        canvas.save()
        canvas.clipPath(windowClip)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 6f; paint.color = 0xFF3D291C.toInt()
        canvas.drawPath(tapePath, paint)
        paint.style = Paint.Style.FILL
        drawReel(canvas, 405f, leftTapeRadius, currentAngle)
        drawReel(canvas, 733f, rightTapeRadius, currentAngle + 23f)
        canvas.drawRect(222f, 265f, 889f, 444f, glassPaint)
        canvas.restore()
        strokeRound(canvas, 222f, 265f, 889f, 444f, 17f, 0x327C6F58, 1.5f)
        drawCover(canvas)
        if (drawingScale >= .28f) {
            canvas.drawText(displayedTitle, 342f, 194f, titlePaint)
        }
        canvas.restore()
    }

    private fun drawReel(canvas: Canvas, centerX: Float, tapeRadius: Float, angle: Float) {
        canvas.save()
        canvas.translate(centerX, 351f)
        canvas.drawCircle(0f, 0f, tapeRadius, tapePaint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f
        for (i in 1..16) {
            paint.color = if (i % 2 == 0) 0x388F7757 else 0x4830231A
            val radius = 66f + (tapeRadius - 66f) * i / 16f
            canvas.drawCircle(0f, 0f, radius, paint)
        }
        paint.style = Paint.Style.FILL; paint.color = 0x55000000
        canvas.drawCircle(0f, 3f, 66f, paint)
        canvas.drawCircle(0f, 0f, 65f, hubPaint)
        paint.color = 0xFFFFF4DA.toInt(); paint.style = Paint.Style.STROKE; paint.strokeWidth = 3f
        canvas.drawCircle(0f, 0f, 61f, paint)
        paint.color = 0xFFAF9973.toInt(); paint.strokeWidth = 1.5f
        canvas.drawCircle(0f, 0f, 55f, paint)
        paint.style = Paint.Style.FILL; paint.color = 0xFF494333.toInt()
        canvas.drawCircle(0f, 0f, 49f, paint)
        canvas.rotate(angle)
        for (i in 0 until 8) {
            canvas.drawRoundRect(-8f, -57f, 8f, -38f, 3f, 3f, hubPaint)
            canvas.rotate(45f)
        }
        paint.color = 0xFF746951.toInt(); canvas.drawCircle(0f, 0f, 29f, paint)
        paint.color = 0xFF302D25.toInt(); canvas.drawCircle(0f, 0f, 25f, paint)
        paint.color = 0xFF534D3E.toInt(); canvas.drawCircle(0f, -1f, 17f, paint)
        paint.style = Paint.Style.STROKE; paint.color = 0x449B8F73; paint.strokeWidth = 2f
        canvas.drawCircle(0f, -1f, 16f, paint)
        paint.style = Paint.Style.FILL
        canvas.restore()
    }

    private fun drawCover(canvas: Canvas) {
        fillRound(canvas, 99f, 103f, 315f, 318f, 19f, 0x269D783C)
        fillRound(canvas, 99f, 100f, 314f, 315f, 19f, 0xFFFFF1D5.toInt())
        strokeRound(canvas, 100f, 101f, 313f, 314f, 18f, 0xFFBBA17A.toInt(), 1.5f)
        canvas.save()
        canvas.clipPath(coverClip)
        val bitmap = cover
        if (bitmap != null && !bitmap.isRecycled && !coverSource.isEmpty) {
            canvas.drawBitmap(bitmap, coverSource, coverDestination, bitmapPaint)
        } else {
            canvas.drawRect(coverDestination, placeholderPaint)
            paint.color = 0xF0FFF0D3.toInt(); paint.textAlign = Paint.Align.CENTER
            paint.textSize = 96f; paint.typeface = Typeface.DEFAULT
            canvas.drawText("♪", coverDestination.centerX(), 242f, paint)
        }
        canvas.restore()
        strokeRound(canvas, 106f, 107f, 307f, 308f, 13f, 0x70FFF6E2, 2f)
    }

    private fun fillRound(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float,
                          radius: Float, color: Int) {
        paint.style = Paint.Style.FILL; paint.color = color
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
    }

    private fun strokeRound(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float,
                            radius: Float, color: Int, width: Float) {
        paint.style = Paint.Style.STROKE; paint.color = color; paint.strokeWidth = width
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
        paint.style = Paint.Style.FILL
    }

    private fun updateAnimation() {
        lastFrameNanos = 0L
        if (playing && pageVisible) ticker.start() else ticker.stop()
    }

    private fun rotateReels(frameTimeNanos: Long) {
        val previous = lastFrameNanos
        lastFrameNanos = frameTimeNanos
        if (previous == 0L) return
        currentAngle = (currentAngle + (frameTimeNanos - previous) / 1_000_000_000f * 42f) % 360f
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) lastFrameNanos = 0L
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) lastFrameNanos = 0L
    }

    private companion object {
        const val DESIGN_WIDTH = 1000
        const val DESIGN_HEIGHT = 640
    }
}
