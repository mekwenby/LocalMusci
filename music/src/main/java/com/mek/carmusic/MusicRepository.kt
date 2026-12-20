package com.mek.carmusic

import android.content.ContentValues
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Build
import android.os.Looper
import android.os.Environment
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/** Owns the index and private caches; only an explicit user-confirmed lyric embed rewrites MP3 lyric frames. */
class MusicRepository(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    internal val database = MusicDatabase(app)
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val io = Executors.newFixedThreadPool(2)
    private val queueWriter = Executors.newSingleThreadExecutor()
    private val scans = ConcurrentHashMap<Long, ScanJob>()
    private val coverDir = File(app.filesDir, "covers").apply { mkdirs() }
    private val lyricsDir = File(app.filesDir, "lyrics").apply { mkdirs() }
    private val remotePrefs = app.getSharedPreferences(RemoteLibrary.TOKEN_PREFS, Context.MODE_PRIVATE)
    private val remoteClient = RemoteIndexClient()
    private val lyricLoader = LyricLoader(Executors.newFixedThreadPool(2) { Thread(it, "localmusic-lyrics") }, ::readLyrics)
    private val lyricProviders = LyricProviderRegistry()
    private val lyricExecutor = Executors.newFixedThreadPool(5) { runnable ->
        Thread(runnable, "localmusic-lyric-net").apply { isDaemon = true }
    }
    private val lyricTimeout = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "localmusic-lyric-timeout").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private val metaCleanupPending = AtomicBoolean()
    private data class RemoteAuthEntry(val indexUrl: String, val token: String)
    @Volatile private var remoteAuthEntries: List<RemoteAuthEntry> = emptyList()
    private val audioMimeTypes = mapOf("mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "flac" to "audio/flac", "wav" to "audio/wav", "ogg" to "audio/ogg")
    @Volatile private var library: LibrarySnapshot = LibrarySnapshot()
    @Volatile private var tracksById: Map<Long, Track> = emptyMap()
    @Volatile private var favoriteTracks: Set<Long> = emptySet()
    @Volatile private var savedQueue = SavedQueue()
    private data class ScanJob(val cancelled: AtomicBoolean = AtomicBoolean(false), val previousStatus: SourceStatus) {
        @Volatile var verifiedStatus: SourceStatus? = null
    }
    private data class Document(val id: String, val name: String, val mime: String, val size: Long, val modified: Long, val uri: Uri, val lyricsUri: Uri?)
    private data class Metadata(val title: String, val artist: String, val album: String, val duration: Long, val cover: String?)
    private class ScanCancelled : Exception()
    private class SourceUnavailable : Exception()

    init {
        synchronized(lock) {
            val db = database.writableDatabase
            db.execSQL("UPDATE sources SET status = CASE WHEN available = 1 THEN 'READY' ELSE 'OFFLINE' END, progress = -1, detail = ? WHERE status = ?",
                arrayOf("上次扫描已中断，可重新扫描", SourceStatus.SCANNING.name))
            rebuildLocked()
            savedQueue = readQueueLocked()
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED); addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT); addAction(Intent.ACTION_MEDIA_REMOVED); addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { refreshSourceAvailability() }
        }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(receiver, filter)
        refreshSourceAvailability()
    }

    fun snapshot(): LibrarySnapshot = library
    fun addListener(listener: () -> Unit) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }

    fun addSource(treeUri: Uri, replacementSourceId: Long? = null, writable: Boolean = false): Long {
        require(DocumentsContract.isTreeUri(treeUri)) { "请选择一个音乐文件夹" }
        if (replacementSourceId != null) {
            val original = synchronized(lock) { sourceUriLocked(replacementSourceId) } ?: throw IllegalArgumentException("来源已被移除")
            val oldTree = Uri.parse(original)
            require(oldTree.scheme == "content" && oldTree.authority == treeUri.authority && DocumentsContract.getTreeDocumentId(oldTree) == DocumentsContract.getTreeDocumentId(treeUri)) {
                "请重新选择原来的音乐文件夹；其他文件夹请使用“添加目录”"
            }
        }
        val grant = if (writable) Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION else Intent.FLAG_GRANT_READ_URI_PERMISSION
        try { resolver.takePersistableUriPermission(treeUri, grant) }
        catch (e: SecurityException) {
            if (writable) throw IllegalArgumentException("无法保存文件夹写入权限，请重新选择允许写入的目录", e)
            throw IllegalArgumentException("无法保存文件夹读取权限，请通过系统文件夹选择器重新选择", e)
        }
        val info = try { describeSource(treeUri) } catch (e: Exception) {
            throw IllegalArgumentException("无法读取该文件夹，请检查U盘连接和读取权限", e)
        }
        return registerSource(treeUri, info, replacementSourceId)
    }

    /** Native directory access for car systems that do not provide a system document picker. */
    fun addFileSource(directory: File, replacementSourceId: Long? = null): Long {
        val root = try { directory.canonicalFile } catch (e: Exception) {
            throw IllegalArgumentException("无法读取这个文件夹，请检查路径和存储权限", e)
        }
        require(!isRestrictedSharedDirectory(root, fileVolumes())) { "Android/data 和 Android/obb 不可作为音乐来源，请选择音乐文件夹" }
        val uri = Uri.fromFile(root)
        if (replacementSourceId != null) {
            val original = synchronized(lock) { sourceUriLocked(replacementSourceId) } ?: throw IllegalArgumentException("来源已被移除")
            val old = Uri.parse(original)
            require(old.scheme == "file" && runCatching { fileDirectory(old) == root }.getOrDefault(false)) {
                "请重新选择原来的音乐文件夹；其他文件夹请使用“添加目录”"
            }
        }
        when (LocalStorageAccess.statusForDirectory(app, root)) {
            SourceStatus.READY -> Unit
            SourceStatus.PERMISSION_REQUIRED -> throw IllegalArgumentException("请先允许读取本地存储，再选择这个音乐文件夹")
            SourceStatus.OFFLINE -> throw IllegalArgumentException("文件夹暂不可访问，请检查路径或连接U盘")
            else -> throw IllegalArgumentException("无法读取这个文件夹，请检查路径和存储权限")
        }
        return registerSource(uri, describeSource(uri), replacementSourceId)
    }

    fun addRemoteSource(name: String, indexUrl: String, token: String?): Long {
        val cleanName = checkedSourceName(name)
        val normalized = RemoteLibrary.normalizeIndexUrl(indexUrl, allowLocalHttp = BuildConfig.DEBUG)
        val cleanToken = RemoteLibrary.normalizeToken(token)
        var existing = false
        val id = synchronized(lock) {
            val db = database.writableDatabase
            val duplicate = db.rawQuery("SELECT id FROM sources WHERE tree_uri = ?", arrayOf(normalized)).use {
                if (it.moveToFirst()) it.getLong(0) else null
            }
            if (duplicate != null) {
                existing = true
                db.update("sources", ContentValues().apply {
                    put("name", cleanName); put("kind", SourceKind.REMOTE.name)
                }, "id = ?", arrayOf(duplicate.toString()))
                duplicate
            } else {
                db.insertOrThrow("sources", null, ContentValues().apply {
                    put("tree_uri", normalized); put("name", cleanName); put("path", normalized)
                    put("removable", 0); put("status", SourceStatus.READY.name); put("available", 0)
                    put("progress", -1); put("detail", "准备刷新在线曲库"); put("scanned_at", 0)
                    put("kind", SourceKind.REMOTE.name)
                })
            }
        }
        if (cleanToken != null) remotePrefs.edit().putString(RemoteLibrary.tokenKey(id), cleanToken).apply()
        else if (!existing) remotePrefs.edit().remove(RemoteLibrary.tokenKey(id)).apply()
        publish()
        scanSource(id)
        return id
    }

    fun updateRemoteSource(id: Long, name: String, token: String?) {
        val cleanName = checkedSourceName(name)
        val source = library.sources.find { it.id == id }
        require(source != null && source.kind == SourceKind.REMOTE) { "在线音乐库不存在" }
        synchronized(lock) {
            database.writableDatabase.update("sources", ContentValues().apply { put("name", cleanName) }, "id = ?", arrayOf(id.toString()))
        }
        val cleanToken = RemoteLibrary.normalizeToken(token)
        if (cleanToken != null) remotePrefs.edit().putString(RemoteLibrary.tokenKey(id), cleanToken).apply()
        else remotePrefs.edit().remove(RemoteLibrary.tokenKey(id)).apply()
        publish()
        scanSource(id)
    }

    fun remoteAuthHeaders(url: String): Map<String, String> = RemoteLibrary.authHeaders(remoteTokenForUrl(url))

    fun isRemoteUrl(url: String): Boolean {
        val entries = remoteAuthEntries
        return entries.any { RemoteLibrary.matchesRemoteBase(it.indexUrl, url) }
    }

    private fun remoteTokenForUrl(url: String): String? {
        var best: RemoteAuthEntry? = null
        for (entry in remoteAuthEntries) {
            if (!RemoteLibrary.matchesRemoteBase(entry.indexUrl, url)) continue
            if (best == null || entry.indexUrl.length > best.indexUrl.length) best = entry
        }
        return best?.token?.takeIf { it.isNotBlank() }
    }

    private fun remoteTokenForSource(id: Long): String? =
        remotePrefs.getString(RemoteLibrary.tokenKey(id), null)?.takeIf { it.isNotBlank() }

    private fun registerSource(treeUri: Uri, info: Triple<String, String, Boolean>, replacementSourceId: Long?): Long {
        var oldUri: String? = null
        val id = synchronized(lock) {
            val db = database.writableDatabase
            val duplicate = db.rawQuery("SELECT id FROM sources WHERE tree_uri = ?", arrayOf(treeUri.toString())).use {
                if (it.moveToFirst()) it.getLong(0) else null
            }
            if (duplicate != null && duplicate != replacementSourceId) return@synchronized duplicate
            val values = ContentValues().apply {
                put("tree_uri", treeUri.toString()); put("name", info.first); put("path", info.second)
                put("removable", info.third); put("status", SourceStatus.READY.name); put("available", 1); put("detail", "等待扫描"); put("progress", -1)
            }
            if (replacementSourceId != null) {
                oldUri = sourceUriLocked(replacementSourceId)
                require(oldUri != null) { "来源已被移除" }
                scans.remove(replacementSourceId)?.cancelled?.set(true)
                db.update("sources", values, "id = ?", arrayOf(replacementSourceId.toString()))
                replacementSourceId
            } else db.insertOrThrow("sources", null, values)
        }
        if (oldUri != null && oldUri != treeUri.toString()) releaseGrantIfUnused(Uri.parse(oldUri))
        publish()
        scanSource(id)
        return id
    }

    fun scanSource(id: Long) {
        val source = library.sources.find { it.id == id } ?: return
        val job = synchronized(lock) {
            val previous = scans[id]
            val next = ScanJob(previousStatus = previous?.verifiedStatus ?: previous?.previousStatus ?: source.status)
            scans.put(id, next)?.cancelled?.set(true)
            updateSource(id, SourceStatus.SCANNING, -1,
                if (source.kind == SourceKind.REMOTE) "正在刷新在线曲库…" else "正在查找音乐文件…", next)
            next
        }
        io.execute {
            if (source.kind == SourceKind.REMOTE) runRemoteScan(id, source.treeUri, job)
            else runScan(id, Uri.parse(source.treeUri), job)
        }
    }

    fun scanAll() { library.sources.forEach { scanSource(it.id) } }
    fun cancelScan(id: Long) {
        synchronized(lock) {
            val job = scans.remove(id) ?: return
            job.cancelled.set(true)
            val knownStatus = job.verifiedStatus ?: job.previousStatus
            val status = if (knownStatus == SourceStatus.SCANNING) SourceStatus.READY else knownStatus
            updateSource(id, status, -1, "扫描已取消，已有音乐记录已保留")
        }
    }

    fun removeSource(id: Long) {
        scans.remove(id)?.cancelled?.set(true)
        var remote = false
        val uri = synchronized(lock) {
            val row = database.readableDatabase.rawQuery("SELECT tree_uri, kind FROM sources WHERE id = ?", arrayOf(id.toString())).use {
                if (it.moveToFirst()) it.getString(0) to it.getString(1) else null
            }
            remote = row?.second == SourceKind.REMOTE.name
            database.writableDatabase.delete("sources", "id = ?", arrayOf(id.toString()))
            row?.first
        }
        if (remote) remotePrefs.edit().remove(RemoteLibrary.tokenKey(id)).apply()
        else uri?.let { releaseGrantIfUnused(Uri.parse(it)) }
        publish()
    }

    fun refreshSourceAvailability() {
        val sources = library.sources
        io.execute {
            sources.forEach { source ->
                if (source.kind == SourceKind.REMOTE) return@forEach
                if (scans.containsKey(source.id)) return@forEach
                val tree = Uri.parse(source.treeUri)
                val status = availability(tree)
                val current = library.sources.find { it.id == source.id }
                if (current == null || current.treeUri != source.treeUri || scans.containsKey(source.id)) return@forEach
                // A directory enumeration error is actionable until a manual retry; polling is not a retry loop.
                if (current.status == SourceStatus.ERROR && status == SourceStatus.READY) return@forEach
                if (current.status != status) {
                    updateSource(source.id, status, -1, when (status) {
                        SourceStatus.OFFLINE -> "文件夹暂不可访问，请连接U盘"
                        SourceStatus.PERMISSION_REQUIRED -> "读取授权已失效，请重新选择此文件夹"
                        else -> if (current.status == SourceStatus.OFFLINE) "来源已连接，点击播放继续" else ""
                    })
                    if (status == SourceStatus.READY) scanSource(source.id)
                }
            }
        }
    }

    fun tracksForPlaylist(id: Long): List<Track> = synchronized(lock) {
        val actualId = if (id == -1L) favoriteIdLocked() else id
        val ids = database.readableDatabase.rawQuery("SELECT track_id FROM playlist_tracks WHERE playlist_id = ? ORDER BY position", arrayOf(actualId.toString()))
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }
        val tracks = queryTracksLocked("t.id IN (SELECT track_id FROM playlist_tracks WHERE playlist_id = ?)", arrayOf(actualId.toString())).associateBy { it.id }
        ids.mapNotNull(tracks::get)
    }
    // Old lists have no trustworthy edit date. Record the first real edit in the existing state table.
    private fun markPlaylistUpdated(id: Long) {
        database.writableDatabase.insertWithOnConflict("state", null, ContentValues().apply {
            put("key", "playlist_updated_$id")
            put("value", System.currentTimeMillis().toString())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun createPlaylist(name: String): Long {
        val clean = checkedName(name)
        val id = synchronized(lock) {
            database.writableDatabase.insertOrThrow("playlists", null, ContentValues().apply { put("name", clean) }).also(::markPlaylistUpdated)
        }
        publish(); return id
    }
    fun renamePlaylist(id: Long, name: String) {
        val clean = checkedName(name)
        synchronized(lock) {
            if (database.writableDatabase.update("playlists", ContentValues().apply { put("name", clean) },
                    "id = ? AND favorite = 0", arrayOf(id.toString())) > 0) markPlaylistUpdated(id)
        }
        publish()
    }
    fun deletePlaylist(id: Long) {
        synchronized(lock) {
            if (database.writableDatabase.delete("playlists", "id = ? AND favorite = 0", arrayOf(id.toString())) > 0)
                database.writableDatabase.delete("state", "key = ?", arrayOf("playlist_updated_$id"))
        }
        publish()
    }
    fun addToPlaylist(playlistId: Long, trackIds: List<Long>) {
        synchronized(lock) {
            val db = database.writableDatabase
            db.beginTransaction()
            try {
                var next = db.rawQuery("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_tracks WHERE playlist_id = ?", arrayOf(playlistId.toString())).use { it.moveToFirst(); it.getInt(0) }
                var changed = false
                trackIds.distinct().forEach { id ->
                    if (trackExistsLocked(id) && db.insertWithOnConflict("playlist_tracks", null, ContentValues().apply {
                        put("playlist_id", playlistId); put("track_id", id); put("position", next++)
                    }, SQLiteDatabase.CONFLICT_IGNORE) != -1L) changed = true
                }
                if (changed) markPlaylistUpdated(playlistId)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        publish()
    }
    fun removeFromPlaylist(playlistId: Long, trackId: Long) {
        synchronized(lock) {
            if (database.writableDatabase.delete("playlist_tracks", "playlist_id = ? AND track_id = ?",
                    arrayOf(playlistId.toString(), trackId.toString())) > 0) markPlaylistUpdated(playlistId)
        }
        publish()
    }
    fun toggleFavorite(trackId: Long): Boolean {
        val favorite = synchronized(lock) {
            require(trackExistsLocked(trackId)) { "歌曲不存在" }
            val db = database.writableDatabase
            val id = favoriteIdLocked()
            if (isFavoriteLocked(trackId)) {
                db.delete("playlist_tracks", "playlist_id = ? AND track_id = ?", arrayOf(id.toString(), trackId.toString())); false
            } else {
                val next = db.rawQuery("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist_tracks WHERE playlist_id = ?", arrayOf(id.toString())).use { it.moveToFirst(); it.getInt(0) }
                db.insertOrThrow("playlist_tracks", null, ContentValues().apply { put("playlist_id", id); put("track_id", trackId); put("position", next) }); true
            }
        }
        publish(); return favorite
    }
    fun isFavorite(trackId: Long): Boolean = trackId in favoriteTracks
    fun resolveTrack(id: Long): Track? = tracksById[id]

    /** Persist one real playback activation without blocking the player or touching source files. */
    fun recordPlay(trackId: Long) {
        queueWriter.execute {
            val changed = synchronized(lock) {
                val count = database.writableDatabase.compileStatement(
                    "UPDATE tracks SET play_count = play_count + 1 WHERE id = ? AND play_count < 9223372036854775807"
                ).use { statement ->
                    statement.bindLong(1, trackId)
                    statement.executeUpdateDelete()
                }
                if (count > 0) { rebuildLocked(); true } else false
            }
            if (changed) main.post { listeners.forEach { it() } }
        }
    }

    fun saveQueue(queue: SavedQueue) {
        savedQueue = queue.copy(trackIds = queue.trackIds.toList())
        val json = JSONObject().put("ids", JSONArray(queue.trackIds)).put("index", queue.index)
            .put("position", queue.positionMs.coerceAtLeast(0)).put("mode", queue.mode.name).toString()
        queueWriter.execute {
            synchronized(lock) {
                database.writableDatabase.insertWithOnConflict("state", null, ContentValues().apply { put("key", "queue"); put("value", json) }, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
        // Queue persistence must not trigger a library callback while a player listener saves state.
    }
    fun restoredQueue(): SavedQueue = savedQueue
    private fun readQueueLocked(): SavedQueue {
        val raw = database.readableDatabase.rawQuery("SELECT value FROM state WHERE key = 'queue'", null).use { if (it.moveToFirst()) it.getString(0) else null }
        if (raw == null) return SavedQueue()
        return try {
            val json = JSONObject(raw)
            val array = json.getJSONArray("ids")
            val ids = (0 until array.length()).map { array.getLong(it) }
            SavedQueue(ids, json.optInt("index").coerceIn(0, (ids.size - 1).coerceAtLeast(0)), json.optLong("position").coerceAtLeast(0),
                PlayMode.entries.find { it.name == json.optString("mode") } ?: PlayMode.SEQUENTIAL)
        } catch (_: Exception) { SavedQueue() }
    }

    internal fun requestLyrics(track: Track) = lyricLoader.request(track)

    /** Synchronous callers, including the preloader, must already be on an IO thread. */
    fun loadLyrics(track: Track): Lyrics = lyricLoader.load(track)

    internal fun prefetchLyrics(track: Track) {
        if (!track.lyricsUri.isNullOrBlank() && resolveTrack(track.id)?.lyricKey == track.lyricKey) {
            loadLyrics(track)
        }
    }

    /** Same-directory LRC has precedence, including plain text. */
    private fun readLyrics(track: Track): Lyrics {
        if (!track.available) return Lyrics()
        if (RemoteLibrary.isRemoteTrack(track)) return loadRemoteLyrics(track)
        if (track.matchedLyricsAt > 0L) matchedLyrics(track.identity)?.let { record ->
            val parsed = runCatching { LyricsReader.parse(record.lrc) }.getOrNull()
            if (parsed != null && (parsed.synced || parsed.plainText.isNotBlank())) return parsed
        }
        if (track.lyricsUri != null) try {
            resolver.openInputStream(Uri.parse(track.lyricsUri))?.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    require(output.size() + read <= LyricsReader.MAX_BYTES) { "歌词文件过大" }
                    output.write(buffer, 0, read)
                }
                val parsed = LyricsReader.parse(output.toByteArray())
                if (parsed.synced || parsed.plainText.isNotBlank()) return parsed
            }
        } catch (_: Exception) { /* Malformed or unreadable LRC may fall back to embedded lyrics. */ }
        return try {
            resolver.openFileDescriptor(Uri.parse(track.contentUri), "r")?.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { input ->
                    val channel = input.channel
                    val size = runCatching { channel.size() }.getOrDefault(descriptor.statSize)
                    val source = object : LyricsByteSource {
                        override val length = size
                        override fun read(offset: Long, count: Int): ByteArray {
                            require(count in 0..LyricsReader.MAX_BYTES && offset >= 0)
                            val data = java.nio.ByteBuffer.allocate(count)
                            var position = offset
                            while (data.hasRemaining()) {
                                val n = channel.read(data, position)
                                if (n <= 0) break
                                position += n
                            }
                            return data.array().copyOf(data.position())
                        }
                    }
                    EmbeddedLyricsReader.read(source, track.fileName)
                }
            } ?: Lyrics()
        } catch (_: Exception) { Lyrics() }
    }

    internal fun canEmbedMp3(track: Track): Boolean {
        if (!track.available) return false
        if (!track.fileName.endsWith(".mp3", ignoreCase = true)) return false
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return false
        if (uri.scheme != "file") return false
        val path = uri.path ?: return false
        return try {
            val file = File(path)
            file.isFile && file.canWrite()
        } catch (_: Exception) {
            false
        }
    }

    internal fun matchedLyrics(identity: String): MatchedLyrics? {
        if (identity.isBlank()) return null
        return database.readableDatabase.rawQuery(
            """SELECT provider, remote_id, title, artist, album, duration, lrc,
                has_translation, has_word_timing, updated_at, embedded_at
                FROM track_lyrics WHERE identity = ?""",
            arrayOf(identity),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            MatchedLyrics(
                identity = identity,
                provider = cursor.getString(0),
                remoteId = cursor.getString(1),
                title = cursor.getString(2),
                artist = cursor.getString(3),
                album = cursor.getString(4),
                durationMs = cursor.getLong(5),
                lrc = cursor.getString(6),
                hasTranslation = cursor.getInt(7) == 1,
                hasWordTiming = cursor.getInt(8) == 1,
                updatedAt = cursor.getLong(9),
                embeddedAt = cursor.getLong(10),
            )
        }
    }

    internal fun searchLyrics(
        query: LyricSearchQuery,
        enabled: Set<LyricProviderId>,
        limit: Int = 10,
    ): CompletableFuture<LyricSearchOutcome> {
        val requested = LyricProviderId.entries.filter { it in enabled }
        if (requested.isEmpty()) return CompletableFuture.completedFuture(LyricSearchOutcome())
        val boundedLimit = limit.coerceIn(1, 30)
        val result = CompletableFuture<LyricSearchOutcome>()
        val lock = Any()
        val candidates = ArrayList<LyricCandidate>()
        val failures = LinkedHashMap<LyricProviderId, String>()
        val pending = requested.toMutableSet()
        fun finishIfDone() {
            if (pending.isEmpty() && !result.isDone) {
                result.complete(LyricSearchOutcome(LyricMatchLogic.rank(query, candidates), LinkedHashMap(failures)))
            }
        }
        for (id in requested) {
            CompletableFuture.supplyAsync({
                runCatching { lyricProviders.provider(id).search(query, boundedLimit) }
            }, lyricExecutor).whenComplete { outcome, error ->
                synchronized(lock) {
                    if (result.isDone) return@synchronized
                    if (outcome != null) {
                        outcome.onSuccess { candidates.addAll(it) }
                        outcome.onFailure { failure ->
                            failures[id] = failure.message?.takeIf { it.isNotBlank() } ?: "请求歌词源失败"
                        }
                    } else {
                        failures[id] = error?.message?.takeIf { it.isNotBlank() } ?: "请求歌词源失败"
                    }
                    pending.remove(id)
                    finishIfDone()
                }
            }
        }
        val timeout = lyricTimeout.schedule({
            synchronized(lock) {
                if (result.isDone) return@synchronized
                for (id in pending) failures[id] = "请求超时"
                pending.clear()
                result.complete(LyricSearchOutcome(LyricMatchLogic.rank(query, candidates), LinkedHashMap(failures)))
            }
        }, SEARCH_DEADLINE_MS, TimeUnit.MILLISECONDS)
        result.whenComplete { _, _ -> timeout.cancel(false) }
        return result
    }

    internal fun previewLyrics(candidate: LyricCandidate, includeTranslation: Boolean): CompletableFuture<LyricFetchResult> =
        CompletableFuture.supplyAsync({
            validateFetchedLyrics(lyricProviders.fetch(candidate, includeTranslation))
        }, lyricExecutor)

    internal fun applyMatchedLyrics(
        track: Track,
        candidate: LyricCandidate,
        embedToMp3: Boolean,
        includeTranslation: Boolean = true,
        prefetched: LyricFetchResult? = null,
    ): CompletableFuture<LyricApplyResult> = CompletableFuture.supplyAsync({
        val fetched = validateFetchedLyrics(prefetched ?: lyricProviders.fetch(candidate, includeTranslation))
        val previous = matchedLyrics(track.identity)
        val now = maxOf(System.currentTimeMillis(), (previous?.updatedAt ?: 0L) + 1L)
        val record = MatchedLyrics(
            identity = track.identity,
            provider = candidate.provider.name,
            remoteId = candidate.remoteId,
            title = candidate.title,
            artist = candidate.artist,
            album = candidate.album,
            durationMs = candidate.durationMs,
            lrc = fetched.lrc,
            hasTranslation = fetched.hasTranslation,
            hasWordTiming = fetched.hasWordTiming,
            updatedAt = now,
        )
        saveMatchedLyrics(record)
        var finalRecord = record
        var embedded = false
        var embedMessage: String? = null
        if (embedToMp3) {
            when (val outcome = embedLyrics(track, record.lrc)) {
                is EmbedOutcome.Success -> {
                    finalRecord = record.copy(embeddedAt = outcome.embeddedAt)
                    markEmbedded(track, record.identity, outcome)
                    embedded = true
                }
                is EmbedOutcome.Failure -> embedMessage = outcome.message
            }
        }
        publish()
        LyricApplyResult(finalRecord, embedded, embedMessage)
    }, lyricExecutor)

    internal fun embedMatchedLyricsToMp3(track: Track): LyricApplyResult {
        val record = matchedLyrics(track.identity) ?: throw IllegalArgumentException("当前歌曲还没有匹配歌词")
        return when (val outcome = embedLyrics(track, record.lrc)) {
            is EmbedOutcome.Success -> {
                markEmbedded(track, record.identity, outcome)
                publish()
                LyricApplyResult(record.copy(embeddedAt = outcome.embeddedAt), embedded = true)
            }
            is EmbedOutcome.Failure -> LyricApplyResult(record, embedded = false, embedMessage = outcome.message)
        }
    }

    internal fun removeMatchedLyrics(track: Track) {
        synchronized(lock) {
            database.writableDatabase.delete("track_lyrics", "identity = ?", arrayOf(track.identity))
        }
        publish()
    }

    private sealed class EmbedOutcome {
        data class Success(val embeddedAt: Long, val size: Long, val modifiedMs: Long) : EmbedOutcome()
        data class Failure(val message: String) : EmbedOutcome()
    }

    private fun validateFetchedLyrics(result: LyricFetchResult): LyricFetchResult {
        val lrc = result.lrc.trim()
        if (lrc.isEmpty()) throw LyricSourceException("歌词源未返回可用歌词")
        if (lrc.toByteArray(Charsets.UTF_8).size > LyricsReader.MAX_BYTES) throw LyricSourceException("歌词文件过大")
        val parsed = runCatching { LyricsReader.parse(lrc) }.getOrNull()
        if (parsed == null || (!parsed.synced && parsed.plainText.isBlank())) {
            throw LyricSourceException("未解析到有效歌词")
        }
        return result.copy(
            lrc = lrc,
            hasWordTiming = result.hasWordTiming || parsed.lines.any { it.words.isNotEmpty() },
        )
    }

    private fun saveMatchedLyrics(record: MatchedLyrics) {
        synchronized(lock) {
            database.writableDatabase.insertWithOnConflict(
                "track_lyrics",
                null,
                ContentValues().apply {
                    put("identity", record.identity)
                    put("provider", record.provider)
                    put("remote_id", record.remoteId)
                    put("title", record.title)
                    put("artist", record.artist)
                    put("album", record.album)
                    put("duration", record.durationMs)
                    put("lrc", record.lrc)
                    put("has_translation", if (record.hasTranslation) 1 else 0)
                    put("has_word_timing", if (record.hasWordTiming) 1 else 0)
                    put("updated_at", record.updatedAt)
                    put("embedded_at", record.embeddedAt)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    private fun markEmbedded(track: Track, identity: String, outcome: EmbedOutcome.Success) {
        synchronized(lock) {
            val db = database.writableDatabase
            db.update(
                "track_lyrics",
                ContentValues().apply { put("embedded_at", outcome.embeddedAt) },
                "identity = ?",
                arrayOf(identity),
            )
            db.update(
                "tracks",
                ContentValues().apply {
                    put("size", outcome.size)
                    put("modified", outcome.modifiedMs)
                },
                "id = ? AND identity = ?",
                arrayOf(track.id.toString(), identity),
            )
        }
    }

    private fun embedLyrics(track: Track, lrc: String): EmbedOutcome {
        if (!canEmbedMp3(track)) {
            return EmbedOutcome.Failure("当前歌曲不是内置文件夹中的 MP3，或来源只读，歌词仅保存在应用内")
        }
        val path = runCatching { Uri.parse(track.contentUri).path }.getOrNull()
        val file = path?.let(::File)
        if (file == null) return EmbedOutcome.Failure("无法定位 MP3 文件，歌词仅保存在应用内")
        return try {
            val result = Mp3LyricsEmbedder.embed(file, lrc)
            EmbedOutcome.Success(System.currentTimeMillis(), result.size, result.modifiedMs)
        } catch (e: Exception) {
            EmbedOutcome.Failure(e.message?.takeIf { it.isNotBlank() } ?: "写入 MP3 标签失败，歌词已保存在应用内")
        }
    }

    private fun loadRemoteLyrics(track: Track): Lyrics {
        val lyricsUrl = track.lyricsUri?.takeIf { it.isNotBlank() } ?: return Lyrics()
        val cache = remoteLyricFile(track.identity)
        if (cache.isFile && cache.length() in 1..RemoteLibrary.MAX_LYRICS_BYTES.toLong()) {
            try {
                val parsed = LyricsReader.parse(cache.readBytes())
                if (parsed.synced || parsed.plainText.isNotBlank()) {
                    runCatching { cache.setLastModified(System.currentTimeMillis()) }
                    return parsed
                }
            } catch (_: Exception) { /* Refetch a broken cache entry. */ }
        }
        val result = remoteClient.fetchResource(lyricsUrl, remoteTokenForUrl(lyricsUrl),
            RemoteLibrary.MAX_LYRICS_BYTES, allowLocalHttp = BuildConfig.DEBUG)
        if (result !is RemoteFetchResult.Success) return Lyrics()
        val parsed = LyricsReader.parse(result.data)
        if (!parsed.synced && parsed.plainText.isBlank()) return Lyrics()
        try {
            writeRemoteLyrics(track, cache, result.data)
        } catch (_: Exception) {
            // A full or read-only cache must not hide lyrics we already have.
        }
        return parsed
    }

    private fun remoteLyricFile(identity: String): File =
        File(lyricsDir, RemoteLibrary.sha256Hex(identity) + ".lrc")

    private fun writeRemoteLyrics(track: Track, target: File, data: ByteArray) {
        val temp = File(target.parentFile, "${target.name}-${Thread.currentThread().id}.tmp")
        try {
            temp.writeBytes(data)
            synchronized(lock) {
                // The index may have changed during the GET. Never replace a newer version's LRC.
                if (resolveTrack(track.id)?.lyricKey != track.lyricKey || !temp.renameTo(target)) return
            }
            scheduleRemoteMetaCleanup()
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun runRemoteScan(id: Long, indexUrl: String, job: ScanJob) {
        try {
            ensureCurrent(id, job)
            val meta = synchronized(lock) {
                database.readableDatabase.rawQuery("SELECT etag, last_modified FROM sources WHERE id = ?", arrayOf(id.toString())).use { c ->
                    if (c.moveToFirst()) (if (c.isNull(0)) null else c.getString(0)) to (if (c.isNull(1)) null else c.getString(1))
                    else null to null
                }
            }
            val token = remoteTokenForSource(id)
            val result = remoteClient.fetchIndex(indexUrl, token, meta.first, meta.second, allowLocalHttp = BuildConfig.DEBUG)
            ensureCurrent(id, job)
            when (result) {
                is RemoteFetchResult.NotModified -> {
                    synchronized(lock) {
                        ensureCurrent(id, job)
                        val count = database.readableDatabase.rawQuery(
                            "SELECT COUNT(*) FROM source_tracks WHERE source_id = ? AND active = 1", arrayOf(id.toString())
                        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
                        database.writableDatabase.update("sources", ContentValues().apply {
                            put("status", SourceStatus.READY.name); put("available", 1); put("progress", -1)
                            put("detail", "在线曲库已是最新 · $count 首")
                            put("scanned_at", System.currentTimeMillis())
                        }, "id = ?", arrayOf(id.toString()))
                        scans.remove(id, job)
                    }
                    publish()
                }
                is RemoteFetchResult.AuthRequired ->
                    failRemoteScan(id, job, SourceStatus.AUTH_REQUIRED, "在线库授权失效，请更新令牌")
                is RemoteFetchResult.Failure -> {
                    val status = if (result.kind == RemoteFailureKind.NETWORK || result.kind == RemoteFailureKind.SERVER) SourceStatus.OFFLINE else SourceStatus.ERROR
                    failRemoteScan(id, job, status, "${result.message}；已有记录已保留")
                }
                is RemoteFetchResult.Success -> {
                    val index = try {
                        RemoteLibrary.parseIndex(result.data.toString(Charsets.UTF_8), indexUrl, BuildConfig.DEBUG)
                    } catch (_: Exception) {
                        failRemoteScan(id, job, SourceStatus.ERROR, "在线音乐库索引格式错误，已有记录已保留")
                        return
                    }
                    applyRemoteIndex(id, index, indexUrl, token, result.etag, result.lastModified, job)
                }
            }
        } catch (_: ScanCancelled) {
            /* Explicit cancellation or a replacement scan owns the source state. */
        } catch (_: Exception) {
            if (!job.cancelled.get() && scans.remove(id, job)) {
                updateSource(id, SourceStatus.OFFLINE, -1, "在线音乐库刷新失败，已有记录已保留", available = false)
            }
        }
    }

    private fun failRemoteScan(id: Long, job: ScanJob, status: SourceStatus, detail: String) {
        if (job.cancelled.get() || !scans.remove(id, job)) return
        updateSource(id, status, -1, detail, available = false)
    }

    private fun applyRemoteIndex(
        id: Long,
        index: RemoteIndex,
        indexUrl: String,
        token: String?,
        etag: String?,
        lastModified: String?,
        job: ScanJob,
    ) {
        val seen = mutableSetOf<Long>()
        val pendingCovers = mutableListOf<Triple<Long, String, String>>()
        val staleLyrics = mutableListOf<File>()
        synchronized(lock) {
            ensureCurrent(id, job)
            val db = database.writableDatabase
            db.beginTransaction()
            try {
                for (item in index.tracks) {
                    ensureCurrent(id, job)
                    val identity = RemoteLibrary.trackIdentity(indexUrl, item.id)
                    val existing = db.rawQuery("SELECT id, cover_path, modified FROM tracks WHERE identity = ?", arrayOf(identity)).use { c ->
                        if (c.moveToFirst()) Triple(c.getLong(0), if (c.isNull(1)) null else c.getString(1), c.getLong(2)) else null
                    }
                    val values = ContentValues().apply {
                        put("identity", identity); put("title", item.title); put("artist", item.artist); put("album", item.album)
                        put("duration", item.durationMs); put("file_name", item.url.substringAfterLast('/')); put("mime", item.mime)
                        put("size", item.size); put("modified", item.updatedAt)
                    }
                    val trackId: Long
                    if (existing != null) {
                        trackId = existing.first
                        if (existing.third != item.updatedAt || resolveTrack(trackId)?.lyricsUri != item.lyricsUrl) {
                            staleLyrics.add(remoteLyricFile(identity))
                        }
                        db.update("tracks", values, "id = ?", arrayOf(trackId.toString()))
                    } else {
                        values.put("added_at", System.currentTimeMillis())
                        trackId = db.insertOrThrow("tracks", null, values)
                    }
                    db.insertWithOnConflict("source_tracks", null, ContentValues().apply {
                        put("source_id", id); put("track_id", trackId); put("uri", item.url)
                        put("lyrics_uri", item.lyricsUrl); put("active", 1)
                    }, SQLiteDatabase.CONFLICT_REPLACE)
                    seen.add(trackId)
                    val hasCover = existing?.second?.let { File(it).isFile } == true
                    if (item.coverUrl != null && (!hasCover || existing?.third != item.updatedAt)) {
                        pendingCovers.add(Triple(trackId, identity, item.coverUrl))
                    }
                }
                ensureCurrent(id, job)
                db.execSQL("UPDATE source_tracks SET active = 0 WHERE source_id = ?", arrayOf(id))
                seen.forEach { db.execSQL("UPDATE source_tracks SET active = 1 WHERE source_id = ? AND track_id = ?", arrayOf(id, it)) }
                db.update("sources", ContentValues().apply {
                    put("status", SourceStatus.READY.name); put("available", 1); put("progress", -1)
                    put("detail", "刷新完成 · ${seen.size} 首")
                    put("scanned_at", System.currentTimeMillis())
                    put("etag", etag); put("last_modified", lastModified)
                }, "id = ?", arrayOf(id.toString()))
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            // Invalidation and publication use the same lock as the lyric cache commit.
            staleLyrics.forEach { runCatching { it.delete() } }
            publish()
        }

        val total = pendingCovers.size
        var done = 0
        for ((trackId, identity, coverUrl) in pendingCovers) {
            ensureCurrent(id, job)
            val path = downloadRemoteCover(coverUrl, identity, token)
            if (path != null) {
                synchronized(lock) {
                    ensureCurrent(id, job)
                    database.writableDatabase.update("tracks", ContentValues().apply { put("cover_path", path) },
                        "id = ?", arrayOf(trackId.toString()))
                }
            }
            done++
            if (done % 16 == 0 || done == total) {
                synchronized(lock) {
                    ensureCurrent(id, job)
                    database.writableDatabase.update("sources", ContentValues().apply {
                        put("status", SourceStatus.SCANNING.name)
                        put("progress", done * 100 / total.coerceAtLeast(1))
                        put("detail", "下载封面 $done/$total")
                    }, "id = ?", arrayOf(id.toString()))
                }
                publish()
            }
        }
        if (total > 0) scheduleRemoteMetaCleanup()
        synchronized(lock) {
            ensureCurrent(id, job)
            database.writableDatabase.update("sources", ContentValues().apply {
                put("status", SourceStatus.READY.name); put("available", 1); put("progress", -1)
                put("detail", "刷新完成 · ${seen.size} 首")
                put("scanned_at", System.currentTimeMillis())
            }, "id = ?", arrayOf(id.toString()))
            scans.remove(id, job)
        }
        publish()
    }

    private fun downloadRemoteCover(url: String, identity: String, token: String?): String? {
        val result = remoteClient.fetchResource(url, token, RemoteLibrary.MAX_COVER_BYTES, allowLocalHttp = BuildConfig.DEBUG)
        if (result !is RemoteFetchResult.Success) return null
        return saveCover(result.data, identity)
    }

    private class RemoteCacheEntry(val file: File, val coverTrackId: Long? = null, val playlist: Boolean = false) {
        fun lastAccess() = if (coverTrackId != null) MusicArtworkProvider.lastAccess(file) else file.lastModified()
    }

    /** Batch bursts of lyric/cover writes. Neither parsing nor playback waits for the library scan. */
    private fun scheduleRemoteMetaCleanup() {
        if (!metaCleanupPending.compareAndSet(false, true)) return
        main.postDelayed({
            io.execute {
                metaCleanupPending.set(false)
                try { enforceRemoteMetaCacheLimit() } catch (_: Exception) {
                    // Best-effort housekeeping. The next successful write will retry.
                }
            }
        }, 1_000)
    }

    /** Keeps remote cover/LRC files within the shared metadata-cache budget. */
    private fun enforceRemoteMetaCacheLimit() {
        val entries = mutableListOf<RemoteCacheEntry>()
        val coverRoot = coverDir.canonicalFile
        val covers = synchronized(lock) {
            val db = database.readableDatabase
            val playlistIds = db.rawQuery("SELECT DISTINCT track_id FROM playlist_tracks", null).use { c ->
                buildSet { while (c.moveToNext()) add(c.getLong(0)) }
            }
            db.rawQuery("SELECT id, cover_path FROM tracks WHERE identity LIKE 'remote:%' AND cover_path IS NOT NULL", null).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        add(RemoteCacheEntry(File(c.getString(1)), id, id in playlistIds))
                    }
                }
            }
        }
        // File enumeration and sorting must not hold up a lyric commit or a queue save.
        covers.filterTo(entries) {
            val file = runCatching { it.file.canonicalFile }.getOrNull()
            file != null && file.parentFile == coverRoot && file.isFile
        }
        val lyricName = Regex("[a-f0-9]{64}\\.lrc")
        for (file in lyricsDir.listFiles().orEmpty()) {
            if (file.name.matches(lyricName) && file.isFile) entries.add(RemoteCacheEntry(file))
        }
        var total = entries.sumOf { it.file.length() }
        if (total <= RemoteMediaCache.META_MAX_BYTES) return
        // Snapshot access times so playback and prefetch cannot change the order mid-sort.
        val access = entries.associateWith { it.lastAccess() }
        val candidates = entries.sortedWith(compareBy<RemoteCacheEntry> { it.playlist }.thenBy { access[it] })
        val changedTracks = mutableSetOf<Long>()
        synchronized(lock) {
            for (entry in candidates) {
                if (total <= RemoteMediaCache.META_MAX_BYTES) break
                if (entry.lastAccess() != access[entry]) continue
                val size = entry.file.length()
                if (entry.file.delete()) {
                    total -= size
                    entry.coverTrackId?.let(changedTracks::add)
                }
            }
            if (changedTracks.isNotEmpty()) {
                val writable = database.writableDatabase
                writable.beginTransaction()
                try {
                    changedTracks.forEach { trackId ->
                        writable.update("tracks", ContentValues().apply { putNull("cover_path") }, "id = ?", arrayOf(trackId.toString()))
                    }
                    writable.setTransactionSuccessful()
                } finally { writable.endTransaction() }
            }
        }
        if (changedTracks.isNotEmpty()) publish()
    }

    private fun runScan(id: Long, tree: Uri, job: ScanJob) {
        try {
            ensureCurrent(id, job)
            val verifiedStatus = availability(tree)
            job.verifiedStatus = verifiedStatus
            when (verifiedStatus) {
                SourceStatus.PERMISSION_REQUIRED -> throw SecurityException("读取授权已失效")
                SourceStatus.OFFLINE -> throw SourceUnavailable()
                else -> Unit
            }
            updateSource(id, SourceStatus.SCANNING, -1, "正在查找音乐文件…", job, available = true)
            val documents = discover(tree, id, job)
            val volumes = if (tree.scheme == "file" || tree.authority == "com.android.externalstorage.documents") fileVolumes() else emptyList()
            ensureCurrent(id, job)
            val seen = mutableSetOf<Long>()
            var metadataFailures = 0
            var lastProgress = 0L
            documents.forEachIndexed { index, document ->
                ensureCurrent(id, job)
                val (identity, legacyAlias) = documentIdentity(tree, document, volumes)
                val previous = synchronized(lock) {
                    database.readableDatabase.rawQuery("SELECT id, size, modified, cover_path FROM tracks WHERE identity IN (?, ?) ORDER BY CASE WHEN identity = ? THEN 0 ELSE 1 END LIMIT 1",
                        arrayOf(identity, legacyAlias ?: identity, identity)).use {
                        if (!it.moveToFirst()) null else Existing(it.getLong(0), it.getLong(1), it.getLong(2), if (it.isNull(3)) null else it.getString(3))
                    }
                }
                var metadata: Metadata? = null
                if (previous == null || previous.size != document.size || previous.modified != document.modified || (previous.cover != null && !File(previous.cover).isFile)) {
                    try { metadata = readMetadata(document, identity) }
                    catch (e: SecurityException) { throw e }
                    catch (_: Exception) {
                        // A corrupt individual audio file does not invalidate an otherwise completed directory scan.
                        when (availability(tree)) {
                            SourceStatus.PERMISSION_REQUIRED -> throw SecurityException("读取权限已失效")
                            SourceStatus.READY -> Unit
                            else -> throw SourceUnavailable()
                        }
                        metadataFailures++
                        if (previous == null) metadata = fallbackMetadata(document)
                    }
                }
                ensureCurrent(id, job)
                val trackId = synchronized(lock) {
                    ensureCurrent(id, job)
                    val db = database.writableDatabase
                    requireSourceLocked(id)
                    val values = ContentValues().apply {
                        put("identity", identity); put("file_name", document.name); put("mime", document.mime)
                        put("size", document.size); put("modified", document.modified)
                        metadata?.let { put("title", it.title); put("artist", it.artist); put("album", it.album); put("duration", it.duration); put("cover_path", it.cover) }
                    }
                    val existingId = db.rawQuery("SELECT id FROM tracks WHERE identity IN (?, ?) ORDER BY CASE WHEN identity = ? THEN 0 ELSE 1 END LIMIT 1",
                        arrayOf(identity, legacyAlias ?: identity, identity)).use { if (it.moveToFirst()) it.getLong(0) else null }
                    val resolvedId = if (existingId != null) {
                        db.update("tracks", values, "id = ?", arrayOf(existingId.toString())); existingId
                    } else {
                        val fallback = metadata ?: fallbackMetadata(document)
                        values.put("title", fallback.title); values.put("artist", fallback.artist); values.put("album", fallback.album); values.put("duration", fallback.duration)
                        values.put("added_at", System.currentTimeMillis())
                        db.insertOrThrow("tracks", null, values)
                    }
                    db.insertWithOnConflict("source_tracks", null, ContentValues().apply {
                        put("source_id", id); put("track_id", resolvedId); put("uri", document.uri.toString()); put("lyrics_uri", document.lyricsUri?.toString()); put("active", 1)
                    }, SQLiteDatabase.CONFLICT_REPLACE)
                    resolvedId
                }
                seen.add(trackId)
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastProgress > 150 || index == documents.lastIndex) {
                    lastProgress = now
                    updateSource(id, SourceStatus.SCANNING, ((index + 1) * 100 / documents.size.coerceAtLeast(1)), "读取歌曲信息 ${index + 1}/${documents.size}", job)
                }
            }
            ensureCurrent(id, job)
            // Recheck the grant/root before committing absence: failed/cancelled scans keep all old links.
            when (availability(tree)) {
                SourceStatus.PERMISSION_REQUIRED -> throw SecurityException()
                SourceStatus.OFFLINE -> throw SourceUnavailable()
                else -> Unit
            }
            synchronized(lock) {
                ensureCurrent(id, job)
                val db = database.writableDatabase
                db.beginTransaction()
                try {
                    db.execSQL("UPDATE source_tracks SET active = 0 WHERE source_id = ?", arrayOf(id))
                    seen.forEach { db.execSQL("UPDATE source_tracks SET active = 1 WHERE source_id = ? AND track_id = ?", arrayOf(id, it)) }
                    db.update("sources", ContentValues().apply {
                        put("status", SourceStatus.READY.name); put("available", 1); put("progress", -1); put("scanned_at", System.currentTimeMillis())
                        put("detail", "扫描完成 · ${seen.size} 首" + if (metadataFailures > 0) " · $metadataFailures 个文件信息不可读" else "")
                    }, "id = ?", arrayOf(id.toString()))
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                scans.remove(id, job)
            }
            publish()
        } catch (_: ScanCancelled) { /* Explicit cancellation already published; replacement scan owns its state. */ }
        catch (e: Exception) {
            if (!job.cancelled.get() && scans.remove(id, job)) {
                val status = if (e is SecurityException) SourceStatus.PERMISSION_REQUIRED else availability(tree).let {
                    if (it == SourceStatus.READY) SourceStatus.ERROR else it
                }
                updateSource(id, status, -1, when (status) {
                    SourceStatus.PERMISSION_REQUIRED -> "读取授权已失效，请重新授权；已有记录已保留"
                    SourceStatus.OFFLINE -> "U盘或文件夹已断开；已有记录已保留"
                    else -> "扫描未完成；已有记录已保留，请重新扫描"
                })
            }
        }
    }
    private data class Existing(val id: Long, val size: Long, val modified: Long, val cover: String?)

    private fun discover(tree: Uri, sourceId: Long, job: ScanJob): List<Document> {
        if (tree.scheme == "file") return discoverFiles(fileDirectory(tree), sourceId, job)
        val queue = ArrayDeque<String>().apply { add(DocumentsContract.getTreeDocumentId(tree)) }
        val visited = mutableSetOf<String>()
        val found = linkedMapOf<String, Document>()
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        var lastUpdate = 0L
        while (queue.isNotEmpty()) {
            ensureCurrent(sourceId, job)
            val parentId = queue.removeFirst()
            if (!visited.add(parentId)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
            val folderTracks = mutableListOf<Document>()
            val lyrics = mutableMapOf<String, Uri>()
            resolver.query(children, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    ensureCurrent(sourceId, job)
                    val id = cursor.getString(0)
                    val name = cursor.getString(1) ?: "未知文件"
                    val mime = cursor.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) queue.add(id)
                    else {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        val extension = name.substringAfterLast('.', "").lowercase()
                        if (extension == "lrc") lyrics[name.substringBeforeLast('.').lowercase()] = uri
                        else if (extension in setOf("mp3", "m4a", "aac", "flac", "wav", "ogg")) {
                            folderTracks.add(Document(id, name, mime, if (cursor.isNull(3)) -1 else cursor.getLong(3), if (cursor.isNull(4)) 0 else cursor.getLong(4), uri, null))
                        }
                    }
                }
            } ?: throw SourceUnavailable()
            folderTracks.forEach { found[it.id] = it.copy(lyricsUri = lyrics[it.name.substringBeforeLast('.').lowercase()]) }
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastUpdate > 200) {
                lastUpdate = now
                updateSource(sourceId, SourceStatus.SCANNING, -1, "正在查找 · 已发现 ${found.size} 首", job)
            }
        }
        return found.values.toList()
    }

    private fun discoverFiles(root: File, sourceId: Long, job: ScanJob): List<Document> {
        val volumes = fileVolumes()
        val queue = ArrayDeque<File>().apply { add(root) }
        val visited = mutableSetOf<String>()
        val found = linkedMapOf<String, Document>()
        var lastUpdate = 0L
        while (queue.isNotEmpty()) {
            ensureCurrent(sourceId, job)
            val directory = queue.removeFirst().canonicalFile
            if (!isInside(directory, root) || !visited.add(directory.path) || isRestrictedSharedDirectory(directory, volumes)) continue
            // listFiles()==null is a failed enumeration, never a successful empty directory.
            val children = directory.listFiles() ?: when (LocalStorageAccess.statusForDirectory(app, root)) {
                SourceStatus.PERMISSION_REQUIRED -> throw SecurityException("读取权限已失效")
                SourceStatus.OFFLINE -> throw SourceUnavailable()
                else -> throw IOException("无法完整读取文件夹")
            }
            val folderTracks = mutableListOf<Document>()
            val lyrics = mutableMapOf<String, Uri>()
            children.forEach { child ->
                ensureCurrent(sourceId, job)
                val file = child.canonicalFile
                if (!isInside(file, root) || isRestrictedSharedDirectory(file, volumes)) return@forEach
                if (file.isDirectory) queue.add(file)
                else if (file.isFile) {
                    val extension = file.name.substringAfterLast('.', "").lowercase()
                    val uri = Uri.fromFile(file)
                    if (extension == "lrc") lyrics[file.name.substringBeforeLast('.').lowercase()] = uri
                    else audioMimeTypes[extension]?.let { mime ->
                        folderTracks.add(Document(file.path, file.name, mime, file.length(), file.lastModified(), uri, null))
                    }
                } else if (!file.exists()) {
                    // A disappearing entry can indicate an ejected disk or a mid-scan filesystem
                    // change. Preserve the prior index and let a complete retry reconcile it.
                    throw IOException("扫描期间文件夹内容已变化")
                }
            }
            folderTracks.forEach { found[it.id] = it.copy(lyricsUri = lyrics[it.name.substringBeforeLast('.').lowercase()]) }
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastUpdate > 200) {
                lastUpdate = now
                updateSource(sourceId, SourceStatus.SCANNING, -1, "正在查找 · 已发现 ${found.size} 首", job)
            }
        }
        return found.values.toList()
    }

    private fun readMetadata(document: Document, identity: String): Metadata {
        val fallback = fallbackMetadata(document)
        val retriever = MediaMetadataRetriever()
        return try {
            if (document.uri.scheme == "file") retriever.setDataSource(document.uri.path!!)
            else retriever.setDataSource(app, document.uri)
            fun value(key: Int, default: String) = retriever.extractMetadata(key)?.trim()?.takeIf { it.isNotEmpty() } ?: default
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0) ?: 0
            val embedded = retriever.embeddedPicture
            val cover = embedded?.takeIf { it.size <= 12 * 1024 * 1024 }?.let { saveCover(it, identity) }
            Metadata(value(MediaMetadataRetriever.METADATA_KEY_TITLE, fallback.title), value(MediaMetadataRetriever.METADATA_KEY_ARTIST, fallback.artist),
                value(MediaMetadataRetriever.METADATA_KEY_ALBUM, fallback.album), duration, cover)
        } finally { retriever.release() }
    }
    private fun fallbackMetadata(document: Document) = Metadata(document.name.substringBeforeLast('.').ifBlank { document.name }, "未知歌手", "未知专辑", 0, null)
    private fun saveCover(bytes: ByteArray, identity: String): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
        val target = File(coverDir, "$hash.jpg")
        val temporary = File(coverDir, "$hash-${Thread.currentThread().id}.tmp")
        return try {
            if (!temporary.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }) return null
            if (MusicArtworkProvider.publishCover(temporary, target)) target.absolutePath else null
        } finally { bitmap.recycle(); temporary.delete() }
    }

    private fun availability(tree: Uri): SourceStatus {
        if (tree.scheme == "file") return try { LocalStorageAccess.statusForDirectory(app, fileDirectory(tree)) }
            catch (_: SecurityException) { SourceStatus.PERMISSION_REQUIRED }
            catch (_: Exception) { SourceStatus.OFFLINE }
        if (!hasGrant(tree)) return SourceStatus.PERMISSION_REQUIRED
        return try {
            val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            resolver.query(root, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use {
                if (it.moveToFirst()) SourceStatus.READY else SourceStatus.OFFLINE
            } ?: SourceStatus.OFFLINE
        } catch (_: SecurityException) { SourceStatus.PERMISSION_REQUIRED }
        catch (_: FileNotFoundException) { SourceStatus.OFFLINE }
        catch (_: Exception) { SourceStatus.OFFLINE }
    }
    private fun hasGrant(tree: Uri): Boolean = resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }
    private fun describeSource(tree: Uri): Triple<String, String, Boolean> {
        if (tree.scheme == "file") {
            val directory = fileDirectory(tree)
            val storage = LocalStorageAccess.roots(app).filter { isInside(directory, it.directory.canonicalFile) }
                .maxByOrNull { it.directory.canonicalPath.length }
            val removable = storage?.removable == true
            val prefix = if (removable) storage!!.label else if (storage != null) "内置存储" else "文件夹"
            val relative = storage?.directory?.canonicalFile?.let { directory.relativeTo(it).path } ?: directory.path
            return Triple(directory.name.ifBlank { prefix }, if (relative.isBlank()) prefix else "$prefix/$relative", removable)
        }
        val id = DocumentsContract.getTreeDocumentId(tree)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val name = resolver.query(root, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: throw SourceUnavailable()
        val volume = id.substringBefore(':')
        val removable = tree.authority == "com.android.externalstorage.documents" && volume != "primary"
        val prefix = if (removable) "U盘 ($volume)" else if (volume == "primary") "内置存储" else "文件夹"
        val path = id.substringAfter(':', name)
        return Triple(name.ifBlank { prefix }, if (path.isBlank()) prefix else "$prefix/$path", removable)
    }
    private fun releaseGrantIfUnused(uri: Uri) {
        if (uri.scheme == "file") return
        val used = synchronized(lock) { database.readableDatabase.rawQuery("SELECT id FROM sources WHERE tree_uri = ?", arrayOf(uri.toString())).use { it.moveToFirst() } }
        if (!used) runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    private data class FileVolume(val directory: File, val id: String)
    private fun fileVolumes(): List<FileVolume> {
        val primary = Environment.getExternalStorageDirectory().canonicalFile
        val roots = LocalStorageAccess.roots(app).mapNotNull { root ->
            val directory = runCatching { root.directory.canonicalFile }.getOrNull() ?: return@mapNotNull null
            when {
                directory == primary -> FileVolume(directory, "primary")
                root.removable && directory.name.matches(Regex("[A-Za-z0-9-]{1,128}")) -> FileVolume(directory, directory.name)
                else -> null
            }
        }
        return (listOf(FileVolume(primary, "primary")) + roots).distinctBy { it.directory.path }.sortedByDescending { it.directory.path.length }
    }
    private fun fileDirectory(uri: Uri): File {
        require(uri.scheme == "file" && uri.authority.isNullOrEmpty())
        val path = requireNotNull(uri.path)
        require(File(path).isAbsolute)
        return File(path).canonicalFile
    }
    private fun isInside(file: File, directory: File): Boolean = file == directory || file.path.startsWith(directory.path.trimEnd(File.separatorChar) + File.separator)
    private fun isRestrictedSharedDirectory(file: File, volumes: List<FileVolume>): Boolean = volumes.any { volume ->
        if (!isInside(file, volume.directory)) false else {
            val relative = file.relativeTo(volume.directory).path.split(File.separatorChar)
            relative.size >= 2 && relative[0].equals("Android", true) &&
                (relative[1].equals("data", true) || relative[1].equals("obb", true))
        }
    }
    private fun documentIdentity(tree: Uri, document: Document, volumes: List<FileVolume>): Pair<String, String?> {
        val oldIdentity = "${tree.authority}:${document.id}"
        val file = when {
            tree.scheme == "file" -> File(document.id)
            tree.authority == "com.android.externalstorage.documents" && ':' in document.id -> {
                val volumeId = document.id.substringBefore(':')
                val relative = document.id.substringAfter(':')
                val volume = volumes.find { it.id.equals(volumeId, true) }?.directory ?: if (volumeId.matches(Regex("[A-Za-z0-9-]{1,128}"))) File("/storage", volumeId).canonicalFile else null
                volume?.let { root -> File(root, relative).canonicalFile.takeIf { isInside(it, root) } }
            }
            else -> null
        } ?: return oldIdentity to null
        val identity = "file:${file.path}"
        val alias = if (tree.scheme != "file") oldIdentity else volumes.firstOrNull { isInside(file, it.directory) }?.let { volume ->
            "com.android.externalstorage.documents:${volume.id}:${file.relativeTo(volume.directory).path}"
        }
        return identity to alias
    }
    private fun checkedName(name: String): String = name.trim().also { require(it.isNotEmpty() && it.length <= 80) { "歌单名称需为 1–80 个字符" } }
    private fun checkedSourceName(name: String): String = name.trim().also { require(it.isNotEmpty() && it.length <= 80) { "来源名称需为 1–80 个字符" } }
    private fun ensureCurrent(id: Long, job: ScanJob) { if (job.cancelled.get() || scans[id] !== job) throw ScanCancelled() }
    private fun sourceUriLocked(id: Long): String? = database.readableDatabase.rawQuery("SELECT tree_uri FROM sources WHERE id = ?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getString(0) else null }
    private fun requireSourceLocked(id: Long) { if (sourceUriLocked(id) == null) throw ScanCancelled() }
    private fun trackExistsLocked(id: Long): Boolean = database.readableDatabase.rawQuery("SELECT id FROM tracks WHERE id = ?", arrayOf(id.toString())).use { it.moveToFirst() }
    private fun favoriteIdLocked(): Long = database.readableDatabase.rawQuery("SELECT id FROM playlists WHERE favorite = 1", null).use { it.moveToFirst(); it.getLong(0) }
    private fun isFavoriteLocked(id: Long): Boolean = database.readableDatabase.rawQuery("SELECT 1 FROM playlist_tracks pt JOIN playlists p ON p.id = pt.playlist_id WHERE p.favorite = 1 AND pt.track_id = ?", arrayOf(id.toString())).use { it.moveToFirst() }
    private fun updateSource(id: Long, status: SourceStatus, progress: Int, detail: String, job: ScanJob? = null, available: Boolean? = null) {
        synchronized(lock) {
            if (job != null) ensureCurrent(id, job)
            val knownAvailability = available ?: when (status) {
                SourceStatus.READY, SourceStatus.ERROR -> true
                SourceStatus.OFFLINE, SourceStatus.PERMISSION_REQUIRED, SourceStatus.AUTH_REQUIRED -> false
                SourceStatus.SCANNING -> null
            }
            database.writableDatabase.update("sources", ContentValues().apply {
                put("status", status.name); put("progress", progress); put("detail", detail)
                if (knownAvailability != null) put("available", if (knownAvailability) 1 else 0)
            }, "id = ?", arrayOf(id.toString()))
        }
        publish()
    }
    private fun publish() {
        synchronized(lock) { rebuildLocked() }
        main.post { listeners.forEach { it() } }
    }
    private fun rebuildLocked() {
        val db = database.readableDatabase
        val sources = db.rawQuery("SELECT s.*, (SELECT COUNT(*) FROM source_tracks st WHERE st.source_id = s.id AND st.active = 1) AS song_count FROM sources s ORDER BY id", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val kind = SourceKind.entries.firstOrNull { it.name == c.getString(c.getColumnIndexOrThrow("kind")) } ?: SourceKind.LOCAL
                    add(MusicSource(c.getLong(c.getColumnIndexOrThrow("id")), c.getString(c.getColumnIndexOrThrow("tree_uri")),
                        c.getString(c.getColumnIndexOrThrow("name")), c.getString(c.getColumnIndexOrThrow("path")), c.getInt(c.getColumnIndexOrThrow("removable")) == 1,
                        SourceStatus.valueOf(c.getString(c.getColumnIndexOrThrow("status"))), c.getInt(c.getColumnIndexOrThrow("song_count")), c.getInt(c.getColumnIndexOrThrow("progress")),
                        c.getString(c.getColumnIndexOrThrow("detail")), c.getLong(c.getColumnIndexOrThrow("scanned_at")), c.getInt(c.getColumnIndexOrThrow("available")) == 1, kind))
                }
            }
        }
        remoteAuthEntries = sources.filter { it.kind == SourceKind.REMOTE }.map { source ->
            RemoteAuthEntry(source.treeUri, remotePrefs.getString(RemoteLibrary.tokenKey(source.id), null).orEmpty())
        }
        val allTracks = queryTracksLocked("1 = 1", emptyArray())
        val linked = db.rawQuery("SELECT DISTINCT track_id FROM source_tracks", null).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
        val tracks = allTracks.filter { it.id in linked }
        val playlists = db.rawQuery("""SELECT p.id, p.name, s.value,
            (SELECT COUNT(*) FROM playlist_tracks WHERE playlist_id = p.id),
            (SELECT group_concat(art, char(31)) FROM (
                SELECT DISTINCT t.cover_path AS art FROM playlist_tracks pt JOIN tracks t ON t.id = pt.track_id
                WHERE pt.playlist_id = p.id AND t.cover_path IS NOT NULL ORDER BY pt.position LIMIT 4))
            FROM playlists p LEFT JOIN state s ON s.key = 'playlist_updated_' || p.id
            WHERE p.favorite = 0 ORDER BY p.id""", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val covers = c.getString(4)?.split(31.toChar()).orEmpty()
                    add(UserPlaylist(c.getLong(0), c.getString(1), c.getInt(3), covers.firstOrNull(), c.getLong(2), covers))
                }
            }
        }
        tracksById = allTracks.associateBy { it.id }
        favoriteTracks = db.rawQuery("SELECT pt.track_id FROM playlist_tracks pt JOIN playlists p ON p.id = pt.playlist_id WHERE p.favorite = 1", null).use { c -> buildSet { while (c.moveToNext()) add(c.getLong(0)) } }
        library = LibrarySnapshot(sources, tracks, playlists)
    }
    private fun queryTracksLocked(where: String, args: Array<String>): List<Track> {
        val sql = """SELECT t.*, st.uri, st.lyrics_uri, st.active, s.name AS source_name, s.path AS source_path, s.removable AS source_removable, s.available AS source_available, s.kind AS source_kind,
            (SELECT tl.updated_at FROM track_lyrics tl WHERE tl.identity = t.identity) AS matched_lyrics_at
            FROM tracks t LEFT JOIN source_tracks st ON st.track_id = t.id LEFT JOIN sources s ON s.id = st.source_id
            WHERE $where ORDER BY t.title COLLATE NOCASE, t.id,
            CASE WHEN st.active = 1 AND s.available = 1 THEN 0 ELSE 1 END, s.id"""
        val unique = linkedMapOf<Long, Track>()
        database.readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(c.getColumnIndexOrThrow("id"))
                if (unique.containsKey(id)) continue
                fun string(key: String): String? { val i = c.getColumnIndexOrThrow(key); return if (c.isNull(i)) null else c.getString(i) }
                val sourceLabel = string("source_name")?.let { name ->
                    val prefix = when {
                        string("source_kind") == SourceKind.REMOTE.name -> "在线"
                        c.getInt(c.getColumnIndexOrThrow("source_removable")) == 1 -> "U盘"
                        string("source_path")?.startsWith("内置存储") == true -> "内置"
                        else -> "文件夹"
                    }
                    "$prefix · $name"
                } ?: "来源已移除"
                unique[id] = Track(id, string("identity")!!, string("title")!!, string("artist")!!, string("album")!!,
                    c.getLong(c.getColumnIndexOrThrow("duration")), string("file_name")!!, string("uri") ?: "",
                    sourceLabel, c.getInt(c.getColumnIndexOrThrow("active")) == 1 && c.getInt(c.getColumnIndexOrThrow("source_available")) == 1,
                    string("cover_path"), string("lyrics_uri"), string("mime") ?: "",
                    c.getLong(c.getColumnIndexOrThrow("added_at")), c.getLong(c.getColumnIndexOrThrow("play_count")),
                    c.getLong(c.getColumnIndexOrThrow("modified")),
                    if (c.isNull(c.getColumnIndexOrThrow("matched_lyrics_at"))) 0L else c.getLong(c.getColumnIndexOrThrow("matched_lyrics_at")))
            }
        }
        return unique.values.toList()
    }

    private companion object {
        const val SEARCH_DEADLINE_MS = 8_000L
    }
}
