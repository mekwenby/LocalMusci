package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RenderNode
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class NeonTrailsDeviceTest {
    private val frame = SpectrumFrame().apply {
        width = 1440f
        height = 648f
        density = 1.5f
        displayBands = FloatArray(48)
        playing = true
        hasSignal = true
    }

    private fun drive(i: Int) {
        frame.animMs = i * 1000L / 60
        frame.audioPulse = if (i % 24 == 0) .9f else .05f
        frame.bass = .45f + .32f * sin(i * .17f)
        for (j in frame.displayBands.indices) frame.displayBands[j] = .47f + .35f * sin(j * .43f + i * .12f)
    }

    @Test fun coloursReactToAudioAndHandleDetailAndSizeChanges() {
        val images = mutableListOf<Bitmap>()
        for (color in TrailColor.entries) {
            val artwork = NeonTrailsArtwork(color)
            fun render(w: Int, h: Int): Bitmap {
                artwork.resize(w, h)
                return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                    artwork.draw(Canvas(it), frame, null, .4f)
                }
            }
            drive(42)
            frame.detail = 2
            frame.playing = false
            val idle = render(600, 270)
            frame.playing = true
            val live = render(600, 270)
            assertFalse(live.sameAs(idle))
            assertTrue(images.none { live.sameAs(it) })
            images.add(live)
            for (detail in intArrayOf(0, 1, 2)) {
                frame.detail = detail
                drive(48)
                render(600, 270)
                artwork.changeTrack()
                render(240, 120)
            }
            frame.hasSignal = false
            val silent = render(600, 270)
            frame.displayBands.fill(1f)
            assertTrue(silent.sameAs(render(600, 270)))
            frame.hasSignal = true
        }
    }

    /** Opt-in per-draw hardware command recording test with identical inputs at all tiers. */
    @Test fun recordTrails() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("trailsBench") == "true")
        val node = RenderNode("trails").apply { setPosition(0, 0, 1440, 648) }
        val stages = TrailColor.entries.map { NeonTrailsArtwork(it).apply { resize(1440, 648) } }
        val times = LongArray(180)
        for (detail in 2 downTo 0) {
            frame.detail = detail
            repeat(3) { round ->
                for (stage in stages) {
                    stage.changeTrack()
                    repeat(60 + times.size) { i ->
                        drive(i)
                        val start = System.nanoTime()
                        val canvas = node.beginRecording()
                        stage.draw(canvas, frame, null, .4f)
                        node.endRecording()
                        if (i >= 60) times[i - 60] = System.nanoTime() - start
                    }
                    times.sort()
                    val line = "TRAILS,$detail,$round,${stage.color},${times[89]},${times[170]}"
                    InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "\n$line\n") })
                }
            }
        }
        node.discardDisplayList()
    }
}
