package com.mek.carmusic

import org.junit.Assert.*
import org.junit.Test

class PerformanceModeTest {
    @Test fun preferencesAndDefault() {
        for (m in PerformanceMode.entries) assertEquals(m, PerformanceMode.fromPersisted(m.name))
        assertEquals(PerformanceMode.AUTO, PerformanceMode.fromPersisted(null))
        assertEquals(PerformanceMode.AUTO, PerformanceMode.fromPersisted("invalid"))
    }

    @Test fun displayAndAnalysisDeadlinesAtCommonRefreshRates() {
        for (display in listOf(60, 90, 120, 144)) for (mode in PerformanceMode.entries) {
            val paint = FrameGate()
            val fft = FrameGate()
            var frames = 0
            var transforms = 0
            repeat(display * 10) { i ->
                val now = 1_000_000_000L + i * 1_000_000_000L / display
                if (paint.accept(now, mode.fps)) {
                    frames++
                    if (fft.accept(now, mode.analysisHz)) transforms++
                }
            }
            assertEquals("$display Hz / $mode", mode.fps * 10, frames)
            assertEquals("analysis $display Hz / $mode", mode.analysisHz * 10, transforms)
        }
    }

    @Test fun missedDeadlinesDoNotCauseAFrameBurst() {
        val gate = FrameGate()
        assertTrue(gate.accept(1L, 30))
        assertTrue(gate.accept(5_000_000_001L, 30))
        assertFalse(gate.accept(5_016_666_667L, 30))
        assertTrue(gate.accept(5_033_333_334L, 30))
    }

    @Test fun adaptiveActivityAndThermalThrottlingRecover() {
        val policy = VisualPolicy()
        fun rate(now: Long) = policy.fps(VisualKind.SPECTRUM, now, true)
        policy.signal(100, true, .02f, 0f, 0f)
        assertEquals(30, rate(100))
        policy.signal(120, true, .2f, .1f, .6f)
        assertEquals(60, rate(140))
        assertEquals(30, rate(1450))
        policy.transition(1500)
        assertEquals(60, rate(1600))
        assertEquals(30, policy.fps(VisualKind.DISC, 1600, true))
        assertEquals(15, policy.fps(VisualKind.SPECTRUM, 1600, false))
        policy.signal(1700, false, 0f, 0f, 0f)
        assertEquals(10, rate(2400))
        policy.signal(2500, true, .3f, 0f, 0f)
        for ((status, fps) in listOf(2 to 30, 3 to 20, 4 to 15, 0 to 60)) {
            policy.thermalStatus = status
            assertEquals(fps, rate(2510))
            assertTrue(policy.analysisHz(2510, true) <= fps)
        }
    }
}
