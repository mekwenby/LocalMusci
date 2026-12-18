package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise Android's actual text shaping and wrapping on a transparent offscreen surface. */
@RunWith(AndroidJUnit4::class)
class LyricLayoutDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @UnstableApi
    @Test fun lyricsLeaveTheSpectrumUnshadedBetweenTheControls() = onMain {
        withSurface { bitmap ->
            val canvas = Canvas(bitmap)
            fun middle() = IntArray(bitmap.width * (bitmap.height / 3)).also {
                bitmap.getPixels(it, 0, bitmap.width, 0, bitmap.height / 4, bitmap.width, bitmap.height / 3)
            }
            for (style in listOf(SpectrumStyle.SABER_LIGHT, SpectrumStyle.TIME_TUNNEL)) {
                val frame = SpectrumFrame().apply {
                    width = bitmap.width.toFloat()
                    height = bitmap.height.toFloat()
                    density = context.resources.displayMetrics.density
                    detail = VisualClock.policy.detail
                    palette = style.fixedPalette
                }
                val renderer = SpectrumRenderers.create(style, context)
                renderer.onSizeChanged(frame)
                renderer.draw(canvas, frame)
                val unshaded = middle()
                // Moving the current line must not drag a shaded band across either scene.
                frame.anchorVisible = true
                frame.anchorCenterY = frame.height * .3f
                frame.anchorTop = frame.height * .25f
                frame.anchorBottom = frame.height * .35f
                renderer.draw(canvas, frame)
                assertArrayEquals("$style anchor", unshaded, middle())

                bitmap.eraseColor(Color.TRANSPARENT)
                val stage = LedStageView(context, style.fixedPalette, 1f, style)
                stage.sizeTo(bitmap)
                stage.lyricAnchorSource = LedStageView.LyricAnchorSource { out ->
                    out[0] = frame.anchorCenterY
                    out[1] = frame.anchorTop
                    out[2] = frame.anchorBottom
                    true
                }
                stage.refreshAnchor()
                stage.draw(canvas)
                assertArrayEquals(style.name, unshaded, middle())
            }
        }
    }

    @Test fun subtitlesLeaveTheGapBetweenWordsTransparent() = onMain {
        withSurface { bitmap ->
            val page = FullscreenLyricsView(context, lyricMode = LyricMode.CINEMA)
            page.setLyrics(Lyrics(listOf(LyricLine(0, "M\u2003M"))), false)
            page.updatePosition(1_000)
            page.sizeTo(bitmap)
            page.draw(Canvas(bitmap))
            val anchor = FloatArray(3)
            assertTrue(page.readActiveLineAnchor(anchor))
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(bitmap.width / 2, anchor[0].toInt()))
        }
    }

    @Test fun optionalBreakDoesNotReplacePresentationOrHideTheFollowingLine() = onMain {
        val page = FullscreenLyricsView(context, MusicTheme.MINIMAL, 1f, LyricMode.DUAL)
        val events = mutableListOf<Boolean>()
        page.onGapChanged = { events.add(it) }
        val frame = Bitmap.createBitmap(640, 380, Bitmap.Config.ARGB_8888)
        try {
            page.setLyrics(Lyrics(listOf(LyricLine(0, "第一句"), LyricLine(5_000, ""), LyricLine(18_000, "继续唱"))), false)
            page.sizeTo(frame)
            page.updatePosition(6_000)
            assertTrue(events.isEmpty())
            page.setAppearance(LyricAppearance(interludes = true, reducedMotion = true))
            page.updatePosition(6_000)
            assertEquals(0f, page.getChildAt(0).alpha)
            page.updatePosition(16_000)
            page.draw(Canvas(frame))
            page.updatePosition(18_000)
            assertEquals(1f, page.getChildAt(0).alpha)
            assertEquals(listOf(true, false), events)
            assertEquals(LyricMode.DUAL, page.presentation)
            assertEquals("继续唱", page.activeLineTextValue)
        } finally {
            frame.recycle()
        }
    }
    private val verse = Lyrics(listOf(
        LyricLine(1_000, "第一缕晨光"),
        LyricLine(4_000, "沿着清晨的河岸走过很长很长的路，等到天空映在每一扇窗里 " +
            "The morning river carries our voices all the way home"),
        LyricLine(9_000, "The last light fades"),
    ))

    @Test fun allModesDrawDuringPlaybackAndPauseAtBothFontLimits() {
        for ((width, height) in listOf(1440 to 1170, 420 to 280)) {
            val blank = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                for (mode in LyricMode.entries) onMain {
                    val page = FullscreenLyricsView(context, MusicTheme.MINIMAL, 1f, mode)
                    page.setAppearance(LyricAppearance())
                    page.setTrackDuration(12_000)
                    page.setLyrics(verse, false)
                    for (percent in listOf(70, 160)) {
                        val label = "$mode ${width}x$height $percent%"
                        page.setFontSizePercent(percent)
                        page.setPlaying(true)
                        page.setEnergy(.54f, .85f)
                        page.updatePosition(6_500)
                        page.sizeTo(result)
                        for (playing in listOf(true, false)) {
                            page.setPlaying(playing)
                            if (!playing) page.updatePosition(6_500)
                            result.eraseColor(Color.TRANSPARENT)
                            page.draw(Canvas(result))
                            assertEquals("$label playing=$playing", mode == LyricMode.SPECTRUM_ONLY,
                                result.sameAs(blank))
                            if (!mode.scrolling && mode != LyricMode.SPECTRUM_ONLY) {
                                assertEquals(label, verse.lines[1].text, page.activeLineTextValue)
                                val anchor = FloatArray(3)
                                assertTrue(label, page.readActiveLineAnchor(anchor))
                                assertTrue("$label invalid active row ${anchor.contentToString()}",
                                    anchor[0] in 0f..height.toFloat() && anchor[1] < anchor[2])
                            }
                        }
                    }
                }
            } finally {
                result.recycle()
                blank.recycle()
            }
        }
    }

    @Test fun bilingualFallbackAndSubtitleOrderFollowTheCurrentLine() = onMain {
        val page = FullscreenLyricsView(context, MusicTheme.MINIMAL, 1f, LyricMode.BILINGUAL)
        val line = LyricLine(1_000, "晚风", translation = "Evening breeze", romanization = "Wǎn fēng")
        val next = LyricLine(5_000, "独自回家")
        page.setLyrics(Lyrics(listOf(line, next)), false)
        page.setTrackDuration(8_000)
        withSurface { bitmap ->
            page.sizeTo(bitmap)
            for (order in TranslationMode.entries) {
                page.setAppearance(LyricAppearance(translationMode = order))
                page.updatePosition(2_000)
                page.draw(Canvas(bitmap))
                val expected = when (order) {
                    TranslationMode.ORIGINAL_FIRST -> listOf(line.text, line.translation)
                    TranslationMode.TRANSLATION_FIRST -> listOf(line.translation, line.text)
                    TranslationMode.ORIGINAL_ONLY -> listOf(line.text)
                    TranslationMode.ROMANIZED -> listOf(line.text, line.romanization, line.translation)
                }
                assertEquals(order.name, expected, page.visibleLyricLines)
                page.updatePosition(6_000)
                page.draw(Canvas(bitmap))
                assertEquals(order.name, listOf(next.text), page.visibleLyricLines)
            }
        }
    }

    @Test fun tappingTheMeasuredActiveRowSeeksToItsStartEvenWhilePaused() = onMain {
        withSurface { bitmap ->
            for (mode in listOf(LyricMode.DUAL, LyricMode.WORD, LyricMode.CINEMA, LyricMode.WAVE)) {
                var target = -1L
                val page = FullscreenLyricsView(context, MusicTheme.MINIMAL, 1f, mode) { target = it }
                page.setLyrics(verse, false)
                page.setTrackDuration(12_000)
                page.updatePosition(6_500)
                page.sizeTo(bitmap)
                page.draw(Canvas(bitmap))
                val anchor = FloatArray(3)
                assertTrue(mode.name, page.readActiveLineAnchor(anchor))
                val now = SystemClock.uptimeMillis()
                for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now, action, bitmap.width * .5f, anchor[0], 0)
                    try {
                        page.dispatchTouchEvent(event)
                    } finally {
                        event.recycle()
                    }
                }
                assertEquals(mode.name, verse.lines[1].timeMs, target)
            }
        }
    }

    @Test fun everyLyricFontLoadsAndMeasuresMixedScriptText() = onMain {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f }
        for (font in LyricFont.entries) {
            paint.typeface = font.load(context)
            assertTrue(font.name, paint.measureText("晨光 Music") > 0f)
        }
    }

    @Test fun wordEffectsFollowMeasuredAndEstimatedTimesAndFreezeOnPause() = onMain {
        val timed = LyricLine(1_000, "沿途", words = listOf(
            LyricWord(0, 1, 1_000, 4_000), LyricWord(1, 2, 4_000, 5_000),
        ))
        val page = FullscreenLyricsView(context, MusicTheme.MINIMAL, 1f, LyricMode.WORD)
        page.setTrackDuration(5_000)
        withSurface { first ->
            withSurface { second ->
                fun drawAt(ms: Long, bitmap: Bitmap) {
                    page.updatePosition(ms)
                    bitmap.eraseColor(Color.TRANSPARENT)
                    page.draw(Canvas(bitmap))
                }
                for (line in listOf(timed, timed.copy(words = emptyList()))) {
                    page.setLyrics(Lyrics(listOf(line)), false)
                    page.sizeTo(first)
                    for (effect in WordEffect.entries) {
                        page.setAppearance(LyricAppearance(wordEffect = effect))
                        drawAt(1_500, first)
                        drawAt(4_500, second)
                        assertFalse(effect.name, first.sameAs(second))
                        drawAt(1_500, second)
                        assertTrue("Paused seek changed $effect", first.sameAs(second))
                    }
                }
            }
        }
    }

    private fun View.sizeTo(bitmap: Bitmap) {
        measure(
            View.MeasureSpec.makeMeasureSpec(bitmap.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(bitmap.height, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, bitmap.width, bitmap.height)
    }

    private fun withSurface(test: (Bitmap) -> Unit) {
        val bitmap = Bitmap.createBitmap(840, 540, Bitmap.Config.ARGB_8888)
        try {
            test(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun onMain(test: () -> Unit) {
        var failure: Throwable? = null
        instrumentation.runOnMainSync { failure = runCatching(test).exceptionOrNull() }
        failure?.let { throw it }
    }
}
