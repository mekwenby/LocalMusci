package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A spatial figure eight with three independently wound bundles of optical fibres. */
internal class NeonTrailsArtwork(val color: TrailColor) : FutureArtwork {
    private companion object {
        const val N = 144
        const val MAX_STEPS = N / 2
        const val PITCH = .48f
        const val FOCAL = 1.62f
        const val TAU = 6.2831855f
    }

    // Local orthonormal frame along the spine. Dimensions are in units of viewport width.
    private class Section {
        var x = 0f
        var y = 0f
        var z = 0f
        var nx = 0f
        var ny = 0f
        var bx = 0f
        var by = 0f
        var bz = 0f
        var radius = 0f
        var twist = 0f
        var ca = 0f
        var sa = 0f
        var width = 0f
        var radial = 0f
        var axisY = 0f
    }

    private val spine = Array(N + 1) { Section() }
    private val tones = when (color) {
        TrailColor.GREEN -> intArrayOf(0xFF238AFF.toInt(), 0xFF00FFBF.toInt(), 0xFF15FF4C.toInt(), 0xFFA1FF04.toInt())
        TrailColor.BLUE -> intArrayOf(0xFF6946FF.toInt(), 0xFF0077FF.toInt(), 0xFF00BDFF.toInt(), 0xFF3CFFFF.toInt())
        TrailColor.PURPLE -> intArrayOf(0xFF4A66FF.toInt(), 0xFF894AFF.toInt(), 0xFFE139FF.toInt(), 0xFFFF73C6.toInt())
        TrailColor.RED -> intArrayOf(0xFFF01182.toInt(), 0xFFFF1539.toInt(), 0xFFFF3E15.toInt(), 0xFFFF9F48.toInt())
        TrailColor.ORANGE -> intArrayOf(0xFFFF2950.toInt(), 0xFFFF5916.toInt(), 0xFFFF9703.toInt(), 0xFFFFE95C.toInt())
        TrailColor.RAINBOW -> intArrayOf(0xFF318AFF.toInt(), 0xFF00FFDD.toInt(), 0xFFA8FF00.toInt(),
            0xFFFFB617.toInt(), 0xFFFF315D.toInt(), 0xFFD43BFF.toInt(), 0xFF6053FF.toInt())
    }
    private val fibres = Array(3) { shell(it) }
    private val glow = Array(tones.size) { glowPaint(tones[it]) }
    private val white = glowPaint(Color.WHITE)
    private val background = Paint()
    private val strand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        blendMode = BlendMode.PLUS
    }
    private val glass = Paint(Paint.FILTER_BITMAP_FLAG).apply { blendMode = BlendMode.PLUS }
    private val path = Path()
    private val vertices = FloatArray((MAX_STEPS + 1) * 6)
    private val mirror = FloatArray((MAX_STEPS / 2 + 1) * 6)
    private val sparks = FloatArray(56 * 2)
    private val flashes = LongArray(3) { -2_000L }
    private val strengths = FloatArray(3)
    private var head = 0
    private var lastPulse = 0f
    private var w = 0f
    private var h = 0f
    private var unit = 1f
    private var bass = 0f
    private var mid = 0f
    private var high = 0f
    private var hit = 0f

    init {
        // Projected cubic control points and depth. Both lobes come to a waist at (.30, .57).
        val bezier = floatArrayOf(
            .300f, .570f, .000f,
            .428f, .506f, -.05f, .551f, .172f, -.103f, .732f, .172f, -.068f,
            .962f, .172f, -.025f, .957f, .535f, .035f, .750f, .642f, .060f,
            .530f, .758f, .073f, .433f, .531f, .046f, .300f, .570f, .026f,
            .210f, .523f, .003f, .128f, .310f, -.042f, .087f, .482f, -.024f,
            .047f, .649f, .002f, .122f, .742f, .037f, .213f, .656f, .028f,
            .257f, .615f, .022f, .27f, .586f, .012f, .300f, .570f, .000f,
        )
        for (i in 0..N) {
            val steps = if (i < 96) 32 else 16
            val segment = if (i < 96) i / 32 else min(5, 3 + (i - 96) / 16)
            val t = if (i == N) 1f else (i % steps).toFloat() / steps
            val u = 1f - t
            fun cubic(offset: Int): Float {
                val k = segment * 9 + offset
                return u * u * u * bezier[k] + 3 * u * u * t * bezier[k + 3] +
                    3 * u * t * t * bezier[k + 6] + t * t * t * bezier[k + 9]
            }
            val s = spine[i]
            s.z = cubic(2)
            s.x = (cubic(0) - .5f) * (1f - s.z / FOCAL)
            s.y = (cubic(1) - .57f) * PITCH * (1f - s.z / FOCAL)
            val local = if (i < 96) i / 96f else (i - 96) / 48f
            val spread = sin(local * TAU * .5f).coerceAtLeast(0f)
            s.radius = .0007f + spread * (if (i < 96) .049f else .025f)
            // Lean outwards at the crest and fold the front ribbon under the other two.
            s.twist = TAU * (i / 82f + .053f * sin(i * .104f)) - .39f
        }
        for (i in 0..N) {
            val a = spine[if (i == 0) N - 1 else i - 1]
            val b = spine[if (i == N) 1 else i + 1]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val dz = b.z - a.z
            val flat = sqrt(dx * dx + dy * dy).coerceAtLeast(.0001f)
            val length = sqrt(flat * flat + dz * dz)
            val s = spine[i]
            s.nx = -dy / flat
            s.ny = dx / flat
            s.bx = -s.ny * dz / length
            s.by = s.nx * dz / length
            s.bz = flat / length
        }
    }

    /** A reusable cross-section of glass, individual internal filaments and a hot caustic. */
    private fun shell(layer: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val gradient = if (color == TrailColor.RAINBOW) {
            IntArray(tones.size + 1) { tones[(it + layer * 2) % tones.size] }
        } else when (layer) {
            0 -> intArrayOf(tones[1], tones[1], tones[0], tones[0], tones[1], tones[0], tones[1])
            1 -> intArrayOf(tones[1], tones[1], tones[2], tones[1], tones[2], tones[3], tones[1])
            else -> intArrayOf(tones[1], tones[1], tones[3], tones[3], tones[2], tones[3], tones[1])
        }
        val ink = Paint().apply {
            shader = LinearGradient(0f, 0f, 256f, 0f, gradient, null, Shader.TileMode.CLAMP)
        }
        for (y in 0..127) {
            val d = abs(y - 63.5f) / 64f
            val haze = 94f * exp(-d * 2.1f)
            val light = 152f * exp(-d * 8f) + 78f * exp(-d * 39f)
            val strand = if (y % 5 == 2 || y == 77 || y == 54) 106f * (1f - d) else 0f
            ink.alpha = ((haze + light + strand) * (1f - d * d)).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, y.toFloat(), 256f, y + 1f, ink)
        }
        // Bake crossing filaments into the optical material once, not into the projected scene.
        val filament = Path()
        ink.style = Paint.Style.STROKE
        ink.isAntiAlias = true
        ink.blendMode = BlendMode.PLUS
        for (i in 0 until 32) {
            filament.rewind()
            val drift = (i * 29 % 83) - 41f
            for (x in 0..256 step 4) {
                val y = 64f + drift * (.56f + .34f * sin(x * .042f + i * .3f)) +
                    11f * sin(x * .074f + i * 3.842f + layer)
                if (x == 0) filament.moveTo(0f, y) else filament.lineTo(x.toFloat(), y)
            }
            ink.strokeWidth = if (i % 6 == 0) 1.5f else .76f
            ink.alpha = 65 + i % 5 * 18
            canvas.drawPath(filament, ink)
        }
        return bitmap
    }

    private fun glowPaint(color: Int) = Paint().apply {
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(color, withAlpha(color, 78), withAlpha(color, 0)),
            floatArrayOf(0f, .34f, 1f), Shader.TileMode.CLAMP)
        blendMode = BlendMode.PLUS
    }

    override fun resize(w: Int, h: Int) {
        this.w = w.toFloat()
        this.h = h.toFloat()
        if (w <= 0 || h <= 0) return
        unit = max(.52f, min(this.w / 988f, this.h / 445f))
        background.shader = LinearGradient(0f, 0f, 0f, this.h,
            intArrayOf(0, 0xB9000000.toInt(), 0xE5000000.toInt(), 0xAD000000.toInt(), 0),
            floatArrayOf(0f, .17f, .54f, .72f, 1f), Shader.TileMode.CLAMP)
    }

    override fun changeTrack() {
        flashes.fill(-2_000L)
        lastPulse = 0f
        head = 0
    }

    override fun draw(canvas: Canvas, frame: SpectrumFrame, cover: Bitmap?, progress: Float) {
        if (w <= 0f || h <= 0f) return
        val detail = if (w < 410f) 0 else frame.detail
        // All three subdivisions hit the waist at sample 96 and close at 144.
        val stride = when (detail) { 0 -> 4; 1 -> 3; else -> 2 }
        val live = frame.playing && frame.hasSignal
        val time = frame.animMs
        val phase = time * .001f
        bass = if (live) frame.bass.safe() else 0f
        hit = if (live) frame.audioPulse.safe() else 0f
        mid = 0f
        high = 0f
        val bands = frame.displayBands
        if (live) {
            for (i in bands.indices) {
                val value = bands[i].safe()
                when {
                    i < bands.size / 6 -> bass = max(bass, value)
                    i < bands.size * 2 / 3 -> mid = max(mid, value)
                    else -> high = max(high, value)
                }
            }
            val last = flashes[(head + 2) % 3]
            if (hit > .26f && hit - lastPulse > .06f && time - last > 165L) {
                flashes[head] = time
                strengths[head] = hit
                head = (head + 1) % 3
            }
        }
        lastPulse = hit
        val twistOffset = .48f * sin(phase * .57f)
        val twistRange = .26f + mid * .54f
        val widthScale = .93f + .22f * bass + .12f * hit
        val axisScale = .98f + .046f * bass
        for (i in 0..N step stride) {
            val s = spine[i]
            val band = if (live && bands.isNotEmpty()) bands[min(i, N - i) * bands.lastIndex / (N / 2)].safe() else 0f
            val twist = s.twist + twistOffset + twistRange * sin(i * .094f - phase * 1.37f) + .14f * band
            s.ca = cos(twist)
            s.sa = sin(twist)
            s.width = s.radius * (widthScale + .08f * band)
            s.radial = s.width * (.92f + .12f * sin(i * .17f + phase * 1.21f))
            s.axisY = s.y * axisScale + s.radius * .12f * sin(i * .074f - phase * .86f)
        }
        canvas.drawRect(0f, 0f, w, h, background)
        drawFloor(canvas, phase, detail)
        drawTails(canvas, phase, detail)
        for (layer in 0..2) {
            drawBundle(canvas, layer, stride, detail, phase, if (live) time else -1L)
        }
        val x = w * .3f
        val y = h * .57f
        glow(canvas, glow[1], x, y, w * .119f, h * .081f, 119f + 87f * hit)
        glow(canvas, white, x, y, w * (.042f + .056f * hit), unit * 2.3f, 230f)
        glow(canvas, white, x, y, unit * 6.7f, unit * 6.7f, 219f)
    }

    private fun drawBundle(canvas: Canvas, layer: Int, stride: Int, detail: Int, t: Float, time: Long) {
        val steps = N / stride
        val row = (steps + 1) * 2
        val angle = layer * TAU / 3f + .30f * sin(t * .83f + layer * 1.3f)
        val ca = cos(angle)
        val sa = sin(angle)
        val root = tones[if (layer == 2) 3 else layer]
        val brightness = .84f + .16f * cos(.76f * t + layer * 2f)
        path.rewind()
        for (i in 0..steps) {
            val s = spine[i * stride]
            // Winding in the normal/binormal plane changes depth and apparent thickness.
            val normal = s.ca * ca - s.sa * sa
            val depth = s.sa * ca + s.ca * sa
            val radial = s.radial
            val z = s.z + radial * s.bz * depth
            val perspective = FOCAL / (FOCAL - z)
            val x = (.5f + (s.x + radial * (normal * s.nx + depth * s.bx)) * perspective) * w
            val y = (.57f + (s.axisY + radial * (normal * s.ny + depth * s.by)) * perspective / PITCH) * h
            val spread = (.008f + s.width * (1.54f + .63f * abs(depth))) * perspective
            val edgeX = w * s.nx * spread
            val edgeY = h * s.ny * spread / PITCH
            val j = i * 2
            vertices[j] = x - edgeX
            vertices[j + 1] = y - edgeY
            vertices[j + row] = x
            vertices[j + row + 1] = y
            vertices[j + row * 2] = x + edgeX
            vertices[j + row * 2 + 1] = y + edgeY
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (detail > 0) {
            // The dim reflection only needs alternate sections. Share the ripple across its width.
            val reflectedSteps = steps / 2
            val reflectedRow = (reflectedSteps + 1) * 2
            for (column in 0..reflectedSteps) {
                val source = column * 4
                val ripple = .03f * sin(vertices[row + source] * (41f / w) + t)
                for (edge in 0..2) {
                    val i = source + edge * row
                    val dest = column * 2 + edge * reflectedRow
                    val x = vertices[i] / w
                    val water = .692f + .058f * x
                    val depth = water - vertices[i + 1] / h
                    mirror[dest] = w * (x + depth * (.52f * (x - .28f) + ripple))
                    mirror[dest + 1] = h * (water + depth * 1.17f)
                }
            }
            val state = canvas.save()
            canvas.clipRect(0f, .697f * h, w, .97f * h)
            glass.alpha = (59f + 14f * high + 20f * hit).toInt()
            canvas.drawBitmapMesh(fibres[layer], reflectedSteps, 2, mirror, 0, null, 0, glass)
            canvas.restoreToCount(state)
        }
        glass.alpha = (if (layer == 0) 168f else 229f + 24f * high).toInt()
        canvas.drawBitmapMesh(fibres[layer], steps, 2, vertices, 0, null, 0, glass)
        strand.color = withAlpha(root, (82f * brightness).toInt())
        strand.strokeWidth = unit * (11.4f + 3.1f * bass)
        if (detail > 0) canvas.drawPath(path, strand)
        strand.color = withAlpha(Color.WHITE, ((if (layer == 0) 116f else 190f) * brightness + 43f * hit).toInt())
        strand.strokeWidth = unit * (2.18f + .81f * high + .44f * hit)
        canvas.drawPath(path, strand)
        // The texture already carries 32 filaments. Only the outer highlights need
        // independent parallax on top of the moving mesh.
        val lines = when (detail) { 0 -> 0; 1 -> 1; else -> 2 }
        for (fiber in 0 until lines) {
            val shift = if (fiber == 0) .37f else -.69f
            val a = angle + shift * (1.1f + mid * .32f)
            val xa = cos(a)
            val ya = sin(a)
            val lane = 1f + .28f * sin(4.3f * fiber + layer * 2f)
            path.rewind()
            for (i in 0..steps) {
                val s = spine[i * stride]
                val normal = s.ca * xa - s.sa * ya
                val depth = s.sa * xa + s.ca * ya
                val r = s.width * lane
                val perspective = FOCAL / (FOCAL - s.z - r * depth * s.bz)
                val x = (.5f + (s.x + r * (normal * s.nx + depth * s.bx)) * perspective) * w
                val y = (.57f + (s.axisY + r * (normal * s.ny + depth * s.by)) * perspective / PITCH) * h
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            strand.color = withAlpha(root, (155f - 22f * fiber + 38f * high).toInt())
            strand.strokeWidth = unit * (if (fiber == 0) 1.85f else 1.12f)
            canvas.drawPath(path, strand)
        }
        // White pinpricks travel along the projected centre of each bundle.
        val count = if (detail == 0) 8 else if (detail == 1) 20 else 40
        var n = 0
        for (i in 0 until count) {
            val at = ((i * .618034f + t * (.084f + .013f * (i % 5)) + layer * .25f) % 1f) * steps
            val base = at.toInt().coerceIn(0, steps - 1)
            val a = row + base * 2
            val f = at - base
            sparks[n++] = vertices[a] * (1f - f) + vertices[a + 2] * f
            sparks[n++] = vertices[a + 1] * (1f - f) + vertices[a + 3] * f
        }
        strand.color = withAlpha(Color.WHITE, (70f + high * 167f).toInt())
        strand.strokeWidth = unit * (1.74f + 1.8f * high)
        canvas.drawPoints(sparks, 0, n, strand)
        if (time < 0L) return
        for (i in flashes.indices) {
            val progress = (time - flashes[i]) / (940f + layer * 130f)
            if (progress !in 0f..1f) continue
            val at = progress * steps
            val base = at.toInt().coerceIn(0, steps - 1)
            val a = row + base * 2
            val f = at - base
            val x = vertices[a] * (1f - f) + vertices[a + 2] * f
            val y = vertices[a + 1] * (1f - f) + vertices[a + 3] * f
            val power = strengths[i] * sin(progress * 3.1415927f)
            val radius = unit * (14f + 30f * power)
            glow(canvas, glow[if (layer == 2) 3 else layer], x, y, radius, radius, power * 214f)
            glow(canvas, white, x, y, radius * .40f, radius * .33f, power * 210f)
        }
    }

    private fun drawFloor(canvas: Canvas, t: Float, detail: Int) {
        val n = when (detail) { 0 -> 4; 1 -> 5; else -> 8 }
        for (i in 0 until n) {
            val x = ((i * .618034f + .133f) % 1f + .018f * sin(t + i * 2f)) * w
            val y = h * (.714f + x / w * .068f + .017f * sin(t * .64f + i * 2.6f))
            val tint = glow[when (i % 4) { 0 -> 3; 1 -> 0; 2 -> 2; else -> 1 }]
            val light = (42f + 28f * bass + 15f * hit) * (.73f + .27f * sin(i * 1.9f + t * .66f))
            glow(canvas, tint, x, y, w * .191f, h * .103f, light)
            if (detail > 0) glow(canvas, tint, x, y - .018f * h, w * .094f, unit * 2.9f, light * .89f)
        }
    }

    private fun drawTails(canvas: Canvas, phase: Float, detail: Int) {
        val count = if (detail == 0) 3 else if (detail == 1) 6 else 8
        for (side in 0..1) {
            val saved = canvas.save()
            if (side == 1) canvas.scale(-1f, 1f, w * .5f, 0f)
            val endX = if (side == 0) .159f else .388f
            for (i in 0 until count) {
                val tone = i % tones.size
                val p = i.toFloat() / count
                val y = (.452f + p * .198f + .045f * sin(phase * .95f + i * 2.41f)) * h
                val endY = (.61f + .068f * p) * h
                path.rewind()
                path.moveTo(-.02f * w, y)
                path.cubicTo(.04f * w, y + h * .019f, w * endX * .38f, endY + h * .05f, w * endX, endY)
                strand.color = withAlpha(tones[tone], if (i == 0 || i == 5) 109 else 48)
                strand.strokeWidth = unit * (if (i == 0 || i == 5) 1.87f else .71f)
                canvas.drawPath(path, strand)
                if (i % 4 == 0) {
                    strand.strokeWidth = unit * (8f + 6f * bass)
                    strand.alpha = 22
                    canvas.drawPath(path, strand)
                }
            }
            canvas.restoreToCount(saved)
        }
    }

    private fun glow(canvas: Canvas, paint: Paint, x: Float, y: Float, rx: Float, ry: Float, strength: Float) {
        val state = canvas.save()
        canvas.translate(x, y)
        canvas.scale(rx, ry)
        paint.alpha = strength.toInt().coerceIn(0, 255)
        canvas.drawRect(-1f, -1f, 1f, 1f, paint)
        canvas.restoreToCount(state)
    }

    private fun Float.safe() = if (isFinite()) coerceIn(0f, 1f) else 0f
}
