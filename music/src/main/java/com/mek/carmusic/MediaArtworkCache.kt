package com.mek.carmusic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Decodes only requested current-track covers off the player thread; metadata stays bounded. */
internal class MediaArtworkCache(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    // At most eight thumbnails, each at most 128 KiB; an empty array remembers invalid artwork.
    private val cache = LruCache<String, ByteArray>(8)
    private val pending = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var closed = false

    fun cachedData(track: Track): ByteArray? = MusicArtworkProvider.coverFile(app, track)?.let { file ->
        cache.get(key(file))?.takeIf { it.isNotEmpty() }
    }

    fun load(track: Track, ready: () -> Unit) {
        if (closed) return
        val file = MusicArtworkProvider.coverFile(app, track) ?: return
        val cacheKey = key(file)
        if (cache.get(cacheKey) != null || !pending.add(cacheKey)) return
        worker.execute {
            val data = try { thumbnail(file) } catch (_: Exception) { null }
            if (!closed) cache.put(cacheKey, data ?: byteArrayOf())
            pending.remove(cacheKey)
            if (!closed && data != null) main.post { if (!closed) ready() }
        }
    }

    fun close() {
        closed = true
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        pending.clear()
        cache.evictAll()
    }

    private fun key(file: File): String = "${file.absolutePath}:${file.length()}:${file.lastModified()}"

    private fun thumbnail(file: File): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || maxOf(bounds.outWidth, bounds.outHeight) > 8192) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 384) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        try {
            for (quality in intArrayOf(88, 70, 50)) {
                val bytes = ByteArrayOutputStream().use { output ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
                    output.toByteArray()
                }
                if (bytes.size <= 128 * 1024) return bytes
            }
            return null
        } finally { bitmap.recycle() }
    }
}
