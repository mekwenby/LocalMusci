package com.mek.carmusic

/** Commands are private to our own controller; system controllers use ordinary media commands. */
internal object PlaybackProtocol {
    const val PLAY_QUEUE = "com.mek.carmusic.PLAY_QUEUE"
    const val TOGGLE = "com.mek.carmusic.TOGGLE"
    const val PREVIOUS = "com.mek.carmusic.PREVIOUS"
    const val NEXT = "com.mek.carmusic.NEXT"
    const val SEEK = "com.mek.carmusic.SEEK"
    const val MODE = "com.mek.carmusic.MODE"
    const val JUMP = "com.mek.carmusic.JUMP"
    const val IDS = "ids"
    const val INDEX = "index"
    const val POSITION = "position"
    const val MODE_VALUE = "mode"
    const val ERROR = "playback_error"
    val actions = listOf(PLAY_QUEUE, TOGGLE, PREVIOUS, NEXT, SEEK, MODE, JUMP)
}

/** Preserve the selected song, rather than its numerical index, when stale IDs disappear. */
internal object PlaybackQueueLogic {
    fun restore(saved: SavedQueue, exists: (Long) -> Boolean): SavedQueue {
        if (saved.trackIds.isEmpty()) return saved.copy(index = 0, positionMs = 0)
        val originalIndex = saved.index.coerceIn(0, saved.trackIds.lastIndex)
        val surviving = saved.trackIds.withIndex().filter { exists(it.value) }
        if (surviving.isEmpty()) return saved.copy(trackIds = emptyList(), index = 0, positionMs = 0)
        val sameSong = surviving.indexOfFirst { it.index == originalIndex }
        val newIndex = if (sameSong >= 0) sameSong else {
            surviving.indexOfFirst { it.index >= originalIndex }.takeIf { it >= 0 } ?: surviving.lastIndex
        }
        return saved.copy(
            trackIds = surviving.map { it.value },
            index = newIndex,
            positionMs = if (sameSong >= 0) saved.positionMs.coerceAtLeast(0) else 0,
        )
    }

    fun boundPosition(requestedMs: Long, durationMs: Long): Long =
        if (durationMs > 0) requestedMs.coerceIn(0, durationMs) else requestedMs.coerceAtLeast(0)

    fun sequentialNeighbour(index: Int, count: Int, forward: Boolean): Int =
        if (count <= 0) -1 else Math.floorMod(index + if (forward) 1 else -1, count)

    /**
     * Indices that will follow [currentIndex], in playback order, for preloading.
     * Sequential/repeat-one stop at the end of the queue; shuffle follows the current shuffle
     * order and wraps once (shuffle mode uses repeat-all) while avoiding duplicates.
     */
    fun upcomingIndices(
        currentIndex: Int,
        count: Int,
        mode: PlayMode,
        ahead: Int,
        shuffleNext: (Int) -> Int? = { null },
        shuffleFirst: Int? = null,
    ): List<Int> {
        if (count <= 1 || currentIndex !in 0 until count || ahead <= 0) return emptyList()
        val result = ArrayList<Int>(ahead)
        val seen = HashSet<Int>().apply { add(currentIndex) }
        var cursor = currentIndex
        var steps = 0
        while (result.size < ahead && steps < count + ahead) {
            steps++
            val next = when (mode) {
                PlayMode.SEQUENTIAL, PlayMode.REPEAT_ONE ->
                    if (cursor + 1 < count) cursor + 1 else break
                PlayMode.SHUFFLE -> {
                    val candidate = shuffleNext(cursor)
                    if (candidate != null && candidate in 0 until count) candidate
                    else shuffleFirst?.takeIf { it in 0 until count } ?: break
                }
            }
            if (!seen.add(next)) break
            result.add(next)
            cursor = next
        }
        return result
    }

    /** True when auto-advance wrapped from the last song of a shuffled cycle back to its first. */
    fun completedShuffleCycle(oldIndex: Int, newIndex: Int, count: Int,
        firstIndex: Int, lastIndex: Int): Boolean =
        count > 1 && oldIndex == lastIndex && newIndex == firstIndex
}
