package com.mek.carmusic

/** One persisted setting for the player's visual effects. Audio output is never rate limited. */
enum class PerformanceMode(
    val label: String, val summary: String, val fps: Int, val analysisHz: Int, val detail: Int,
) {
    EFFICIENT("极致省电", "20 帧 · 精简光效", 20, 15, 0),
    ECO("节能模式", "30 帧 · 减少粒子", 30, 20, 1),
    AUTO("智能均衡", "30–60 帧 · 动态调节", 60, 30, 2),
    SMOOTH("极致流畅", "60 帧 · 完整光效", 60, 30, 2);

    companion object {
        const val KEY = "performance_mode"
        fun fromPersisted(name: String?) = entries.firstOrNull { it.name == name } ?: AUTO
    }
}

internal enum class VisualKind { SPECTRUM, DISC, LYRICS }

/** Deadlines follow the ideal clock instead of accumulating display rounding error on e.g. 90 Hz. */
internal class FrameGate {
    private var interval = 0L
    private var last = 0L
    var due = 0L
        private set

    fun reset() {
        last = 0L
        due = 0L
        interval = 0L
    }

    fun accept(now: Long, fps: Int): Boolean {
        val period = 1_000_000_000L / fps
        if (period != interval) {
            interval = period
            if (due != 0L) due = last + period
        }
        // Permit sub-millisecond jitter at 59.94/60 Hz. Never replay missed frames after a stall.
        if (now + 500_000L < due) return false
        due = if (due == 0L || now - due >= period) now + period else due + period
        last = now
        return true
    }
}

internal class VisualPolicy {
    var mode = PerformanceMode.AUTO
    var thermalStatus = 0
    private var activeUntil = 0L
    private var quietSince = -1L
    private var hasAudio = false

    fun resetSignal() {
        quietSince = -1L
        activeUntil = 0
        hasAudio = false
    }

    fun signal(nowMs: Long, fresh: Boolean, level: Float, flux: Float, pulse: Float) {
        hasAudio = fresh && level > .0005f
        if (hasAudio) {
            quietSince = -1L
            if (pulse > .4f || flux > .038f || level > .24f) activeUntil = nowMs + 1250
        } else if (quietSince < 0L) quietSince = nowMs
    }

    fun transition(nowMs: Long) { activeUntil = maxOf(activeUntil, nowMs + 480L) }

    // Values correspond to PowerManager's public THERMAL_STATUS_* levels (API 29+).
    private val thermalCap get() = when {
        thermalStatus >= 4 -> 15
        thermalStatus >= 3 -> 20
        thermalStatus >= 2 -> 30
        else -> 60
    }
    val detail get() = minOf(mode.detail, when {
        thermalCap <= 20 -> 0
        thermalCap <= 30 -> 1
        else -> 2
    })

    fun fps(kind: VisualKind, nowMs: Long, focused: Boolean): Int {
        val target = when {
            kind == VisualKind.DISC -> 30
            kind == VisualKind.SPECTRUM && !hasAudio && quietSince >= 0 && nowMs - quietSince >= 600 -> 10
            mode == PerformanceMode.AUTO && nowMs >= activeUntil -> 30
            else -> 60
        }
        return minOf(target, mode.fps, thermalCap).coerceAtMost(if (focused) 60 else 15)
    }

    fun analysisHz(nowMs: Long, focused: Boolean): Int =
        minOf(mode.analysisHz, fps(VisualKind.SPECTRUM, nowMs, focused))
}
