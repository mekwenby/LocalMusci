package com.mek.carmusic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

/** Decodes only requested current-track covers off the player thread; metadata stays bounded. */
internal class MediaArtworkCache(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    // At most eight thumbnails, each at most 128 KiB; an empty array remembers invalid artwork.
    private val cache = LruCache<Uri, ByteArray>(8)
    // Requests, completions and close all run on the player's main looper.
    private val pending = mutableSetOf<Uri>()
    @Volatile private var closed = false

    fun cachedData(uri: Uri?): ByteArray? = uri?.let { cache.get(it)?.takeIf(ByteArray::isNotEmpty) }

    fun load(track: Track, uri: Uri, ready: (ByteArray) -> Unit) {
        if (closed || uri in pending) return
        val file = MusicArtworkProvider.coverFile(app, track) ?: return
        MusicArtworkProvider.recordAccess(file)
        if (cache.get(uri) != null || MusicArtworkProvider.versionedUri(app, track.id, file) != uri) return
        pending.add(uri)
        worker.execute {
            val data = try { thumbnail(file) } catch (_: Exception) { null }
            if (!closed) main.post {
                pending.remove(uri)
                if (closed || MusicArtworkProvider.artworkUri(app, track) != uri) return@post
                cache.put(uri, data ?: byteArrayOf())
                if (data != null) ready(data)
            }
        }
    }

    fun close() {
        closed = true
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        pending.clear()
        cache.evictAll()
    }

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
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) return null
                    output.toByteArray()
                }
                if (bytes.size in 1..MAX_THUMBNAIL_BYTES) return bytes
            }
            return null
        } finally { bitmap.recycle() }
    }

    companion object {
        const val MAX_THUMBNAIL_BYTES = 128 * 1024
    }
}
