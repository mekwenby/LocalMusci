package com.mek.carmusic

import java.util.Locale

const val EXTRA_OPEN_WEBDAV_DOWNLOADS = "open_webdav_downloads"

enum class WebDavMountStatus { UNCHECKED, READY, AUTH_REQUIRED, CERTIFICATE_REQUIRED, ERROR }
enum class WebDavTaskState { QUEUED, RUNNING, PAUSED, NEEDS_ACTION, DONE, FAILED }
enum class WebDavConflictPolicy { SKIP, RENAME, OVERWRITE }

data class WebDavMount(
    val id: Long,
    val name: String,
    val baseUrl: String,
    val destinationUri: String,
    val destinationLabel: String,
    val destinationSourceId: Long?,
    val allowCleartext: Boolean,
    val certSha256: String?,
    val status: WebDavMountStatus = WebDavMountStatus.UNCHECKED,
    val detail: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

data class WebDavCredentials(val username: String = "", val password: String = "") {
    val usesAuthentication: Boolean get() = username.isNotEmpty() || password.isNotEmpty()
}

data class WebDavCertInfo(
    val subject: String,
    val issuer: String,
    val sha256: String,
    val validFromMs: Long,
    val validToMs: Long,
)

data class WebDavEntry(
    val name: String,
    val path: String,
    val url: String,
    val isDirectory: Boolean,
    val size: Long = -1L,
    val lastModifiedMs: Long = 0L,
    val etag: String? = null,
)

data class WebDavListing(val directoryPath: String, val entries: List<WebDavEntry>)

data class WebDavSelection(
    val url: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long = -1L,
)

data class WebDavPlannedFile(
    val remotePath: String,
    val remoteUrl: String,
    val targetDir: String,
    val fileName: String,
    val expectedSize: Long,
    val overwrite: Boolean,
)

data class WebDavBatchPlan(
    val files: List<WebDavPlannedFile>,
    val skippedConflicts: Int,
    val totalBytes: Long,
    val errors: List<String>,
)

data class WebDavDownload(
    val id: Long,
    val mountId: Long,
    val remotePath: String,
    val remoteUrl: String,
    val targetDir: String,
    val fileName: String,
    val overwrite: Boolean,
    val state: WebDavTaskState,
    val bytesDone: Long,
    val bytesTotal: Long,
    val etag: String?,
    val lastModified: String?,
    val error: String,
    val createdAt: Long,
    val updatedAt: Long,
) {
    val progressPercent: Int
        get() = when {
            state == WebDavTaskState.DONE -> 100
            bytesTotal > 0L -> ((bytesDone.coerceAtLeast(0L) * 100L) / bytesTotal).toInt().coerceIn(0, 100)
            else -> -1
        }
}

data class WebDavDestination(val descriptor: String, val label: String)

enum class WebDavFailureKind { NETWORK, TLS, HTTP, SERVER, INVALID, STORAGE, CANCELLED }

sealed class WebDavResult<out T> {
    data class Success<T>(val value: T) : WebDavResult<T>()
    data class Failure(
        val kind: WebDavFailureKind,
        val message: String,
        val httpCode: Int? = null,
        val retryAfterSeconds: Int? = null,
    ) : WebDavResult<Nothing>()
    data class AuthRequired(val message: String = "WebDAV 拒绝访问，请检查用户名和密码") : WebDavResult<Nothing>()
    data class CertificateRequired(
        val info: WebDavCertInfo? = null,
        val changed: Boolean = false,
        val message: String = "需要确认服务器证书",
    ) : WebDavResult<Nothing>()
}

sealed class WebDavOpenResult {
    data class Stream(
        val stream: WebDavStream,
    ) : WebDavOpenResult()
    data object RangeNotSatisfiable : WebDavOpenResult()
    data class FailureResult(val result: WebDavResult<Nothing>) : WebDavOpenResult()
}

data class WebDavStream(
    val input: java.io.InputStream,
    val closeable: java.io.Closeable,
    val httpCode: Int,
    val rangeStart: Long,
    val rangeTotal: Long,
    val contentLength: Long,
    val etag: String?,
    val lastModified: String?,
)

fun WebDavCertInfo.fingerprintText(): String = sha256.uppercase(Locale.ROOT).chunked(2).joinToString(":")