package com.mek.carmusic

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Checks GitHub Releases for a newer signed APK, downloads and verifies it, then hands it to
 * PackageInstaller with the user confirmation step. Only GitHub hosts are contacted.
 */
internal class UpdateManager(
    context: Context,
    private val repo: String = BuildConfig.UPDATE_REPO,
    private val apiBaseUrl: String = "https://api.github.com",
    private val allowNonGitHubHosts: Boolean = false,
) {
    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "localmusic-update").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var activeConnection: HttpURLConnection? = null
    @Volatile private var closed = false

    sealed class CheckResult {
        data class Available(val release: UpdateRelease) : CheckResult()
        data class UpToDate(val versionName: String) : CheckResult()
        data class Failure(val message: String) : CheckResult()
    }

    sealed class DownloadResult {
        data class Ready(val file: File, val release: UpdateRelease) : DownloadResult()
        data class Failure(val message: String) : DownloadResult()
    }

    sealed class InstallResult {
        object Started : InstallResult()
        object NeedsPermission : InstallResult()
        data class Failure(val message: String) : InstallResult()
    }

    private class UpdateException(message: String) : Exception(message)

    private val updateDir: File get() = File(appContext.cacheDir, "updates")
    private val normalizedApiBase = apiBaseUrl.trimEnd('/')
    private val repoPattern = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")

    fun checkForUpdate(callback: (CheckResult) -> Unit) {
        if (!repoConfigured()) {
            post { callback(CheckResult.Failure("未配置更新仓库，请在构建时设置 UPDATE_REPO")) }
            return
        }
        execute {
            val result = try {
                fetchLatest()
            } catch (error: Exception) {
                CheckResult.Failure(describe(error))
            }
            post { callback(result) }
        }
    }

    fun downloadUpdate(
        release: UpdateRelease,
        onProgress: (Int) -> Unit,
        callback: (DownloadResult) -> Unit,
    ) {
        if (!repoConfigured()) {
            post { callback(DownloadResult.Failure("未配置更新仓库，请在构建时设置 UPDATE_REPO")) }
            return
        }
        execute {
            val directory = updateDir
            val target = File(directory, release.apkName)
            val part = File(directory, release.apkName + ".part")
            val result = try {
                if (!directory.exists() && !directory.mkdirs()) throw UpdateException("无法创建更新缓存目录")
                part.delete()
                val expected = resolveChecksum(release)
                val connection = getFollowing(release.apkUrl, "application/octet-stream")
                try {
                    val code = connection.responseCode
                    if (code != HttpURLConnection.HTTP_OK) throw UpdateException(httpErrorMessage(code))
                    val total = if (release.apkSize > 0) release.apkSize else connection.contentLengthLong
                    val digest = MessageDigest.getInstance("SHA-256")
                    var lastPercent = -1
                    connection.inputStream.use { input ->
                        part.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var downloaded = 0L
                            while (true) {
                                if (closed) throw UpdateException("更新已取消")
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                downloaded += read
                                if (downloaded > MAX_APK_BYTES) throw UpdateException("更新包过大，已取消下载")
                                if (total > 0) {
                                    val percent = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                    if (percent != lastPercent) {
                                        lastPercent = percent
                                        post { onProgress(percent) }
                                    }
                                }
                            }
                        }
                    }
                    val actual = hex(digest.digest())
                    if (!actual.equals(expected, ignoreCase = true)) {
                        throw UpdateException("更新包校验失败，请重试")
                    }
                    val archive = archiveInfo(part) ?: throw UpdateException("更新包无法解析，已取消下载")
                    UpdateLogic.validateInstalledApk(
                        archive.packageName,
                        archive.longVersionCode,
                        appContext.packageName,
                        BuildConfig.VERSION_CODE.toLong(),
                    )?.let { throw UpdateException(it) }
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        part.copyTo(target, overwrite = true)
                        part.delete()
                    }
                    directory.listFiles()?.forEach { stale ->
                        if (stale != target && !stale.name.startsWith(target.name)) stale.delete()
                    }
                    DownloadResult.Ready(target, release)
                } finally {
                    connection.disconnect()
                    if (activeConnection === connection) activeConnection = null
                }
            } catch (error: Exception) {
                part.delete()
                DownloadResult.Failure(describe(error))
            }
            post { callback(result) }
        }
    }

    fun install(apkFile: File, callback: (InstallResult) -> Unit) {
        execute {
            val result = try {
                if (!apkFile.isFile) throw UpdateException("更新包已不存在，请重新下载")
                if (!appContext.packageManager.canRequestPackageInstalls()) {
                    InstallResult.NeedsPermission
                } else {
                    val installer = appContext.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                    }
                    val size = apkFile.length()
                    if (size > 0) params.setSize(size)
                    val sessionId = installer.createSession(params)
                    val session = installer.openSession(sessionId)
                    try {
                        session.openWrite("base.apk", 0, size).use { output ->
                            apkFile.inputStream().use { input -> input.copyTo(output) }
                            session.fsync(output)
                        }
                        val intent = Intent(appContext, UpdateInstallReceiver::class.java)
                            .setAction(UpdateInstallReceiver.ACTION_INSTALL)
                        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                        val pendingIntent = PendingIntent.getBroadcast(appContext, sessionId, intent, flags)
                        session.commit(pendingIntent.intentSender)
                    } finally {
                        session.close()
                    }
                    InstallResult.Started
                }
            } catch (error: Exception) {
                InstallResult.Failure(describeInstall(error))
            }
            post { callback(result) }
        }
    }

    fun close() {
        closed = true
        activeConnection?.disconnect()
        activeConnection = null
        executor.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }

    private fun repoConfigured(): Boolean =
        repoPattern.matches(repo) && !repo.startsWith("OWNER/", ignoreCase = true)

    private fun fetchLatest(): CheckResult {
        val url = "$normalizedApiBase/repos/$repo/releases/latest"
        val connection = getFollowing(url, "application/vnd.github+json")
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw UpdateException(httpErrorMessage(code))
            val body = readText(connection.inputStream, 1024 * 1024L)
            val json = JSONObject(body)
            val tag = json.optString("tag_name")
            val draft = json.optBoolean("draft", false)
            val prerelease = json.optBoolean("prerelease", false)
            val notes = json.optString("body")
            if (draft || prerelease) throw UpdateException("最新版本为预发布版本，暂不提供更新")
            val assetsJson = json.optJSONArray("assets") ?: JSONArray()
            val assets = ArrayList<ReleaseAsset>()
            for (index in 0 until assetsJson.length()) {
                val asset = assetsJson.optJSONObject(index) ?: continue
                val digest = if (asset.isNull("digest")) null else asset.optString("digest")
                assets += ReleaseAsset(
                    name = asset.optString("name"),
                    url = asset.optString("browser_download_url"),
                    size = asset.optLong("size", -1L),
                    digest = digest,
                )
            }
            val release = UpdateLogic.selectRelease(
                tag = tag,
                draft = false,
                prerelease = false,
                notes = notes,
                assets = assets,
                repo = repo,
                allowNonGitHubHosts = allowNonGitHubHosts,
            ) ?: throw UpdateException("发布中缺少可用的更新包")
            val current = BuildConfig.VERSION_NAME
            if (!UpdateLogic.isNewer(release.versionName, current)) return CheckResult.UpToDate(current)
            return CheckResult.Available(release)
        } finally {
            connection.disconnect()
            if (activeConnection === connection) activeConnection = null
        }
    }

    private fun resolveChecksum(release: UpdateRelease): String {
        val remote = release.sha256Url?.let { url ->
            val connection = getFollowing(url, "application/octet-stream")
            try {
                val code = connection.responseCode
                if (code != HttpURLConnection.HTTP_OK) throw UpdateException(httpErrorMessage(code))
                UpdateLogic.parseChecksum(readText(connection.inputStream, 4096L))
            } finally {
                connection.disconnect()
                if (activeConnection === connection) activeConnection = null
            }
        }
        return remote ?: release.sha256Digest ?: throw UpdateException("更新包缺少校验信息，已取消下载")
    }

    private fun getFollowing(url: String, accept: String): HttpURLConnection {
        var current = url
        repeat(MAX_REDIRECTS) {
            if (!isAllowedUrl(current)) throw UpdateException("更新资源地址不安全，已取消")
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "LocalMusic/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", accept)
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            activeConnection = connection
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (activeConnection === connection) activeConnection = null
                if (location.isNullOrBlank()) throw UpdateException("更新服务器返回了无效重定向")
                current = URL(URL(current), location).toString()
                return@repeat
            }
            return connection
        }
        throw UpdateException("更新服务器重定向次数过多")
    }

    private fun isAllowedUrl(url: String): Boolean {
        if (url.startsWith("$normalizedApiBase/")) return true
        return UpdateLogic.isAllowedAssetUrl(url, repo, allowNonGitHubHosts)
    }

    private fun readText(input: InputStream, limit: Long): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0L
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > limit) throw UpdateException("更新服务器响应过大")
                output.write(buffer, 0, read)
            }
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun archiveInfo(file: File): PackageInfo? {
        val manager = appContext.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            manager.getPackageArchiveInfo(file.absolutePath, 0)
        }
    }

    private fun describe(error: Throwable): String = when (error) {
        is UpdateException -> error.message ?: "更新失败，请稍后重试"
        is SocketTimeoutException -> "连接更新服务器超时，请稍后重试"
        is UnknownHostException, is ConnectException -> "无法连接更新服务器，请检查网络后重试"
        is JSONException -> "更新信息格式异常，请稍后重试"
        is SecurityException -> "系统拒绝了更新请求"
        is IOException -> "无法连接更新服务器，请检查网络后重试"
        else -> "更新失败，请稍后重试"
    }

    private fun describeInstall(error: Throwable): String = when (error) {
        is UpdateException -> error.message ?: "无法安装更新"
        is SecurityException -> "没有安装权限，请允许本应用安装未知应用"
        else -> "无法启动系统安装，请稍后重试"
    }

    private fun httpErrorMessage(code: Int): String = when (code) {
        403, 429 -> "请求过于频繁，请稍后再试"
        404 -> "尚未发布可用版本"
        in 500..599 -> "更新服务器暂时不可用，请稍后重试"
        else -> "更新服务器返回错误（$code）"
    }

    private fun execute(block: () -> Unit) {
        if (closed) return
        runCatching { executor.execute { if (!closed) block() } }
    }

    private fun post(block: () -> Unit) {
        if (closed) return
        main.post { if (!closed) block() }
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val MAX_REDIRECTS = 5
        private const val MAX_APK_BYTES = 200L * 1024 * 1024
    }
}