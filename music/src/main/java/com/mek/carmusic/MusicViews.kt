package com.mek.carmusic

import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import java.util.concurrent.Executors

class IconView @JvmOverloads constructor(context: Context, icon: String = "music", tint: Int = Color.WHITE) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val drawing = Picture()
    private var meters: FloatArray? = null

    /** Reuse the stage FFT and its rate limit. No additional clock or audio tap. */
    fun showSpectrum(bands: FloatArray?) {
        if (bands == null || bands.isEmpty()) {
            if (meters != null) { meters = null; invalidate() }
            return
        }
        if (!isShown) return
        val bars = meters ?: FloatArray(5).also { meters = it }
        for (i in bars.indices) {
            var high = 0f
            for (j in i * bands.size / 5 until (i + 1) * bands.size / 5) high = maxOf(high, bands[j])
            bars[i] = 2f + 9f * high.coerceIn(0f, 1f)
        }
        invalidate()
    }
    var icon = icon
        set(value) { if (field != value) { field = value; rebuildIcon(); invalidate() } }
    var tint = tint
        set(value) { if (field != value) { field = value; rebuildIcon(); invalidate() } }
    var filled: Boolean = false
        set(value) { if (field != value) { field = value; rebuildIcon(); invalidate() } }
    init { rebuildIcon() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = minOf(width, height) * when (icon) {
            "play", "pause" -> .65f
            "previous", "next" -> .68f
            "chevron-right", "back", "chevron-down" -> .61f
            else -> .64f
        }
        canvas.save(); canvas.translate((width - side) / 2f, (height - side) / 2f); canvas.scale(side / 24f, side / 24f)
        val bars = meters
        if (icon == "spectrum" && bars != null) {
            p.style = Paint.Style.FILL
            for (i in bars.indices) {
                val x = 3.4f + i * 4.3f
                canvas.drawRoundRect(x - 1.35f, 12f - bars[i], x + 1.35f, 12f + bars[i], 1.35f, 1.35f, p)
            }
        } else canvas.drawPicture(drawing)
        canvas.restore()
    }
    /** Record vector geometry when the icon changes, never on each render frame. */
    private fun rebuildIcon() {
        val canvas = drawing.beginRecording(24, 24)
        p.color = tint
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.88f
        p.strokeJoin = Paint.Join.ROUND
        p.strokeCap = Paint.Cap.ROUND
        fun line(x: Float, y: Float, a: Float, b: Float) = canvas.drawLine(x, y, a, b, p)
        fun shape(vararg xy: Float) {
            path.rewind()
            path.moveTo(xy[0], xy[1])
            for (i in 2 until xy.size step 2) path.lineTo(xy[i], xy[i + 1])
            canvas.drawPath(path, p)
        }
        fun roundedPlay() {
            path.moveTo(6f, 4.83f)
            path.cubicTo(6f, 3.12f, 7.4f, 2.32f, 8.9f, 3.16f)
            path.lineTo(21.07f, 10.35f)
            path.cubicTo(22.42f, 11.14f, 22.42f, 12.86f, 21.07f, 13.65f)
            path.lineTo(8.9f, 20.84f)
            path.cubicTo(7.4f, 21.68f, 6f, 20.88f, 6f, 19.17f)
            path.close()
        }
        path.rewind()
        path.fillType = Path.FillType.EVEN_ODD
        when (icon) {
            "play" -> {
                p.style = Paint.Style.FILL
                roundedPlay()
                canvas.drawPath(path, p)
            }
            "player", "playing" -> {
                if (!filled) canvas.drawCircle(12f, 12f, 9.6f, p)
                p.style = Paint.Style.FILL
                if (filled) path.addCircle(12f, 12f, 10.4f, Path.Direction.CW)
                val disk = Path(path)
                path.rewind()
                roundedPlay()
                path.transform(Matrix().apply { setScale(.52f, .52f, 12f, 12f) })
                disk.addPath(path)
                canvas.drawPath(disk, p)
            }
            "pause" -> {
                p.style = Paint.Style.FILL
                canvas.drawRoundRect(4.55f, 3f, 10.05f, 21f, 1.75f, 1.75f, p)
                canvas.drawRoundRect(13.95f, 3f, 19.45f, 21f, 1.75f, 1.75f, p)
            }
            "previous", "next" -> {
                canvas.save()
                if (icon == "previous") canvas.scale(-1f, 1f, 12f, 12f)
                p.style = Paint.Style.FILL
                roundedPlay()
                path.transform(Matrix().apply { setScale(.84f, .89f); postTranslate(-2.05f, 1.32f) })
                canvas.drawPath(path, p)
                canvas.drawRoundRect(17.45f, 4f, 21f, 20f, 1.3f, 1.3f, p)
                canvas.restore()
            }
            "music", "library" -> {
                p.strokeWidth = if (filled) 2.4f else 1.85f
                shape(9f, 17.6f, 9f, 5.4f, 20.4f, 3f, 20.4f, 15.2f)
                if (filled) {
                    p.style = Paint.Style.FILL
                    shape(9f, 5.4f, 20.4f, 3f, 20.4f, 7.1f, 9f, 9.5f)
                } else line(9f, 8.8f, 20.4f, 6.4f)
                if (filled) p.style = Paint.Style.FILL_AND_STROKE
                canvas.drawOval(2.8f, 15f, 9f, 20.5f, p)
                canvas.drawOval(14.2f, 12.6f, 20.4f, 18.1f, p)
            }
            "playlist" -> {
                if (filled) {
                    p.style = Paint.Style.FILL
                    path.addRoundRect(2f, 2.5f, 22f, 21.5f, 4f, 4f, Path.Direction.CW)
                    for (i in 0..2) path.addRoundRect(5.5f, 6.6f + i * 4.5f,
                        if (i == 2) 14f else 18.5f, 8.4f + i * 4.5f, .9f, .9f, Path.Direction.CW)
                    canvas.drawPath(path, p)
                } else {
                    canvas.drawRoundRect(2.8f, 3.3f, 21.2f, 20.7f, 3.4f, 3.4f, p)
                    for (i in 0..2) line(6.5f, 7.8f + i * 4.2f, if (i == 2) 13f else 17.5f, 7.8f + i * 4.2f)
                }
            }
            "queue", "playlist-add" -> {
                line(3f, 5.4f, 20.5f, 5.4f)
                line(3f, 11.8f, 11.5f, 11.8f)
                line(3f, 18.2f, 10f, 18.2f)
                if (icon == "queue") {
                    p.style = Paint.Style.FILL
                    roundedPlay()
                    path.transform(Matrix().apply { setScale(.49f, .56f); postTranslate(12f, 8.6f) })
                    canvas.drawPath(path, p)
                } else {
                    line(18f, 11f, 18f, 20f)
                    line(13.5f, 15.5f, 22.5f, 15.5f)
                }
            }
            "cloud", "online" -> {
                p.strokeWidth = 1.85f
                path.moveTo(6.8f, 18.4f)
                path.cubicTo(3.5f, 18.4f, 2f, 16.3f, 2f, 13.9f)
                path.cubicTo(2f, 11.5f, 3.8f, 9.8f, 6.2f, 9.6f)
                path.cubicTo(7f, 6.3f, 9.9f, 4f, 13.2f, 4f)
                path.cubicTo(16.9f, 4f, 19.6f, 6.6f, 19.9f, 10f)
                path.cubicTo(21.6f, 10.5f, 22.5f, 12f, 22.5f, 13.8f)
                path.cubicTo(22.5f, 16.4f, 20.5f, 18.4f, 17.6f, 18.4f)
                path.lineTo(6.8f, 18.4f)
                path.close()
                if (filled) p.style = Paint.Style.FILL
                canvas.drawPath(path, p)
            }
            "folder" -> {
                path.moveTo(2.5f, 7f)
                path.quadTo(2.5f, 4.4f, 5f, 4.4f)
                path.lineTo(9.1f, 4.4f)
                path.lineTo(12.2f, 7.5f)
                path.lineTo(19f, 7.5f)
                path.quadTo(21.5f, 7.5f, 21.5f, 10f)
                path.lineTo(21.5f, 17.7f)
                path.quadTo(21.5f, 20f, 19f, 20f)
                path.lineTo(5f, 20f)
                path.quadTo(2.5f, 20f, 2.5f, 17.7f)
                path.close()
                if (filled) p.style = Paint.Style.FILL
                canvas.drawPath(path, p)
            }
            "usb", "source", "sources" -> {
                p.strokeWidth = 1.78f
                canvas.drawRoundRect(7.3f, 2.2f, 16.7f, 9.5f, 1f, 1f, p)
                line(10.4f, 4.95f, 10.4f, 6.3f)
                line(13.6f, 4.95f, 13.6f, 6.3f)
                path.addRoundRect(5f, 9.3f, 19f, 21.8f, 3.2f, 3.2f, Path.Direction.CW)
                if (filled) {
                    p.style = Paint.Style.FILL
                    path.addRoundRect(9.5f, 16.3f, 14.5f, 18.1f, .9f, .9f, Path.Direction.CW)
                } else line(10f, 17f, 14f, 17f)
                canvas.drawPath(path, p)
            }
            "search" -> { canvas.drawCircle(10.4f, 10.4f, 7.2f, p); line(15.5f, 15.5f, 21.5f, 21.5f) }
            "sort" -> {
                line(2.7f, 5.6f, 13.6f, 5.6f)
                line(2.7f, 11.9f, 11.2f, 11.9f)
                line(2.7f, 18.2f, 8.5f, 18.2f)
                line(18f, 4.2f, 18f, 20f)
                shape(14f, 16f, 18f, 20f, 22f, 16f)
            }
            "plus" -> { line(12f, 3.8f, 12f, 20.2f); line(3.8f, 12f, 20.2f, 12f) }
            "close" -> { line(5.2f, 5.2f, 18.8f, 18.8f); line(5.2f, 18.8f, 18.8f, 5.2f) }
            "more" -> {
                p.style = Paint.Style.FILL
                for (i in 0..2) canvas.drawCircle(4.75f + i * 7.25f, 12f, 1.7f, p)
            }
            "heart", "heart-filled" -> {
                if (icon == "heart-filled" || filled) p.style = Paint.Style.FILL
                path.moveTo(12f, 20.85f)
                path.cubicTo(9.1f, 18.5f, 2.35f, 14.41f, 2.35f, 8.93f)
                path.cubicTo(2.35f, 3.21f, 8.65f, 1.68f, 12f, 6.24f)
                path.cubicTo(15.35f, 1.68f, 21.65f, 3.21f, 21.65f, 8.93f)
                path.cubicTo(21.65f, 14.41f, 14.9f, 18.5f, 12f, 20.85f)
                path.close()
                canvas.drawPath(path, p)
            }
            "repeat", "repeat-one" -> {
                path.moveTo(3f, 11f)
                path.quadTo(3f, 6f, 8f, 6f)
                path.lineTo(20f, 6f)
                path.moveTo(21f, 13f)
                path.quadTo(21f, 18f, 16f, 18f)
                path.lineTo(4f, 18f)
                canvas.drawPath(path, p)
                shape(17f, 2.8f, 20.4f, 6f, 17f, 9.2f)
                shape(7f, 14.8f, 3.6f, 18f, 7f, 21.2f)
                if (icon == "repeat-one") shape(10.65f, 10.7f, 12.6f, 9.2f, 12.6f, 14.8f)
            }
            "refresh" -> {
                canvas.drawArc(3f, 3f, 21f, 21f, 9f, 297f, false, p)
                shape(17.4f, 1.8f, 18f, 5.5f, 13.95f, 6.2f)
            }
            "shuffle" -> {
                path.moveTo(2.5f, 6f)
                path.cubicTo(10.4f, 6f, 12.2f, 18f, 19.6f, 18f)
                path.moveTo(2.5f, 18f)
                path.quadTo(6.6f, 18f, 9f, 14.45f)
                path.moveTo(13.75f, 9.3f)
                path.quadTo(16.6f, 6f, 19.6f, 6f)
                canvas.drawPath(path, p)
                shape(17.8f, 2.8f, 21f, 6f, 17.8f, 9.2f)
                shape(17.8f, 14.8f, 21f, 18f, 17.8f, 21.2f)
            }
            "settings", "gear" -> {
                // A single continuous cog contour and a punched-out hub.
                for (i in 0..7) {
                    for (j in 0..3) {
                        val a = Math.toRadians(i * 45.0 + when (j) { 0 -> -15.5; 1 -> -9.0; 2 -> 9.0; else -> 15.5 })
                        val radius = if (j == 1 || j == 2) 10.1f else 8.05f
                        val x = 12f + kotlin.math.cos(a).toFloat() * radius
                        val y = 12f + kotlin.math.sin(a).toFloat() * radius
                        if (i == 0 && j == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                }
                path.close()
                path.addCircle(12f, 12f, 3.34f, Path.Direction.CW)
                p.strokeWidth = 1.68f
                if (filled) p.style = Paint.Style.FILL
                canvas.drawPath(path, p)
            }
            "sliders", "tune" -> {
                for (i in 0..2) {
                    val x = if (i == 1) 15.5f else 8.5f
                    val y = 5f + i * 7f
                    line(2.5f, y, x - 2.3f, y)
                    canvas.drawCircle(x, y, 2.3f, p)
                    line(x + 2.3f, y, 21.5f, y)
                }
            }
            "theme", "palette" -> {
                path.moveTo(13f, 21.4f)
                path.cubicTo(3.3f, 22.6f, -.7f, 11.5f, 5.1f, 5.6f)
                path.cubicTo(12f, -1.7f, 24.1f, 5f, 21.2f, 13.5f)
                path.cubicTo(20f, 16.1f, 13.2f, 12.5f, 15.1f, 17.7f)
                path.quadTo(16f, 21f, 13f, 21.4f)
                canvas.drawPath(path, p)
                p.style = Paint.Style.FILL
                canvas.drawCircle(7f, 12f, 1.47f, p)
                canvas.drawCircle(10.5f, 7.6f, 1.47f, p)
                canvas.drawCircle(16f, 8.3f, 1.47f, p)
            }
            "lyrics" -> {
                path.moveTo(9f, 18f)
                path.lineTo(5.25f, 21.6f)
                path.lineTo(5.25f, 18f)
                path.quadTo(2.3f, 17.7f, 2.3f, 14.7f)
                path.lineTo(2.3f, 6.7f)
                path.quadTo(2.3f, 3.6f, 5.5f, 3.6f)
                path.lineTo(18.5f, 3.6f)
                path.quadTo(21.7f, 3.6f, 21.7f, 6.7f)
                path.lineTo(21.7f, 14.8f)
                path.quadTo(21.7f, 18f, 18.5f, 18f)
                path.close()
                canvas.drawPath(path, p)
                line(6.6f, 8.7f, 17.4f, 8.7f)
                line(6.6f, 13.1f, 13.6f, 13.1f)
            }
            "spectrum" -> {
                p.strokeWidth = 2.36f
                val heights = floatArrayOf(2.85f, 6.4f, 9.1f, 5f, 7.25f)
                for (i in heights.indices) {
                    val x = 3f + i * 4.5f
                    line(x, 12f - heights[i], x, 12f + heights[i])
                }
            }
            "delete" -> {
                shape(4.9f, 6.5f, 6.4f, 21f, 17.6f, 21f, 19.1f, 6.5f)
                line(3f, 6.5f, 21f, 6.5f)
                shape(8.6f, 6.2f, 8.6f, 3f, 15.4f, 3f, 15.4f, 6.2f)
                line(10f, 10.4f, 10.3f, 17f)
                line(14f, 10.4f, 13.7f, 17f)
            }
            "person" -> {
                if (filled) p.style = Paint.Style.FILL
                canvas.drawCircle(12f, 7.2f, 4.2f, p)
                path.moveTo(3.8f, 21f)
                path.cubicTo(4f, 11.8f, 20f, 11.8f, 20.2f, 21f)
                canvas.drawPath(path, p)
            }
            "album" -> {
                if (filled) p.style = Paint.Style.FILL
                path.addRoundRect(2.8f, 2.8f, 21.2f, 21.2f, 3.5f, 3.5f, Path.Direction.CW)
                path.addCircle(12f, 12f, 5.7f, Path.Direction.CW)
                canvas.drawPath(path, p)
                p.style = Paint.Style.FILL
                canvas.drawCircle(12f, 12f, 1.48f, p)
            }
            "check" -> { p.strokeWidth = 2.4f; shape(3.6f, 12.4f, 9.5f, 18.1f, 20.6f, 5.9f) }
            "back", "chevron-left" -> shape(15.8f, 3.7f, 7.5f, 12f, 15.8f, 20.3f)
            "chevron-down" -> shape(3.7f, 8f, 12f, 16.3f, 20.3f, 8f)
            "chevron-right" -> shape(8.3f, 3.7f, 16.6f, 12f, 8.3f, 20.3f)
        }
        drawing.endRecording()
    }
}

internal object CoverLoader {
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    fun load(path: String?, callback: (Bitmap?) -> Unit) {
        if (path.isNullOrBlank()) { callback(null); return }
        cache.get(path)?.let { callback(it); return }
        executor.execute {
            val bitmap = runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                val options = BitmapFactory.Options().apply { inSampleSize = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 480) }
                BitmapFactory.decodeFile(path, options)
            }.getOrNull()
            if (bitmap != null) cache.put(path, bitmap)
            main.post { callback(bitmap) }
        }
    }
}

class CoverView @JvmOverloads constructor(
    context: Context,
    var theme: MusicTheme = MusicTheme.MINIMAL,
    private val cornerRadiusDp: Float? = null,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
    private val sleeve = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val clipping = Path()
    private val sourceRect = Rect()
    private val destinationRect = RectF()
    private var cover: Bitmap? = null
    private var requested: String? = null
    fun setCover(path: String?) {
        if (requested == path && cover?.isRecycled == false) return
        requested = path; cover = null; invalidate()
        CoverLoader.load(path) { bitmap ->
            if (requested == path) {
                cover = bitmap
                updateSourceCrop()
                invalidate()
            }
        }
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val r = cornerRadiusDp?.let { it * resources.displayMetrics.density }
            ?: minOf(w, h) * if (theme == MusicTheme.APPLE_MUSIC) .035f else .13f
        clipping.reset(); clipping.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), r, r, Path.Direction.CW)
        destinationRect.set(0f, 0f, w.toFloat(), h.toFloat())
        if (w > 0 && h > 0) {
            sleeve.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
                blend(theme.panel, theme.accent, .29f), blend(theme.panel, theme.secondary, .09f), Shader.TileMode.CLAMP)
            edge.strokeWidth = maxOf(1f, minOf(w, h) * .0035f)
            edge.color = if (theme.light) 0x26000000 else 0x38FFFFFF
        }
        updateSourceCrop()
    }
    private fun updateSourceCrop() {
        val bitmap = cover ?: return
        if (width == 0 || height == 0) return
        val fit = maxOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
        val cropWidth = (width / fit).toInt().coerceIn(1, bitmap.width)
        val cropHeight = (height / fit).toInt().coerceIn(1, bitmap.height)
        val left = (bitmap.width - cropWidth) / 2; val top = (bitmap.height - cropHeight) / 2
        sourceRect.set(left, top, left + cropWidth, top + cropHeight)
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save(); canvas.clipPath(clipping)
        cover?.takeUnless { it.isRecycled }?.let { bitmap ->
            canvas.drawBitmap(bitmap, sourceRect, destinationRect, paint)
        } ?: run {
            canvas.drawRect(destinationRect, sleeve)
            paint.color = theme.accent; paint.textAlign = Paint.Align.CENTER; paint.textSize = height * .51f
            canvas.drawText("♪", width / 2f, height * .69f, paint)
        }
        canvas.drawPath(clipping, edge)
        canvas.restore()
    }
}

/** Fits a square sleeve into the available player space, including short landscape windows. */
internal class AlbumArtworkView(context: Context, theme: MusicTheme) : FrameLayout(context) {
    val cover = CoverView(context, theme).apply {
        tag = "album_cover"; contentDescription = "当前歌曲专辑封面"
        elevation = 10 * resources.displayMetrics.density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, minOf(view.width, view.height) * .035f)
            }
        }
    }
    init { tag = "album_artwork"; addView(cover, LayoutParams(0, 0, android.view.Gravity.CENTER)) }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec); val h = MeasureSpec.getSize(heightMeasureSpec)
        val margin = (24 * resources.displayMetrics.density).toInt()
        val side = (minOf((w * .88f).toInt(), (h - margin).coerceAtLeast(0)) * .88f).toInt().coerceAtLeast(1)
        cover.layoutParams.width = side; cover.layoutParams.height = side
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** Flat square sleeve. Warm paper has a soft shadow. Aurora adds an icy inset rim. */
internal class FlatArtworkView(context: Context, theme: MusicTheme, scale: Float = 1f) : FrameLayout(context) {
    private val rim = if (theme == MusicTheme.AURORA) Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * scale * 1.2f
        color = 0x69E4F4FF
    } else null
    private val radius = 20f * scale * resources.displayMetrics.density
    val cover = CoverView(context, theme, 20f * scale).apply {
        tag = "flat_artwork"; contentDescription = "当前歌曲专辑封面"
        if (theme == MusicTheme.WARM) {
            elevation = resources.displayMetrics.density * 5f
            outlineSpotShadowColor = 0xFF764525.toInt()
            outlineAmbientShadowColor = 0xFF42271E.toInt()
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
        }
    }
    init {
        clipChildren = false
        // Compatibility tag: existing automation and fullscreen navigation locate the player artwork this way.
        tag = "vinyl_record"; contentDescription = "专辑封面，点击打开全屏歌词"
        addView(cover, LayoutParams(0, 0, android.view.Gravity.CENTER))
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec); val h = MeasureSpec.getSize(heightMeasureSpec)
        val side = minOf((w * .946f).toInt(), (h * .975f).toInt()).coerceAtLeast(1)
        cover.layoutParams.width = side; cover.layoutParams.height = side
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val ink = rim ?: return
        val pad = ink.strokeWidth * 1.6f
        canvas.drawRoundRect(cover.left - pad, cover.top - pad, cover.right + pad, cover.bottom + pad,
            radius + pad, radius + pad, ink)
    }
}
