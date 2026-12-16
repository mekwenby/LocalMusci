package com.mek.carmusic

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import android.util.LruCache
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException

/** Shares only the app's cached album JPEGs with System UI, Bluetooth and vehicle media clients. */
class MusicArtworkProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String {
        resolveFile(uri)
        return "image/jpeg"
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        // Capture caller identity before any provider work. An external reader may be
        // System UI, a media service or another client; its UID does not identify a display.
        val callerUid = Binder.getCallingUid()
        try {
            if (mode != "r") throw SecurityException("Album artwork is read-only")
            val file = resolveFile(uri)
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            recordAccess(file)
            recordExternalRead(callerUid, null)
            return descriptor
        } catch (failure: Exception) {
            recordExternalRead(callerUid, failure)
            throw failure
        }
    }

    private fun recordExternalRead(callerUid: Int, failure: Exception?) {
        if (callerUid == Process.myUid()) return
        // Diagnostics must never change successful reads or mask their original failure.
        runCatching {
            context?.getSharedPreferences("flyme_media", Context.MODE_PRIVATE)?.edit()
                ?.putLong("artworkReadAt", System.currentTimeMillis())
                ?.putInt("artworkReadUid", callerUid)
                ?.putBoolean("artworkReadOk", failure == null)
                ?.putString("artworkReadError", failure?.javaClass?.simpleName?.take(64).orEmpty())
                ?.apply()
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val file = resolveFile(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(columns.map { column -> when (column) {
                OpenableColumns.DISPLAY_NAME -> "album-${uri.lastPathSegment}.jpg"
                OpenableColumns.SIZE -> file.length()
                else -> null
            } }.toTypedArray())
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri =
        throw SecurityException("Album artwork is read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw SecurityException("Album artwork is read-only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw SecurityException("Album artwork is read-only")

    private fun resolveFile(uri: Uri): File {
        val app = context ?: throw FileNotFoundException("Artwork provider is unavailable")
        if (uri.scheme != "content" || uri.authority != "${app.packageName}.artwork" ||
            uri.pathSegments.size != 1 || uri.fragment != null ||
            !uri.pathSegments[0].matches(Regex("[1-9][0-9]{0,18}"))) {
            throw FileNotFoundException("Unknown artwork URI")
        }
        val id = uri.pathSegments[0].toLongOrNull() ?: throw FileNotFoundException("Unknown track")
        val repository = (app.applicationContext as MusicApplication).repository
        val track = repository.resolveTrack(id) ?: throw FileNotFoundException("Unknown track")
        return coverFile(app, track) ?: throw FileNotFoundException("No cached artwork")
    }

    companion object {
        internal const val MAX_COVER_BYTES = 4L * 1024 * 1024
        private val jpegName = Regex("[a-f0-9]{64}\\.jpg")
        // The mtime versions the JPEG for Media3 and the instrument cluster. Actual reads
        // affect eviction priority only. A cold process falls back to the file's write time.
        // The same private directory can be addressed through /data/data and /data/user/0.
        // Its SHA-256 filenames already uniquely identify each cover across those aliases.
        private val accessTimes = LruCache<String, Long>(4096)

        internal fun recordAccess(file: File) {
            accessTimes.put(file.name, System.currentTimeMillis())
        }

        internal fun lastAccess(file: File): Long =
            maxOf(file.lastModified(), accessTimes.get(file.name) ?: 0L)

        /** Keep an identical image's version, even when its track was re-indexed. */
        internal fun publishCover(temporary: File, target: File): Boolean {
            val size = temporary.length()
            if (size !in 1..MAX_COVER_BYTES) return false
            if (target.isFile) {
                if (target.length() == size && sameContents(temporary, target)) return true
                val previous = target.lastModified()
                // Some devices expose whole seconds only through File.lastModified().
                if (temporary.lastModified() <= previous && !temporary.setLastModified(previous + 1_000)) return false
            }
            // The temporary file is in the same private directory. Readers always get a complete JPEG.
            return temporary.renameTo(target)
        }

        // Compare in small blocks while the scanner still holds the decoded bitmap.
        private fun sameContents(temporary: File, target: File): Boolean {
            return try {
                temporary.inputStream().use { source ->
                    DataInputStream(target.inputStream()).use { cached ->
                        val a = ByteArray(DEFAULT_BUFFER_SIZE)
                        val b = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = source.read(a)
                            if (count == -1) break
                            cached.readFully(b, 0, count)
                            for (i in 0 until count) if (a[i] != b[i]) return false
                        }
                        cached.read() == -1
                    }
                }
            } catch (_: FileNotFoundException) {
                false // A concurrent LRU eviction can remove the previous file.
            }
        }

        /** Do not expose paths supplied by callers, audio documents, database files or symlinks. */
        internal fun coverFile(context: Context, track: Track): File? {
            val path = track.coverPath ?: return null
            return try {
                val directory = File(context.filesDir, "covers").canonicalFile
                val candidate = File(path)
                val file = candidate.canonicalFile
                file.takeIf {
                    candidate.parentFile?.canonicalFile == directory && file.parentFile == directory &&
                        candidate.name == file.name &&
                        file.name.matches(jpegName) &&
                        file.isFile && file.length() in 1..MAX_COVER_BYTES
                }
            } catch (_: Exception) { null }
        }

        internal fun artworkUri(context: Context, track: Track): Uri? =
            coverFile(context, track)?.let { versionedUri(context, track.id, it) }

        internal fun versionedUri(context: Context, trackId: Long, file: File): Uri =
            Uri.Builder().scheme("content").authority("${context.packageName}.artwork")
                .appendPath(trackId.toString()).appendQueryParameter("v", "${file.lastModified()}-${file.length()}").build()
    }
}
