package com.mek.carmusic

/** Counts audible playback once per selection or automatic/repeat cycle, not per resume. */
class PlaybackCountTracker {
    private var activeTrackId: Long? = null
    private var counted = false

    /** Call before changing playback so callbacks from the prior item cannot consume this cycle. */
    fun begin(trackId: Long?, forceNewCycle: Boolean = true) {
        val validId = trackId?.takeIf { it > 0 }
        if (!forceNewCycle && activeTrackId == validId) return
        activeTrackId = validId
        counted = false
    }

    /** Buffering, errors, pauses, seeks and audio-focus recovery do not open another cycle. */
    fun onPlaying(trackId: Long?, isPlaying: Boolean): Long? {
        if (!isPlaying || counted || activeTrackId == null || trackId != activeTrackId) return null
        counted = true
        return activeTrackId
    }
}
