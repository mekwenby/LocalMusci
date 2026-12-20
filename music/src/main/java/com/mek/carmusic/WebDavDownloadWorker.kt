package com.mek.carmusic

import android.content.Context
import java.io.IOException

internal enum class TransferOutcomeKind { DONE, PAUSED, CANCELLED, NEEDS_ACTION, FAILED }

internal data class TransferOutcome(
    val kind: TransferOutcomeKind,
    val message: String = "",
    val bytesDone: Long,
    val bytesTotal: Long,
    val etag: String?,
    val lastModified: String?,
)

/** Executes one queued task. Network streams go straight to a sibling temporary file, never to the final name. */
internal class WebDavDownloadWorker(
    context: Context,
    private val manager: WebDavManager,
    private val onProgress: (WebDavDownload, Long, Long) -> Unit = { _, _, _ -> },
) {
    private val app = context.applicationContext

    fun run(task: WebDavDownload): TransferOutcome {
        val mount = manager.mount(task.mountId)
            ?: return outcome(TransferOutcomeKind.FAILED, "挂载已被移除", task.bytesDone, task.bytesTotal, task.etag, task.lastModified)
        val config = try {
            WebDavConnectionConfig(mount.baseUrl, manager.credentials(task.mountId), mount.allowCleartext, mount.certSha256)
        } catch (e: Exception) {
            return outcome(TransferOutcomeKind.FAILED, e.message ?: "挂载配置无效", task.bytesDone, task.bytesTotal, task.etag, task.lastModified)
        }
        var bytesDone = task.bytesDone.coerceAtLeast(0L)
        var bytesTotal = task.bytesTotal
        var etag = task.etag
        var lastModified = task.lastModified
        var attempt = 0
        val session = try { WebDavSession(config) } catch (e: Exception) {
            return outcome(TransferOutcomeKind.FAILED, e.message ?: "挂载配置无效", bytesDone, bytesTotal, etag, lastModified)
        }
        session.use {
            while (attempt < MAX_ATTEMPTS) {
                controlOutcome(task.id, bytesDone, bytesTotal, etag, lastModified)?.let { return it }
                attempt++
                val folder = try { LocalFolderSession.open(app, mount.destinationUri) }
                catch (e: Exception) {
                    return outcome(TransferOutcomeKind.NEEDS_ACTION, "下载目录无效，请重新选择", bytesDone, bytesTotal, etag, lastModified)
                }
                val result = try {
                    attemptOnce(task, folder, session, bytesDone, bytesTotal, etag, lastModified)
                } catch (e: Exception) {
                    Attempt.Stop(TransferOutcomeKind.FAILED, "下载失败：${e.message ?: "未知错误"}", bytesDone, bytesTotal, etag, lastModified)
                } finally {
                    runCatching { folder.close() }
                }
                when (result) {
                    is Attempt.Done -> return outcome(TransferOutcomeKind.DONE, "", result.bytesDone, result.bytesTotal, result.etag, result.lastModified)
                    is Attempt.Stop -> return outcome(result.kind, result.message, result.bytesDone, result.bytesTotal, result.etag, result.lastModified)
                    is Attempt.Retry -> {
                        bytesDone = result.bytesDone
                        bytesTotal = result.bytesTotal
                        etag = result.etag
                        lastModified = result.lastModified
                        if (attempt >= MAX_ATTEMPTS) return outcome(TransferOutcomeKind.FAILED, result.message, bytesDone, bytesTotal, etag, lastModified)
                        if (!waitBeforeRetry(task.id, result.delayMs)) {
                            controlOutcome(task.id, bytesDone, bytesTotal, etag, lastModified)?.let { return it }
                        }
                    }
                }
            }
        }
        return outcome(TransferOutcomeKind.FAILED, "下载未完成", bytesDone, bytesTotal, etag, lastModified)
    }

    private fun attemptOnce(
        task: WebDavDownload,
        folder: LocalFolderSession,
        session: WebDavSession,
        initialBytes: Long,
        initialTotal: Long,
        initialEtag: String?,
        initialLastModified: String?,
    ): Attempt {
        var bytesDone = initialBytes
        var bytesTotal = initialTotal
        var etag = initialEtag
        var lastModified = initialLastModified
        if (!folder.available()) {
            return Attempt.Stop(TransferOutcomeKind.NEEDS_ACTION, "下载目录不可用，请检查存储权限或 U 盘连接", bytesDone, bytesTotal, etag, lastModified)
        }
        controlOutcome(task.id, bytesDone, bytesTotal, etag, lastModified)?.let { return it.toAttempt() }

        var offset = 0L
        if (bytesDone > 0L && folder.supportsRandomAccess() && ifRangeValue(etag, lastModified) != null) {
            val partLength = folder.partLength(task.targetDir, task.fileName)
            if (partLength == bytesDone) offset = bytesDone else {
                folder.discardPart(task.targetDir, task.fileName)
                bytesDone = 0L
                manager.updateProgress(task.id, 0L, bytesTotal, etag, lastModified)
            }
        } else if (bytesDone > 0L) {
            folder.discardPart(task.targetDir, task.fileName)
            bytesDone = 0L
            manager.updateProgress(task.id, 0L, bytesTotal, etag, lastModified)
        }
        val validator = if (offset > 0L) ifRangeValue(etag, lastModified) else null
        val opened = session.openDownload(task.remoteUrl, offset, validator)
        val stream = when (opened) {
            is WebDavOpenResult.Stream -> opened.stream
            WebDavOpenResult.RangeNotSatisfiable -> {
                folder.discardPart(task.targetDir, task.fileName)
                bytesDone = 0L
                manager.updateProgress(task.id, 0L, -1L, null, null)
                return Attempt.Retry("服务器要求重新下载", 0L, -1L, null, null, 0L)
            }
            is WebDavOpenResult.FailureResult -> return failureAttempt(opened.result, bytesDone, bytesTotal, etag, lastModified)
        }
        var closeStream = true
        try {
            controlOutcome(task.id, bytesDone, bytesTotal, etag, lastModified)?.let { return it.toAttempt() }
            var append = offset > 0L && stream.httpCode == 206
            if (stream.httpCode == 200) {
                offset = 0L
                bytesDone = 0L
                append = false
            } else if (stream.httpCode == 206 && stream.rangeStart != offset) {
                folder.discardPart(task.targetDir, task.fileName)
                return Attempt.Retry("服务器返回的续传范围不一致", 0L, -1L, etag, lastModified, 0L)
            }
            val total = when {
                stream.rangeTotal >= 0L -> stream.rangeTotal
                stream.httpCode == 206 -> -1L
                stream.contentLength >= 0L -> stream.contentLength
                else -> -1L
            }
            bytesTotal = total
            etag = stream.etag ?: etag
            lastModified = stream.lastModified ?: lastModified
            manager.updateProgress(task.id, offset, total, etag, lastModified)
            onProgress(task, offset, total)

            val output = try {
                folder.openPart(task.targetDir, task.fileName, append, offset)
            } catch (e: IllegalArgumentException) {
                folder.discardPart(task.targetDir, task.fileName)
                return Attempt.Retry("续传临时文件不一致，将重新下载", 0L, -1L, etag, lastModified, 0L)
            } catch (e: Exception) {
                return Attempt.Stop(TransferOutcomeKind.NEEDS_ACTION, "无法写入下载目录：${e.message ?: "请检查存储权限或剩余空间"}", bytesDone, bytesTotal, etag, lastModified)
            }
            var written = offset
            var readFailure: IOException? = null
            var localFailure: IOException? = null
            try {
                output.use { out ->
                    stream.input.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var lastReport = 0L
                        while (true) {
                            val control = controlOutcome(task.id, written, bytesTotal, etag, lastModified)
                            if (control != null) return control.toAttempt()
                            val read = try { input.read(buffer) } catch (e: IOException) { readFailure = e; break }
                            if (read < 0) break
                            try { out.write(buffer, 0, read) } catch (e: IOException) { localFailure = e; break }
                            written += read
                            val now = System.currentTimeMillis()
                            if (now - lastReport >= 400L) {
                                lastReport = now
                                manager.updateProgress(task.id, written, bytesTotal, etag, lastModified)
                                onProgress(task, written, bytesTotal)
                            }
                        }
                    }
                    if (readFailure == null && localFailure == null) {
                        try { out.flush() } catch (e: IOException) { localFailure = e }
                    }
                }
            } catch (e: IOException) {
                if (localFailure == null) localFailure = e else readFailure = e
            } finally {
                streamingClose(closeStream, stream)
                closeStream = false
            }
            manager.updateProgress(task.id, written, bytesTotal, etag, lastModified)
            onProgress(task, written, bytesTotal)
            controlOutcome(task.id, written, bytesTotal, etag, lastModified)?.let { return it.toAttempt() }
            localFailure?.let {
                return Attempt.Stop(TransferOutcomeKind.NEEDS_ACTION, "保存文件失败：${it.message ?: "存储空间可能不足"}", written, bytesTotal, etag, lastModified)
            }
            readFailure?.let {
                return Attempt.Retry("网络连接中断，正在重试", written, bytesTotal, etag, lastModified, 1500L)
            }
            if (bytesTotal >= 0L && written != bytesTotal) {
                if (written > bytesTotal) return Attempt.Stop(TransferOutcomeKind.FAILED, "服务器返回的文件大小不一致", written, bytesTotal, etag, lastModified)
                return Attempt.Retry("下载未完成，正在继续", written, bytesTotal, etag, lastModified, 1500L)
            }
            try {
                folder.commit(task.targetDir, task.fileName, task.overwrite)
            } catch (e: Exception) {
                return Attempt.Stop(TransferOutcomeKind.FAILED, "保存文件失败：${e.message ?: "请检查下载目录"}", written, bytesTotal, etag, lastModified)
            }
            return Attempt.Done(written, if (bytesTotal >= 0L) bytesTotal else written, etag, lastModified)
        } finally {
            if (closeStream) runCatching { stream.input.close() }
            if (closeStream) runCatching { stream.closeable.close() }
        }
    }

    private fun streamingClose(close: Boolean, stream: WebDavStream) {
        if (!close) return
        runCatching { stream.input.close() }
        runCatching { stream.closeable.close() }
    }

    private fun failureAttempt(
        result: WebDavResult<Nothing>,
        bytesDone: Long,
        bytesTotal: Long,
        etag: String?,
        lastModified: String?,
    ): Attempt = when (result) {
        is WebDavResult.AuthRequired -> Attempt.Stop(TransferOutcomeKind.NEEDS_ACTION, "认证失败，请更新挂载的账号或密码", bytesDone, bytesTotal, etag, lastModified)
        is WebDavResult.CertificateRequired -> Attempt.Stop(TransferOutcomeKind.NEEDS_ACTION, "服务器证书需要重新确认，请编辑挂载并测试连接", bytesDone, bytesTotal, etag, lastModified)
        is WebDavResult.Failure -> {
            val transient = result.kind in setOf(WebDavFailureKind.NETWORK, WebDavFailureKind.SERVER) ||
                result.httpCode == 429 || result.httpCode == 503
            when {
                transient -> Attempt.Retry(result.message, bytesDone, bytesTotal, etag, lastModified, (result.retryAfterSeconds ?: 2).toLong() * 1000L)
                result.httpCode == 403 -> Attempt.Stop(TransferOutcomeKind.NEEDS_ACTION, result.message, bytesDone, bytesTotal, etag, lastModified)
                result.kind == WebDavFailureKind.TLS -> Attempt.Stop(TransferOutcomeKind.NEEDS_ACTION, result.message, bytesDone, bytesTotal, etag, lastModified)
                result.kind == WebDavFailureKind.STORAGE -> Attempt.Stop(TransferOutcomeKind.NEEDS_ACTION, result.message, bytesDone, bytesTotal, etag, lastModified)
                else -> Attempt.Stop(TransferOutcomeKind.FAILED, result.message, bytesDone, bytesTotal, etag, lastModified)
            }
        }
        is WebDavResult.Success -> Attempt.Retry("下载响应无效", bytesDone, bytesTotal, etag, lastModified, 1000L)
    }

    private fun controlOutcome(id: Long, bytesDone: Long, bytesTotal: Long, etag: String?, lastModified: String?): TransferOutcome? =
        when (manager.controlFor(id)) {
            WebDavManager.WebDavControl.PAUSE -> TransferOutcome(TransferOutcomeKind.PAUSED, "已暂停", bytesDone, bytesTotal, etag, lastModified)
            WebDavManager.WebDavControl.CANCEL -> TransferOutcome(TransferOutcomeKind.CANCELLED, "已取消", bytesDone, bytesTotal, etag, lastModified)
            null -> null
        }

    private fun waitBeforeRetry(taskId: Long, delayMs: Long): Boolean {
        var remaining = delayMs.coerceAtLeast(0L)
        while (remaining > 0L) {
            if (manager.controlFor(taskId) != null) return false
            Thread.sleep(minOf(200L, remaining))
            remaining -= 200L
        }
        return manager.controlFor(taskId) == null
    }

    private fun ifRangeValue(etag: String?, lastModified: String?): String? =
        etag?.takeIf { it.isNotBlank() && !it.startsWith("W/", ignoreCase = true) } ?: lastModified?.takeIf { it.isNotBlank() }

    private fun outcome(kind: TransferOutcomeKind, message: String, done: Long, total: Long, etag: String?, lastModified: String?): TransferOutcome =
        TransferOutcome(kind, message, done.coerceAtLeast(0L), total, etag, lastModified)

    private sealed class Attempt {
        data class Done(val bytesDone: Long, val bytesTotal: Long, val etag: String?, val lastModified: String?) : Attempt()
        data class Stop(val kind: TransferOutcomeKind, val message: String, val bytesDone: Long, val bytesTotal: Long, val etag: String?, val lastModified: String?) : Attempt()
        data class Retry(val message: String, val bytesDone: Long, val bytesTotal: Long, val etag: String?, val lastModified: String?, val delayMs: Long) : Attempt()
    }

    private fun TransferOutcome.toAttempt(): Attempt =
        Attempt.Stop(kind, message, bytesDone, bytesTotal, etag, lastModified)

    private companion object {
        const val MAX_ATTEMPTS = 3
    }
}