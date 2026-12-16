package com.mek.carmusic

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import java.util.concurrent.Executors

/**
 * Downloads the next few online tracks into the shared SimpleCache. Small LRC files have their own
 * serial worker so a long audio download cannot delay lyrics for an imminent track change.
 */
@OptIn(UnstableApi::class)
internal class RemotePreloader(
    private val cache: RemoteMediaCache,
    authHeaders: (String) -> Map<String, String>,
    private val prefetchLyrics: (Track) -> Unit = {},
) {
    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "localmusic-preload").apply { isDaemon = true }
    }
    private val lyricExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "localmusic-lyric-preload").apply { isDaemon = true }
    }
    private val dataSourceFactory = createRemoteCacheDataSourceFactory(cache, authHeaders)
    private var requestedSignature: List<Pair<LyricKey, String>> = emptyList()
    private var activeJob = 0L
    private var currentWriter: CacheWriter? = null
    private var released = false

    fun setTargets(tracks: List<Track>) {
        val copy = tracks.distinctBy { it.contentUri }
        val signature = copy.map { it.lyricKey to it.contentUri }
        synchronized(lock) {
            if (released || signature == requestedSignature) return
            requestedSignature = signature
            val job = ++activeJob
            currentWriter?.cancel()
            currentWriter = null
            if (copy.isEmpty()) return
            executor.execute { runJob(job, copy) }
            lyricExecutor.execute {
                for (track in copy) {
                    if (!isCurrent(job)) break
                    try {
                        prefetchLyrics(track)
                    } catch (_: Exception) {
                        // Best-effort lyric cache warm-up only.
                    }
                }
            }
        }
    }

    fun clear() = setTargets(emptyList())

    fun release() {
        synchronized(lock) {
            if (released) return
            released = true
            activeJob++
            currentWriter?.cancel()
            currentWriter = null
            requestedSignature = emptyList()
        }
        executor.shutdownNow()
        lyricExecutor.shutdownNow()
    }

    private fun isCurrent(job: Long): Boolean = synchronized(lock) { !released && activeJob == job }

    private fun runJob(job: Long, tracks: List<Track>) {
        for (track in tracks) {
            if (!isCurrent(job)) return
            val url = track.contentUri
            if (url.isNotBlank()) {
                try {
                    val audioCache = cache.audioCache
                    val length = ContentMetadata.getContentLength(audioCache.getContentMetadata(url))
                    val fullyCached = length > 0 && audioCache.getCachedBytes(url, 0, length) >= length
                    if (!fullyCached) {
                        val writer = CacheWriter(
                            dataSourceFactory.createDataSource(),
                            DataSpec.Builder().setUri(url).build(),
                            null,
                            null,
                        )
                        synchronized(lock) {
                            if (released || activeJob != job) return
                            currentWriter = writer
                        }
                        try {
                            writer.cache()
                        } catch (_: Exception) {
                            // Cancelled, offline or unauthorized preload must stay silent.
                        } finally {
                            synchronized(lock) { if (currentWriter === writer) currentWriter = null }
                        }
                    }
                } catch (_: Exception) {
                    // Cached metadata/read errors never affect playback.
                }
            }
        }
    }
}
