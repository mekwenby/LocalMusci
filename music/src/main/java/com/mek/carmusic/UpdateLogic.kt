package com.mek.carmusic

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

internal data class UpdateRelease(
    val versionName: String,
    val notes: String,
    val apkName: String,
    val apkUrl: String,
    val apkSize: Long = 0L,
    val md5Digest: String,
    val forceUpdate: Boolean = false,
)

/** Pure helpers for the OSS hot-update manifest, version comparison and checksum checks. */
internal object UpdateLogic {
    private val VERSION_PATTERN = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)$")
    private val MD5_PATTERN = Regex("^[a-fA-F0-9]{32}$")
    private val LOCAL_HOSTS = setOf("127.0.0.1", "localhost", "::1")

    fun parseVersion(text: String): IntArray? {
        val match = VERSION_PATTERN.matchEntire(text.trim()) ?: return null
        return intArrayOf(
            match.groupValues[1].toInt(),
            match.groupValues[2].toInt(),
            match.groupValues[3].toInt(),
        )
    }

    fun versionFromTag(tag: String): String? {
        val version = parseVersion(tag) ?: return null
        return "${version[0]}.${version[1]}.${version[2]}"
    }

    fun isNewer(candidate: String, current: String): Boolean {
        val newer = parseVersion(candidate) ?: return false
        val older = parseVersion(current) ?: return false
        for (index in 0..2) {
            if (newer[index] != older[index]) return newer[index] > older[index]
        }
        return false
    }

    /** HTTPS is required for update resources; only DEBUG may opt into loopback HTTP tests. */
    fun isAllowedUpdateUrl(url: String, allowLocalHttp: Boolean = false): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (uri.userInfo != null || uri.rawFragment != null) return false
        if (scheme == "https") return true
        return allowLocalHttp && scheme == "http" && host in LOCAL_HOSTS
    }

    fun parseMd5(text: String): String? {
        val value = text.trim()
        return if (MD5_PATTERN.matches(value)) value.lowercase(Locale.ROOT) else null
    }

    /**
     * Parses the hot-update manifest:
     * `{"version":"2.6.2","url":"https://...apk","md5":"...","releaseNotes":"...","forceUpdate":false}`
     */
    fun parseManifest(json: String, allowLocalHttp: Boolean = false): UpdateRelease {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw IllegalArgumentException("更新清单不是有效的 JSON", e)
        }
        val versionText = text(root, "version")
        val version = versionFromTag(versionText)
            ?: throw IllegalArgumentException("更新清单 version 无效")
        val url = text(root, "url")
        if (url.isEmpty()) throw IllegalArgumentException("更新清单缺少下载地址 url")
        if (!isAllowedUpdateUrl(url, allowLocalHttp)) throw IllegalArgumentException("下载地址必须使用 https://")
        val md5Text = text(root, "md5")
        if (md5Text.isEmpty()) throw IllegalArgumentException("更新清单缺少 md5 校验值")
        val md5 = parseMd5(md5Text) ?: throw IllegalArgumentException("更新清单 md5 格式无效")
        val notes = text(root, "releaseNotes")
        val forceUpdate = !root.isNull("forceUpdate") && root.optBoolean("forceUpdate", false)
        return UpdateRelease(
            versionName = version,
            notes = notes,
            apkName = apkFileName(url, version),
            apkUrl = url,
            apkSize = 0L,
            md5Digest = md5,
            forceUpdate = forceUpdate,
        )
    }

    private fun text(root: JSONObject, key: String): String =
        if (root.isNull(key)) "" else root.optString(key).trim()

    private fun apkFileName(url: String, version: String): String {
        val segment = runCatching { URI(url).rawPath }.getOrNull().orEmpty().substringAfterLast('/')
        val safe = segment.takeIf { name ->
            name.endsWith(".apk", ignoreCase = true) &&
                name.length <= 100 &&
                name.all { it.isLetterOrDigit() || it in "._-" } &&
                !name.startsWith(".")
        }
        return safe ?: "LocalMusic-$version.apk"
    }

    fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun md5Hex(file: File): String {
        val digest = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun validateInstalledApk(
        packageName: String?,
        versionCode: Long,
        expectedPackage: String,
        currentVersionCode: Long,
    ): String? {
        if (packageName != expectedPackage) return "更新包不是本应用，已取消安装"
        if (versionCode <= currentVersionCode) return "更新包版本不高于当前版本，已取消安装"
        return null
    }

    fun formatSize(bytes: Long): String =
        if (bytes <= 0L) "" else String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
}
