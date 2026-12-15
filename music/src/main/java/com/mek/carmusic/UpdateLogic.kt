package com.mek.carmusic

import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

internal data class ReleaseAsset(
    val name: String,
    val url: String,
    val size: Long,
    val digest: String?,
)

internal data class UpdateRelease(
    val tag: String,
    val versionName: String,
    val notes: String,
    val apkName: String,
    val apkUrl: String,
    val apkSize: Long,
    val sha256Url: String?,
    val sha256Digest: String?,
)

/** Pure helpers for GitHub release selection, version comparison and checksum checks. */
internal object UpdateLogic {
    private val VERSION_PATTERN = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)$")
    private val ASSET_PATTERN = Regex("^LocalMusic-(\\d+\\.\\d+\\.\\d+)-release\\.apk$")
    private val SHA256_PATTERN = Regex("[a-fA-F0-9]{64}")
    private val HEX_PATTERN = Regex("^[a-fA-F0-9]{64}$")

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

    fun isAllowedAssetUrl(url: String, repo: String, allowNonGitHubHosts: Boolean = false): Boolean {
        if (allowNonGitHubHosts) return url.startsWith("https://") || url.startsWith("http://")
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (host == "github.com") {
            return uri.path.orEmpty().startsWith("/$repo/releases/download/", ignoreCase = true)
        }
        return host == "api.github.com" || host.endsWith(".githubusercontent.com")
    }

    fun selectRelease(
        tag: String,
        draft: Boolean,
        prerelease: Boolean,
        notes: String,
        assets: List<ReleaseAsset>,
        repo: String,
        allowNonGitHubHosts: Boolean = false,
    ): UpdateRelease? {
        if (draft || prerelease) return null
        val version = versionFromTag(tag) ?: return null
        val expectedName = "LocalMusic-$version-release.apk"
        val apk = assets.firstOrNull { it.name == expectedName }
            ?: assets.firstOrNull {
                val match = ASSET_PATTERN.matchEntire(it.name) ?: return@firstOrNull false
                match.groupValues[1] == version
            } ?: return null
        if (!isAllowedAssetUrl(apk.url, repo, allowNonGitHubHosts)) return null
        val checksumAsset = assets.firstOrNull { it.name == "${apk.name}.sha256" }
            ?.takeIf { isAllowedAssetUrl(it.url, repo, allowNonGitHubHosts) }
        val digest = apk.digest
            ?.removePrefix("sha256:")
            ?.takeIf { HEX_PATTERN.matches(it) }
            ?.lowercase(Locale.ROOT)
        return UpdateRelease(
            tag = tag,
            versionName = version,
            notes = notes.trim(),
            apkName = apk.name,
            apkUrl = apk.url,
            apkSize = apk.size,
            sha256Url = checksumAsset?.url,
            sha256Digest = digest,
        )
    }

    fun parseChecksum(text: String): String? = SHA256_PATTERN.find(text)?.value?.lowercase(Locale.ROOT)

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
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