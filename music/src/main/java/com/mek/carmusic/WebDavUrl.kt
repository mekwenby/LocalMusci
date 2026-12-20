package com.mek.carmusic

import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.Locale

/** Pure URL and path rules for WebDAV. No network access happens here. */
internal object WebDavUrl {
    data class Origin(val scheme: String, val host: String, val port: Int)

    fun normalizeBaseUrl(raw: String): String {
        val text = raw.trim()
        require(text.isNotEmpty()) { "请输入 WebDAV 地址" }
        val uri = try { URI(text) } catch (e: Exception) { throw IllegalArgumentException("WebDAV 地址格式不正确", e) }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: throw IllegalArgumentException("WebDAV 地址需要以 https:// 或 http:// 开头")
        require(scheme == "https" || scheme == "http") { "WebDAV 地址需要以 https:// 或 http:// 开头" }
        val host = uri.host?.lowercase(Locale.ROOT)?.let(::bareHost)?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("WebDAV 地址缺少主机名")
        require(uri.rawUserInfo == null) { "请不要把用户名或密码写入地址，分别填写在账号栏" }
        require(uri.rawQuery == null && uri.rawFragment == null) { "WebDAV 地址不能包含查询参数或片段" }
        val port = uri.port
        require(port == -1 || port in 1..65535) { "WebDAV 地址端口无效" }
        val originalPath = uri.rawPath.orEmpty().ifEmpty { "/" }
        require(originalPath.startsWith("/")) { "WebDAV 地址路径格式不正确" }
        require(decodedSegments(originalPath) != null) { "WebDAV 地址路径包含无效字符" }
        // URI.normalize() removes literal dot segments. Encoded traversal was rejected above.
        val normalizedPath = uri.normalize().rawPath.orEmpty().ifEmpty { "/" }
        require(normalizedPath.startsWith("/") && decodedSegments(normalizedPath) != null) { "WebDAV 地址路径格式不正确" }
        val effectivePort = effectivePort(scheme, port)
        val hostPart = if (host.contains(':')) "[$host]" else host
        val portPart = if (port == -1 || effectivePort == defaultPort(scheme)) "" else ":$effectivePort"
        val directoryPath = normalizedPath.trimEnd('/') + "/"
        return "$scheme://$hostPart$portPart$directoryPath"
    }

    private fun bareHost(host: String): String = host.removePrefix("[").removeSuffix("]")

    fun effectivePort(scheme: String, port: Int): Int = when {
        port != -1 -> port
        scheme == "https" -> 443
        else -> 80
    }

    private fun defaultPort(scheme: String): Int = if (scheme == "https") 443 else 80

    fun origin(url: String): Origin? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        val host = uri.host?.lowercase(Locale.ROOT)?.let(::bareHost) ?: return null
        return Origin(scheme, host, effectivePort(scheme, uri.port))
    }

    fun sameOrigin(first: String, second: String): Boolean {
        val a = origin(first) ?: return false
        val b = origin(second) ?: return false
        return a == b
    }

    /** Resolves a server-provided href while refusing other origins, embedded credentials and fragments. */
    fun resolveSameOrigin(baseUrl: String, href: String): String? {
        val base = runCatching { URI(baseUrl) }.getOrNull() ?: return null
        val trimmed = href.trim()
        if (trimmed.isEmpty()) return null
        val target = (runCatching { base.resolve(trimmed) }.getOrNull()
            ?: runCatching { base.resolve(trimmed.replace(" ", "%20")) }.getOrNull())?.normalize() ?: return null
        if (target.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) return null
        if (target.rawUserInfo != null || target.rawFragment != null) return null
        if (target.host.isNullOrEmpty()) return null
        if (!sameOrigin(baseUrl, target.toASCIIString())) return null
        if (decodedSegments(target.rawPath.orEmpty()) == null) return null
        return target.toASCIIString()
    }

    /** Decoded path relative to the mount root. Returns an empty string for the root and null when outside it. */
    fun relativePath(rootUrl: String, targetUrl: String): String? {
        if (!sameOrigin(rootUrl, targetUrl)) return null
        val root = runCatching { URI(rootUrl) }.getOrNull() ?: return null
        val target = runCatching { URI(targetUrl) }.getOrNull() ?: return null
        val rootSegments = pathSegments(root.rawPath.orEmpty()) ?: return null
        val targetSegments = pathSegments(target.rawPath.orEmpty()) ?: return null
        if (targetSegments.size < rootSegments.size) return null
        for (i in rootSegments.indices) if (targetSegments[i] != rootSegments[i]) return null
        return targetSegments.drop(rootSegments.size).joinToString("/")
    }

    fun directoryUrlFor(rootUrl: String, relativePath: String): String {
        val segments = relativePath.split('/').filter { it.isNotEmpty() }
        return rootUrl.trimEnd('/') + "/" + segments.joinToString("/") { encodeSegment(it) } + if (segments.isEmpty()) "" else "/"
    }

    fun parentDirectoryUrl(rootUrl: String, directoryUrl: String): String? {
        val relative = relativePath(rootUrl, directoryUrl) ?: return null
        val parts = relative.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        return directoryUrlFor(rootUrl, parts.dropLast(1).joinToString("/"))
    }

    fun joinRelative(parent: String, name: String): String =
        if (parent.isEmpty()) name else "$parent/$name"

    fun pathSegments(rawPath: String): List<String>? {
        val result = ArrayList<String>()
        for (raw in rawPath.split('/')) {
            if (raw.isEmpty()) continue
            val decoded = percentDecode(raw) ?: return null
            if (decoded.isEmpty() || decoded == "." || decoded == "..") return null
            if (decoded.any { it == '/' || it == '\\' || it == '\u0000' }) return null
            result += decoded
        }
        return result
    }

    private fun decodedSegments(rawPath: String): List<String>? = pathSegments(rawPath)

    fun displayName(path: String): String = path.substringAfterLast('/').ifEmpty { "/" }

    fun encodeSegment(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val output = StringBuilder()
        for (byte in bytes) {
            val c = byte.toInt() and 0xff
            val ch = c.toChar()
            if (ch.isLetterOrDigit() && c < 128 || ch in "-._~") output.append(ch)
            else output.append('%').append(HEX[c shr 4]).append(HEX[c and 0x0f])
        }
        return output.toString()
    }

    private fun percentDecode(raw: String): String? {
        val bytes = ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '%') {
                if (i + 2 >= raw.length) return null
                val hi = hex(raw[i + 1])
                val lo = hex(raw[i + 2])
                if (hi < 0 || lo < 0) return null
                bytes.write((hi shl 4) or lo)
                i += 3
            } else {
                val text = raw.substring(i, i + 1).toByteArray(Charsets.UTF_8)
                bytes.write(text)
                i++
            }
        }
        return runCatching { bytes.toByteArray().toString(Charsets.UTF_8) }.getOrNull()
    }

    private fun hex(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    /** Request target used by HTTP Digest authentication. */
    fun requestTarget(url: String): String {
        val uri = runCatching { URI(url) }.getOrNull() ?: return "/"
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        return if (uri.rawQuery == null) path else "$path?${uri.rawQuery}"
    }

    private val HEX = "0123456789ABCDEF".toCharArray()
}