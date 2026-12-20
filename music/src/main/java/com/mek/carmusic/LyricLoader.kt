package com.mek.carmusic

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/** Artwork and play counts can change many times while one lyric file is still loading. */
internal data class LyricKey(
    val id: Long,
    val identity: String,
    val lyricsUri: String?,
    val modifiedMs: Long,
    val available: Boolean,
    val matchedLyricsAt: Long = 0,
)

internal val Track.lyricKey get() = LyricKey(id, identity, lyricsUri, modifiedMs, available, matchedLyricsAt)

/** Foreground and preload callers share one read. Each screen can cancel just its own subscription. */
internal class LyricLoader(
    private val foreground: Executor,
    private val read: (Track) -> Lyrics,
) {
    private val pending = mutableMapOf<LyricKey, MutableList<CompletableFuture<Lyrics>>>()

    fun request(track: Track): CompletableFuture<Lyrics> = subscribe(track, foreground)

    /** The preloader has its own thread, so it never occupies a foreground worker. */
    fun load(track: Track): Lyrics = subscribe(track, Executor { it.run() }).get()

    private fun subscribe(track: Track, executor: Executor): CompletableFuture<Lyrics> {
        if (!track.available) return CompletableFuture.completedFuture(Lyrics())
        val key = track.lyricKey
        val result = CompletableFuture<Lyrics>()
        synchronized(pending) {
            val existing = pending[key]
            if (existing != null) {
                existing.add(result)
                return result
            }
            pending[key] = mutableListOf(result)
        }
        executor.execute {
            synchronized(pending) {
                if (pending.getValue(key).all { it.isCancelled }) {
                    pending.remove(key)
                    return@execute
                }
            }
            val lyrics = try { read(track) } catch (_: Exception) { Lyrics() }
            val subscribers = synchronized(pending) { pending.remove(key).orEmpty() }
            subscribers.forEach { it.complete(lyrics) }
        }
        return result
    }
}
