package com.mek.carmusic

import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

internal data class RemoteTrackEntry(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val mime: String,
    val size: Long,
    val url: String,
    val coverUrl: String?,
    val lyricsUrl: String?,
    val updatedAt: Long,
)

internal data class RemoteIndex(
    val version: Int,
    val name: String,
    val updatedAt: Long,
    val tracks: List<RemoteTrackEntry>,
)

internal enum class RemoteFailureKind { NETWORK, SERVER, HTTP, INVALID }

internal sealed class RemoteFetchResult {
    data class NotModified(val etag: String?, val lastModified: String?) : RemoteFetchResult()
    data class Success(val data: ByteArray, val etag: String?, val lastModified: String?) : RemoteFetchResult()
    data class AuthRequired(val code: Int) : RemoteFetchResult()
    data class Failure(val kind: RemoteFailureKind, val message: String) : RemoteFetchResult()
}

/** Pure helpers for online-library URLs, index parsing, identity and status handling. */
internal object RemoteLibrary {
    const val MAX_INDEX_BYTES = 2 * 1024 * 1024
    const val MAX_LYRICS_BYTES = 2 * 1024 * 1024
    const val MAX_COVER_BYTES = 4 * 1024 * 1024
    const val TOKEN_PREFS = "music_remote"
    const val IDENTITY_PREFIX = "remote:"

    private val TRACK_ID = Regex("^[A-Za-z0-9._-]{1,128}$")

    fun tokenKey(sourceId: Long): String = "token_$sourceId"

    fun normalizeToken(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }

    fun authHeaders(token: String?): Map<String, String> =
        normalizeToken(token)?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()

    fun isLocalTestHost(host: String?): Boolean {
        val value = host?.lowercase(Locale.ROOT) ?: return false
        return value == "127.0.0.1" || value == "localhost" || value == "::1" || value == "[::1]"
    }

    private fun isAllowedScheme(scheme: String?, host: String?, allowLocalHttp: Boolean): Boolean {
        if (scheme.equals("https", ignoreCase = true)) return true
        return allowLocalHttp && scheme.equals("http", ignoreCase = true) && isLocalTestHost(host)
    }

    private fun effectivePort(scheme: String, port: Int): Int = when {
        port != -1 -> port
        scheme.equals("https", ignoreCase = true) -> 443
        else -> 80
    }

    private fun buildUrl(scheme: String, host: String, port: Int, path: String, query: String? = null): String {
        val hostPart = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val defaultPort = if (scheme.equals("https", ignoreCase = true)) 443 else 80
        val portPart = if (port == defaultPort) "" else ":$port"
        val queryPart = if (query == null) "" else "?$query"
        return "$scheme://$hostPart$portPart$path$queryPart"
    }

    fun normalizeIndexUrl(raw: String, allowLocalHttp: Boolean = false): String {
        val text = raw.trim()
        require(text.isNotEmpty()) { "请输入在线音乐库索引地址" }
        val uri = try { URI(text) } catch (e: Exception) { throw IllegalArgumentException("索引地址格式不正确", e) }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
            ?: throw IllegalArgumentException("索引地址需要以 https:// 开头")
        val host = uri.host?.lowercase(Locale.ROOT)
            ?: throw IllegalArgumentException("索引地址缺少主机名")
        require(uri.userInfo == null) { "索引地址不能包含用户名或密码" }
        require(uri.rawQuery == null && uri.rawFragment == null) { "索引地址不能包含查询参数或片段，令牌请填写在令牌栏" }
        require(isAllowedScheme(scheme, host, allowLocalHttp)) {
            if (allowLocalHttp) "索引地址必须使用 https://（仅测试环境可使用本机 http://）" else "索引地址必须使用 https://"
        }
        val port = effectivePort(scheme, uri.port)
        require(uri.port == -1 || uri.port in 1..65535) { "索引地址端口无效" }
        val path = try { uri.normalize().path } catch (e: Exception) { throw IllegalArgumentException("索引地址路径格式不正确", e) }
            ?.takeIf { it.isNotEmpty() } ?: "/"
        require(path.startsWith("/")) { "索引地址路径格式不正确" }
        return buildUrl(scheme, host, port, path)
    }

    private fun originKey(uri: URI): Triple<String, String, Int>? {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        return Triple(scheme, host, effectivePort(scheme, uri.port))
    }

    fun resolveResourceUrl(indexUrl: String, resource: String, allowLocalHttp: Boolean = false): String {
        val base = try { URI(indexUrl) } catch (e: Exception) { throw IllegalArgumentException("索引地址格式不正确", e) }
        val resourceText = resource.trim()
        require(resourceText.isNotEmpty()) { "资源地址为空" }
        val relative = try { URI(resourceText) } catch (e: Exception) { throw IllegalArgumentException("资源地址格式不正确", e) }
        val resolved = try { base.resolve(relative).normalize() } catch (e: Exception) { throw IllegalArgumentException("资源地址格式不正确", e) }
        val scheme = resolved.scheme?.lowercase(Locale.ROOT) ?: throw IllegalArgumentException("资源地址缺少协议")
        val host = resolved.host?.lowercase(Locale.ROOT) ?: throw IllegalArgumentException("资源地址缺少主机名")
        require(resolved.userInfo == null) { "资源地址不能包含用户名或密码" }
        require(resolved.rawFragment == null) { "资源地址不能包含片段" }
        require(isAllowedScheme(scheme, host, allowLocalHttp)) { "在线音乐资源必须使用 https://" }
        val baseOrigin = originKey(base) ?: throw IllegalArgumentException("索引地址格式不正确")
        val resourceOrigin = originKey(resolved) ?: throw IllegalArgumentException("资源地址格式不正确")
        require(baseOrigin == resourceOrigin) { "在线音乐资源必须与索引地址同源" }
        val path = resolved.path?.takeIf { it.isNotEmpty() } ?: "/"
        require(path.startsWith("/")) { "资源地址路径格式不正确" }
        return buildUrl(scheme, host, resourceOrigin.third, path, resolved.rawQuery)
    }

    fun trackIdentity(indexUrl: String, trackId: String): String = "$IDENTITY_PREFIX$indexUrl:$trackId"

    fun isRemoteIdentity(identity: String?): Boolean = identity?.startsWith(IDENTITY_PREFIX) == true

    fun isRemoteTrack(track: Track): Boolean = isRemoteIdentity(track.identity) ||
        track.contentUri.startsWith("http://", ignoreCase = true) || track.contentUri.startsWith("https://", ignoreCase = true)

    fun isHttpUrl(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

    private fun baseDirectoryPath(indexUrl: String): String {
        val path = runCatching { URI(indexUrl).path }.getOrNull().orEmpty()
        val slash = path.lastIndexOf('/')
        return if (slash < 0) "/" else path.substring(0, slash + 1)
    }

    /** True when the resource URL belongs to the same origin and under the index URL's directory. */
    fun matchesRemoteBase(indexUrl: String, resourceUrl: String): Boolean {
        val index = runCatching { URI(indexUrl) }.getOrNull() ?: return false
        val resource = runCatching { URI(resourceUrl) }.getOrNull() ?: return false
        val indexOrigin = originKey(index) ?: return false
        val resourceOrigin = originKey(resource) ?: return false
        if (indexOrigin != resourceOrigin) return false
        val prefix = baseDirectoryPath(indexUrl)
        val path = resource.path ?: return false
        return path.startsWith(prefix)
    }

    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun guessMime(url: String): String {
        val path = runCatching { URI(url).path }.getOrNull().orEmpty()
        val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "ogg", "opus" -> "audio/ogg"
            else -> "audio/mpeg"
        }
    }

    fun parseIndex(json: String, indexUrl: String, allowLocalHttp: Boolean = false): RemoteIndex {
        require(json.toByteArray(Charsets.UTF_8).size <= MAX_INDEX_BYTES) { "在线音乐库索引文件过大" }
        val root = try { JSONObject(json) } catch (e: JSONException) { throw IllegalArgumentException("在线音乐库索引不是有效的 JSON", e) }
        val version = root.optInt("version", 0)
        require(version == 1) { "不支持的在线音乐库索引版本" }
        val tracksArray = root.optJSONArray("tracks") ?: throw IllegalArgumentException("在线音乐库索引缺少歌曲列表")
        val seen = HashSet<String>()
        val tracks = ArrayList<RemoteTrackEntry>(tracksArray.length())
        for (i in 0 until tracksArray.length()) {
            val item = tracksArray.optJSONObject(i) ?: throw IllegalArgumentException("在线音乐库索引第 ${i + 1} 首歌曲格式错误")
            val id = item.optString("id").trim()
            require(TRACK_ID.matches(id)) { "在线音乐库索引第 ${i + 1} 首歌曲的 id 无效" }
            require(seen.add(id)) { "在线音乐库索引存在重复的歌曲 id: $id" }
            val rawUrl = item.optString("url").trim()
            require(rawUrl.isNotEmpty()) { "歌曲 $id 缺少音频地址" }
            val url = resolveResourceUrl(indexUrl, rawUrl, allowLocalHttp)
            val coverUrl = item.optString("coverUrl").trim().takeIf { it.isNotEmpty() }
                ?.let { resolveResourceUrl(indexUrl, it, allowLocalHttp) }
            val lyricsUrl = item.optString("lyricsUrl").trim().takeIf { it.isNotEmpty() }
                ?.let { resolveResourceUrl(indexUrl, it, allowLocalHttp) }
            val title = item.optString("title").trim().ifEmpty { "未知曲目" }
            val artist = item.optString("artist").trim().ifEmpty { "未知歌手" }
            val album = item.optString("album").trim().ifEmpty { "未知专辑" }
            val mime = item.optString("mime").trim().ifEmpty { guessMime(url) }
            tracks += RemoteTrackEntry(
                id = id,
                title = title,
                artist = artist,
                album = album,
                durationMs = item.optLong("durationMs", 0L).coerceAtLeast(0L),
                mime = mime,
                size = item.optLong("size", 0L).coerceAtLeast(0L),
                url = url,
                coverUrl = coverUrl,
                lyricsUrl = lyricsUrl,
                updatedAt = item.optLong("updatedAt", 0L).coerceAtLeast(0L),
            )
        }
        return RemoteIndex(
            version = version,
            name = root.optString("name").trim(),
            updatedAt = root.optLong("updatedAt", 0L).coerceAtLeast(0L),
            tracks = tracks,
        )
    }

    fun httpFailure(code: Int): RemoteFetchResult.Failure = when {
        code == 404 -> RemoteFetchResult.Failure(RemoteFailureKind.HTTP, "在线音乐库地址不存在 (404)")
        code in 500..599 -> RemoteFetchResult.Failure(RemoteFailureKind.SERVER, "在线音乐库服务器错误 ($code)")
        else -> RemoteFetchResult.Failure(RemoteFailureKind.HTTP, "在线音乐库请求失败 ($code)")
    }
}