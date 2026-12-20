package com.mek.carmusic

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Owns WebDAV mounts, browsing and download tasks. It never creates library tracks: completed files
 * are handed to the ordinary local scanner through their target MusicSource.
 */
class WebDavManager internal constructor(context: Context, private val repository: MusicRepository) {
    private val app = context.applicationContext
    private val database get() = repository.database
    private val credentialStore = WebDavCredentialStore(app)
    private val lock = Any()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val completionIo = Executors.newSingleThreadExecutor()
    private val controls = ConcurrentHashMap<Long, WebDavControl>()
    private val dirtySources = Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())
    private val notifyLock = Any()
    private var lastNotify = 0L

    internal enum class WebDavControl { PAUSE, CANCEL }

    init {
        synchronized(lock) {
            database.writableDatabase.execSQL(
                "UPDATE webdav_downloads SET state = 'PAUSED', error = ?, updated_at = ? WHERE state IN ('QUEUED', 'RUNNING')",
                arrayOf("应用上次退出时下载已暂停，可手动继续", System.currentTimeMillis()),
            )
        }
    }

    fun addListener(listener: () -> Unit) { listeners += listener }
    fun removeListener(listener: () -> Unit) { listeners -= listener }

    fun mounts(): List<WebDavMount> = database.readableDatabase.rawQuery(
        "SELECT id, name, base_url, destination_uri, destination_label, destination_source_id, allow_cleartext, cert_sha256, status, detail, created_at, updated_at FROM webdav_mounts ORDER BY id",
        null,
    ).use { cursor ->
        val result = ArrayList<WebDavMount>()
        while (cursor.moveToNext()) result += readMount(cursor)
        result
    }

    fun mount(id: Long): WebDavMount? = database.readableDatabase.rawQuery(
        "SELECT id, name, base_url, destination_uri, destination_label, destination_source_id, allow_cleartext, cert_sha256, status, detail, created_at, updated_at FROM webdav_mounts WHERE id = ?",
        arrayOf(id.toString()),
    ).use { cursor -> if (cursor.moveToFirst()) readMount(cursor) else null }

    fun credentials(mountId: Long): WebDavCredentials = credentialStore.load(mountId)

    fun tasks(): List<WebDavDownload> = database.readableDatabase.rawQuery(
        """SELECT id, mount_id, remote_path, remote_url, target_dir, file_name, overwrite, state, bytes_done, bytes_total, etag, last_modified, error, created_at, updated_at
           FROM webdav_downloads ORDER BY
           CASE state WHEN 'RUNNING' THEN 0 WHEN 'QUEUED' THEN 1 WHEN 'PAUSED' THEN 2 WHEN 'NEEDS_ACTION' THEN 3 WHEN 'FAILED' THEN 4 ELSE 5 END,
           id DESC""",
        null,
    ).use { cursor ->
        val result = ArrayList<WebDavDownload>()
        while (cursor.moveToNext()) {
            val state = WebDavTaskState.entries.firstOrNull { it.name == cursor.getString(7) } ?: WebDavTaskState.FAILED
            result += WebDavDownload(
                id = cursor.getLong(0),
                mountId = cursor.getLong(1),
                remotePath = cursor.getString(2),
                remoteUrl = cursor.getString(3),
                targetDir = cursor.getString(4),
                fileName = cursor.getString(5),
                overwrite = cursor.getInt(6) != 0,
                state = state,
                bytesDone = cursor.getLong(8),
                bytesTotal = cursor.getLong(9),
                etag = if (cursor.isNull(10)) null else cursor.getString(10),
                lastModified = if (cursor.isNull(11)) null else cursor.getString(11),
                error = cursor.getString(12),
                createdAt = cursor.getLong(13),
                updatedAt = cursor.getLong(14),
            )
        }
        result
    }

    fun saveMount(
        existingId: Long?,
        name: String,
        rawUrl: String,
        credentials: WebDavCredentials,
        destination: WebDavDestination,
        allowCleartext: Boolean,
        certSha256: String?,
    ): Long {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "请输入挂载名称" }
        require(cleanName.length <= 80) { "挂载名称最多 80 个字符" }
        require(credentials.username.length <= 256 && credentials.password.length <= 1024) { "账号或密码过长" }
        val url = WebDavUrl.normalizeBaseUrl(rawUrl)
        val scheme = WebDavUrl.origin(url)?.scheme
        require(scheme == "https" || allowCleartext) { "http:// 地址需要明确允许明文连接" }
        val pin = normalizeWebDavPin(certSha256)
        LocalFolderAccess.probeWritable(app, destination.descriptor).getOrElse { error ->
            throw IllegalArgumentException("下载目录不可写：${error.message ?: "请检查存储权限或设备连接"}", error)
        }
        val sourceId = ensureDestinationSource(destination)
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("name", cleanName)
            put("base_url", url)
            put("destination_uri", destination.descriptor)
            put("destination_label", destination.label)
            put("destination_source_id", sourceId)
            put("allow_cleartext", if (allowCleartext) 1 else 0)
            if (pin == null) putNull("cert_sha256") else put("cert_sha256", pin)
            put("status", WebDavMountStatus.UNCHECKED.name)
            put("detail", "等待测试连接")
            put("updated_at", now)
        }
        val id = synchronized(lock) {
            val db = database.writableDatabase
            if (existingId == null) {
                values.put("created_at", now)
                db.insertOrThrow("webdav_mounts", null, values)
            } else {
                val updated = db.update("webdav_mounts", values, "id = ?", arrayOf(existingId.toString()))
                require(updated > 0) { "挂载已被移除" }
                existingId
            }
        }
        credentialStore.save(id, credentials)
        publish(true)
        return id
    }

    private fun ensureDestinationSource(destination: WebDavDestination): Long {
        val uri = Uri.parse(destination.descriptor)
        if (uri.scheme == "content") {
            runCatching {
                app.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
        repository.snapshot().sources.firstOrNull { it.treeUri == destination.descriptor }?.let { return it.id }
        return when (uri.scheme) {
            "file" -> repository.addFileSource(File(requireNotNull(uri.path) { "下载目录路径无效" }))
            "content" -> repository.addSource(uri, writable = true)
            else -> throw IllegalArgumentException("不支持的下载目录")
        }
    }

    fun removeMount(id: Long) {
        val running = taskIdsForMount(id, setOf(WebDavTaskState.RUNNING.name))
        running.forEach { controls[it] = WebDavControl.CANCEL }
        val destinationUri = mount(id)?.destinationUri
        val partials = partialTasksForMount(id)
        synchronized(lock) {
            database.writableDatabase.delete("webdav_mounts", "id = ?", arrayOf(id.toString()))
        }
        credentialStore.remove(id)
        if (destinationUri != null && partials.isNotEmpty()) {
            completionIo.execute {
                runCatching {
                    LocalFolderAccess.open(app, destinationUri).use { folder ->
                        partials.forEach { folder.discardPart(it.targetDir, it.fileName) }
                    }
                }
            }
        }
        publish(true)
    }

    private fun partialTasksForMount(mountId: Long): List<WebDavDownload> =
        database.readableDatabase.rawQuery(
            "SELECT target_dir, file_name FROM webdav_downloads WHERE mount_id = ? AND state != 'DONE'",
            arrayOf(mountId.toString()),
        ).use { cursor ->
            val result = ArrayList<WebDavDownload>()
            while (cursor.moveToNext()) {
                result += WebDavDownload(0, mountId, "", "", cursor.getString(0), cursor.getString(1), false, WebDavTaskState.PAUSED, 0, -1, null, null, "", 0, 0)
            }
            result
        }

    internal fun discardPartialFile(task: WebDavDownload) {
        completionIo.execute {
            runCatching {
                val mount = mount(task.mountId) ?: return@runCatching
                LocalFolderAccess.open(app, mount.destinationUri).use { it.discardPart(task.targetDir, task.fileName) }
            }
        }
    }

    private fun taskIdsForMount(mountId: Long, states: Set<String>): List<Long> {
        if (states.isEmpty()) return emptyList()
        val placeholders = states.joinToString(",") { "?" }
        val args = arrayOf(mountId.toString()) + states.toTypedArray()
        return database.readableDatabase.rawQuery(
            "SELECT id FROM webdav_downloads WHERE mount_id = ? AND state IN ($placeholders)",
            args,
        ).use { cursor ->
            val ids = ArrayList<Long>()
            while (cursor.moveToNext()) ids += cursor.getLong(0)
            ids
        }
    }

    fun updateCertificate(mountId: Long, sha256: String) {
        val pin = normalizeWebDavPin(sha256) ?: return
        synchronized(lock) {
            database.writableDatabase.update(
                "webdav_mounts",
                ContentValues().apply {
                    put("cert_sha256", pin)
                    put("status", WebDavMountStatus.UNCHECKED.name)
                    put("detail", "已确认新证书，等待连接")
                    put("updated_at", System.currentTimeMillis())
                },
                "id = ?", arrayOf(mountId.toString()),
            )
        }
        publish(true)
    }

    fun testConnection(
        rawUrl: String,
        credentials: WebDavCredentials,
        allowCleartext: Boolean,
        certSha256: String?,
    ): WebDavResult<WebDavListing> = try {
        val url = WebDavUrl.normalizeBaseUrl(rawUrl)
        val config = WebDavConnectionConfig(url, credentials, allowCleartext, normalizeWebDavPin(certSha256))
        WebDavSession(config).use { it.list(url) }
    } catch (e: Exception) {
        WebDavResult.Failure(WebDavFailureKind.INVALID, e.message ?: "WebDAV 地址无效")
    }

    fun listDirectory(mountId: Long, directoryUrl: String? = null): WebDavResult<WebDavListing> {
        val mount = mount(mountId) ?: return WebDavResult.Failure(WebDavFailureKind.INVALID, "挂载已被移除")
        val creds = credentials(mountId)
        val config = WebDavConnectionConfig(mount.baseUrl, creds, mount.allowCleartext, mount.certSha256)
        val result = try {
            WebDavSession(config).use { it.list(directoryUrl ?: mount.baseUrl) }
        } catch (e: Exception) {
            WebDavResult.Failure(WebDavFailureKind.INVALID, e.message ?: "无法连接 WebDAV")
        }
        synchronized(lock) {
            val (status, detail) = when (result) {
                is WebDavResult.Success -> WebDavMountStatus.READY to "连接正常 · ${result.value.entries.size} 项"
                is WebDavResult.AuthRequired -> WebDavMountStatus.AUTH_REQUIRED to result.message
                is WebDavResult.CertificateRequired -> WebDavMountStatus.CERTIFICATE_REQUIRED to "需要确认服务器证书"
                is WebDavResult.Failure -> WebDavMountStatus.ERROR to result.message
            }
            database.writableDatabase.update(
                "webdav_mounts",
                ContentValues().apply { put("status", status.name); put("detail", detail); put("updated_at", System.currentTimeMillis()) },
                "id = ?", arrayOf(mountId.toString()),
            )
        }
        publish(true)
        return result
    }

    fun probeCertificate(rawUrl: String): WebDavCertInfo? = try {
        val url = WebDavUrl.normalizeBaseUrl(rawUrl)
        WebDavSession.probeCertificate(WebDavConnectionConfig(url, WebDavCredentials(), true, null))
    } catch (_: Exception) { null }

    private class PlanAbort(val result: WebDavResult<Nothing>) : Exception()

    fun planBatch(
        mountId: Long,
        selections: List<WebDavSelection>,
        policy: WebDavConflictPolicy,
        onProgress: (Int) -> Unit = {},
    ): WebDavResult<WebDavBatchPlan> {
        val mount = mount(mountId) ?: return WebDavResult.Failure(WebDavFailureKind.INVALID, "挂载已被移除")
        require(selections.isNotEmpty()) { "请选择要下载的文件或文件夹" }
        val config = WebDavConnectionConfig(mount.baseUrl, credentials(mountId), mount.allowCleartext, mount.certSha256)
        val found = LinkedHashMap<String, WebDavEntry>()
        val errors = ArrayList<String>()
        try {
            WebDavSession(config).use { session ->
                val visited = HashSet<String>()
                fun walk(entry: WebDavEntry, depth: Int) {
                    if (depth > MAX_DEPTH) {
                        errors += "${entry.name}：文件夹层级过深，已跳过"
                        return
                    }
                    if (!entry.isDirectory) {
                        if (found.size >= MAX_FILES) throw PlanAbort(WebDavResult.Failure(WebDavFailureKind.INVALID, "一次最多下载 $MAX_FILES 个文件，请缩小选择范围"))
                        found.putIfAbsent(entry.url, entry)
                        if (found.size % 16 == 0) onProgress(found.size)
                        return
                    }
                    val directoryUrl = directoryUrl(entry.url)
                    if (!visited.add(directoryUrl)) return
                    when (val listed = session.list(directoryUrl)) {
                        is WebDavResult.Success -> {
                            for (child in listed.value.entries) {
                                if (child.isDirectory) walk(child, depth + 1)
                                else {
                                    if (found.size >= MAX_FILES) throw PlanAbort(WebDavResult.Failure(WebDavFailureKind.INVALID, "一次最多下载 $MAX_FILES 个文件，请缩小选择范围"))
                                    found.putIfAbsent(child.url, child)
                                    if (found.size % 16 == 0) onProgress(found.size)
                                }
                            }
                            onProgress(found.size)
                        }
                        is WebDavResult.AuthRequired -> throw PlanAbort(listed)
                        is WebDavResult.CertificateRequired -> throw PlanAbort(listed)
                        is WebDavResult.Failure -> errors += "${entry.name}：${listed.message}"
                    }
                }
                for (selection in selections) {
                    val entry = WebDavEntry(
                        name = WebDavUrl.displayName(selection.path),
                        path = selection.path,
                        url = selection.url,
                        isDirectory = selection.isDirectory,
                        size = selection.size.coerceAtLeast(-1L),
                    )
                    walk(entry, 0)
                }
            }
        } catch (abort: PlanAbort) {
            return abort.result
        } catch (e: Exception) {
            return WebDavResult.Failure(WebDavFailureKind.INVALID, e.message ?: "统计待下载文件失败")
        }
        if (found.isEmpty()) {
            val message = errors.firstOrNull() ?: "所选位置没有可下载的文件"
            return WebDavResult.Failure(WebDavFailureKind.INVALID, message)
        }
        val folder = LocalFolderSession.open(app, mount.destinationUri)
        if (!folder.available()) {
            folder.close()
            return WebDavResult.Failure(WebDavFailureKind.STORAGE, "下载目录不可用，请检查存储权限或 U 盘连接")
        }
        try {
            val used = HashSet<String>()
            for (task in pendingTasksForMount(mountId)) used += targetKey(task.targetDir, task.fileName)
            val planned = ArrayList<WebDavPlannedFile>()
            var skipped = 0
            var total = 0L
            for (entry in found.values.sortedBy { it.path }) {
                val target = WebDavPaths.targetForRemotePath(entry.path)
                if (target == null) {
                    errors += "${entry.name}：文件名无效，已跳过"
                    continue
                }
                val (directories, originalName) = target
                val targetDirectory = directories.joinToString("/")
                fun conflict(candidate: String) = folder.exists(targetDirectory, candidate) || targetKey(targetDirectory, candidate) in used
                var name = originalName
                var overwrite = false
                when (policy) {
                    WebDavConflictPolicy.SKIP -> if (conflict(name)) { skipped++; continue }
                    WebDavConflictPolicy.RENAME -> if (conflict(name)) name = WebDavPaths.uniqueName(name, ::conflict)
                    WebDavConflictPolicy.OVERWRITE -> overwrite = true
                }
                used += targetKey(targetDirectory, name)
                planned += WebDavPlannedFile(entry.path, entry.url, targetDirectory, name, entry.size.coerceAtLeast(-1L), overwrite)
                if (entry.size > 0L) total += entry.size
            }
            return WebDavResult.Success(WebDavBatchPlan(planned, skipped, total, errors))
        } finally {
            folder.close()
        }
    }

    private fun pendingTasksForMount(mountId: Long): List<WebDavDownload> =
        database.readableDatabase.rawQuery(
            "SELECT target_dir, file_name FROM webdav_downloads WHERE mount_id = ? AND state != 'DONE'",
            arrayOf(mountId.toString()),
        ).use { cursor ->
            val result = ArrayList<WebDavDownload>()
            while (cursor.moveToNext()) {
                result += WebDavDownload(0, mountId, "", "", cursor.getString(0), cursor.getString(1), false, WebDavTaskState.QUEUED, 0, -1, null, null, "", 0, 0)
            }
            result
        }

    private fun targetKey(targetDirectory: String, fileName: String): String = "$targetDirectory\u0000$fileName"

    private fun directoryUrl(url: String): String = if (url.endsWith('/')) url else "$url/"

    fun enqueuePlan(mountId: Long, plan: WebDavBatchPlan): Int {
        if (plan.files.isEmpty()) return 0
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val db = database.writableDatabase
            db.beginTransaction()
            try {
                for (file in plan.files) {
                    db.insertOrThrow("webdav_downloads", null, ContentValues().apply {
                        put("mount_id", mountId)
                        put("remote_path", file.remotePath)
                        put("remote_url", file.remoteUrl)
                        put("target_dir", file.targetDir)
                        put("file_name", file.fileName)
                        put("overwrite", if (file.overwrite) 1 else 0)
                        put("state", WebDavTaskState.QUEUED.name)
                        put("bytes_done", 0L)
                        put("bytes_total", if (file.expectedSize > 0L) file.expectedSize else -1L)
                        put("error", "")
                        put("created_at", now)
                        put("updated_at", now)
                    })
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        publish(true)
        return plan.files.size
    }

    fun startDownloads() {
        val intent = Intent(app, WebDavDownloadService::class.java).setAction(WebDavDownloadService.ACTION_START)
        app.startForegroundService(intent)
    }

    internal fun takeNextQueued(): WebDavDownload? = synchronized(lock) {
        val db = database.writableDatabase
        val next = db.rawQuery(
            "SELECT id FROM webdav_downloads WHERE state = 'QUEUED' ORDER BY id LIMIT 1", null,
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null } ?: return null
        val changed = db.update(
            "webdav_downloads",
            ContentValues().apply { put("state", WebDavTaskState.RUNNING.name); put("error", ""); put("updated_at", System.currentTimeMillis()) },
            "id = ? AND state = 'QUEUED'", arrayOf(next.toString()),
        )
        if (changed == 0) return null
        task(next)?.copy(state = WebDavTaskState.RUNNING)
    }

    internal fun task(id: Long): WebDavDownload? = database.readableDatabase.rawQuery(
        """SELECT id, mount_id, remote_path, remote_url, target_dir, file_name, overwrite, state, bytes_done, bytes_total, etag, last_modified, error, created_at, updated_at
           FROM webdav_downloads WHERE id = ?""",
        arrayOf(id.toString()),
    ).use { cursor ->
        if (!cursor.moveToFirst()) return null
        val state = WebDavTaskState.entries.firstOrNull { it.name == cursor.getString(7) } ?: WebDavTaskState.FAILED
        WebDavDownload(
            cursor.getLong(0), cursor.getLong(1), cursor.getString(2), cursor.getString(3), cursor.getString(4), cursor.getString(5),
            cursor.getInt(6) != 0, state, cursor.getLong(8), cursor.getLong(9),
            if (cursor.isNull(10)) null else cursor.getString(10), if (cursor.isNull(11)) null else cursor.getString(11),
            cursor.getString(12), cursor.getLong(13), cursor.getLong(14),
        )
    }

    internal fun controlFor(id: Long): WebDavControl? = controls[id]

    internal fun updateProgress(id: Long, bytesDone: Long, bytesTotal: Long, etag: String?, lastModified: String?) {
        synchronized(lock) {
            database.writableDatabase.update(
                "webdav_downloads",
                ContentValues().apply {
                    put("bytes_done", bytesDone.coerceAtLeast(0L))
                    if (bytesTotal > 0L) put("bytes_total", bytesTotal)
                    if (etag != null) put("etag", etag)
                    if (lastModified != null) put("last_modified", lastModified)
                    put("updated_at", System.currentTimeMillis())
                },
                "id = ? AND state = 'RUNNING'", arrayOf(id.toString()),
            )
        }
        publish(false)
    }

    internal fun finishTask(
        id: Long,
        mountId: Long,
        state: WebDavTaskState,
        error: String,
        bytesDone: Long,
        bytesTotal: Long,
        etag: String?,
        lastModified: String?,
    ) {
        controls.remove(id)
        synchronized(lock) {
            val values = ContentValues().apply {
                put("state", state.name)
                put("error", error)
                put("bytes_done", bytesDone.coerceAtLeast(0L))
                if (bytesTotal > 0L) put("bytes_total", bytesTotal)
                if (etag != null) put("etag", etag)
                if (lastModified != null) put("last_modified", lastModified)
                put("updated_at", System.currentTimeMillis())
            }
            database.writableDatabase.update("webdav_downloads", values, "id = ?", arrayOf(id.toString()))
            if (state == WebDavTaskState.DONE) {
                database.readableDatabase.rawQuery("SELECT destination_source_id FROM webdav_mounts WHERE id = ?", arrayOf(mountId.toString())).use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) dirtySources += cursor.getLong(0)
                }
            }
        }
        publish(true)
    }

    internal fun deleteTaskRecord(id: Long) {
        controls.remove(id)
        synchronized(lock) { database.writableDatabase.delete("webdav_downloads", "id = ?", arrayOf(id.toString())) }
        publish(true)
    }

    internal fun flushCompletedScans() {
        if (dirtySources.isEmpty()) return
        val ids = dirtySources.toList()
        dirtySources.clear()
        for (id in ids) repository.scanSource(id)
    }

    fun requestPause(id: Long) {
        synchronized(lock) {
            val current = task(id) ?: return
            if (current.state == WebDavTaskState.RUNNING) controls[id] = WebDavControl.PAUSE
            else if (current.state == WebDavTaskState.QUEUED) {
                database.writableDatabase.update(
                    "webdav_downloads",
                    ContentValues().apply { put("state", WebDavTaskState.PAUSED.name); put("updated_at", System.currentTimeMillis()) },
                    "id = ? AND state = 'QUEUED'", arrayOf(id.toString()),
                )
            } else return
        }
        publish(true)
    }

    fun resumeTask(id: Long) {
        synchronized(lock) {
            val current = task(id) ?: return
            if (current.state !in setOf(WebDavTaskState.PAUSED, WebDavTaskState.NEEDS_ACTION, WebDavTaskState.FAILED)) return
            controls.remove(id)
            database.writableDatabase.update(
                "webdav_downloads",
                ContentValues().apply { put("state", WebDavTaskState.QUEUED.name); put("error", ""); put("updated_at", System.currentTimeMillis()) },
                "id = ?", arrayOf(id.toString()),
            )
        }
        publish(true)
    }

    fun requestCancel(id: Long) {
        var cleanup: WebDavDownload? = null
        synchronized(lock) {
            val current = task(id) ?: return
            if (current.state == WebDavTaskState.RUNNING) {
                controls[id] = WebDavControl.CANCEL
            } else {
                database.writableDatabase.delete("webdav_downloads", "id = ?", arrayOf(id.toString()))
                controls.remove(id)
                cleanup = current
            }
        }
        publish(true)
        cleanup?.let { removed ->
            completionIo.execute {
                runCatching {
                    val mount = mount(removed.mountId) ?: return@runCatching
                    LocalFolderSession.open(app, mount.destinationUri).use { it.discardPart(removed.targetDir, removed.fileName) }
                }
            }
        }
    }

    fun pauseAll() {
        synchronized(lock) {
            val db = database.writableDatabase
            db.update(
                "webdav_downloads",
                ContentValues().apply { put("state", WebDavTaskState.PAUSED.name); put("updated_at", System.currentTimeMillis()) },
                "state = 'QUEUED'", null,
            )
            db.rawQuery("SELECT id FROM webdav_downloads WHERE state = 'RUNNING'", null).use { cursor ->
                while (cursor.moveToNext()) controls[cursor.getLong(0)] = WebDavControl.PAUSE
            }
        }
        publish(true)
    }

    fun clearFinished() {
        synchronized(lock) { database.writableDatabase.delete("webdav_downloads", "state = 'DONE'", null) }
        publish(true)
    }

    internal fun hasPendingWork(): Boolean = database.readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM webdav_downloads WHERE state IN ('QUEUED', 'RUNNING')", null,
    ).use { cursor -> cursor.moveToFirst() && cursor.getLong(0) > 0L }

    internal fun runningTask(): WebDavDownload? = database.readableDatabase.rawQuery(
        "SELECT id FROM webdav_downloads WHERE state = 'RUNNING' ORDER BY id LIMIT 1", null,
    ).use { cursor -> if (cursor.moveToFirst()) task(cursor.getLong(0)) else null }

    private fun publish(force: Boolean) {
        val now = System.currentTimeMillis()
        val allowed = synchronized(notifyLock) {
            if (!force && now - lastNotify < PROGRESS_NOTIFY_MS) false else { lastNotify = now; true }
        }
        if (!allowed) return
        main.post { listeners.forEach { listener -> runCatching { listener() } } }
    }

    private fun readMount(cursor: Cursor): WebDavMount = WebDavMount(
        id = cursor.getLong(0),
        name = cursor.getString(1),
        baseUrl = cursor.getString(2),
        destinationUri = cursor.getString(3),
        destinationLabel = cursor.getString(4),
        destinationSourceId = if (cursor.isNull(5)) null else cursor.getLong(5),
        allowCleartext = cursor.getInt(6) != 0,
        certSha256 = if (cursor.isNull(7)) null else cursor.getString(7),
        status = WebDavMountStatus.entries.firstOrNull { it.name == cursor.getString(8) } ?: WebDavMountStatus.UNCHECKED,
        detail = cursor.getString(9),
        createdAt = cursor.getLong(10),
        updatedAt = cursor.getLong(11),
    )

    private companion object {
        const val MAX_FILES = 20_000
        const val MAX_DEPTH = 64
        const val PROGRESS_NOTIFY_MS = 500L
    }
}