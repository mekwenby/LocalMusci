package com.mek.carmusic

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Locale

internal sealed class LyricHttpResult {
    data class Success(val body: String, val url: String) : LyricHttpResult()
    data class Failure(val message: String) : LyricHttpResult()
}

internal fun LyricHttpResult.bodyOrThrow(source: String): String = when (this) {
    is LyricHttpResult.Success -> body
    is LyricHttpResult.Failure -> throw LyricSourceException(message.ifBlank { "$source 请求失败" })
}

/** Small, bounded HTTPS client for the user-triggered lyric sources. No cookies or credentials. */
internal class LyricHttpClient(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 12_000,
    private val allowLocalHttp: Boolean = BuildConfig.DEBUG,
) {
    fun get(url: String, headers: Map<String, String> = emptyMap()): LyricHttpResult =
        request("GET", url, null, headers)

    fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): LyricHttpResult =
        request(
            "POST",
            url,
            json.toByteArray(Charsets.UTF_8),
            headers + ("Content-Type" to "application/json; charset=utf-8"),
        )

    private fun request(
        method: String,
        initialUrl: String,
        body: ByteArray?,
        headers: Map<String, String>,
    ): LyricHttpResult {
        var current = parseAllowedUrl(initialUrl) ?: return LyricHttpResult.Failure("歌词源地址无效")
        var redirects = 0
        while (true) {
            val connection = try {
                URL(current.toASCIIString()).openConnection() as HttpURLConnection
            } catch (_: Exception) {
                return LyricHttpResult.Failure("无法连接歌词源")
            }
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = connectTimeoutMs
                connection.readTimeout = readTimeoutMs
                connection.useCaches = false
                connection.requestMethod = method
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept", "application/json, text/plain, */*")
                connection.setRequestProperty("Accept-Encoding", "identity")
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                if (body != null) {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                connection.connect()
                val code = connection.responseCode
                if (code in 301..308) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank()) return LyricHttpResult.Failure("歌词源重定向地址缺失")
                    if (++redirects > MAX_REDIRECTS) return LyricHttpResult.Failure("歌词源重定向次数过多")
                    val next = runCatching { current.resolve(location.trim()).normalize() }.getOrNull()
                        ?: return LyricHttpResult.Failure("歌词源重定向地址无效")
                    val allowed = parseAllowedUrl(next.toASCIIString())
                        ?: return LyricHttpResult.Failure("歌词源重定向地址无效")
                    if (!sameOrigin(current, allowed)) return LyricHttpResult.Failure("歌词源重定向地址无效")
                    current = allowed
                    continue
                }
                if (code !in 200..299) {
                    return LyricHttpResult.Failure(
                        when (code) {
                            401, 403 -> "歌词源拒绝请求 ($code)"
                            404 -> "歌词源未找到 (404)"
                            429 -> "歌词源请求过于频繁 ($code)"
                            else -> "歌词源请求失败 ($code)"
                        },
                    )
                }
                val data = readLimited(connection.inputStream, MAX_RESPONSE_BYTES)
                    ?: return LyricHttpResult.Failure("歌词源响应过大")
                return LyricHttpResult.Success(data.toString(Charsets.UTF_8), current.toASCIIString())
            } catch (_: SocketTimeoutException) {
                return LyricHttpResult.Failure("连接歌词源超时")
            } catch (_: UnknownHostException) {
                return LyricHttpResult.Failure("无法解析歌词源地址")
            } catch (_: ConnectException) {
                return LyricHttpResult.Failure("无法连接歌词源，请检查网络")
            } catch (_: IOException) {
                return LyricHttpResult.Failure("歌词源请求失败")
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun parseAllowedUrl(raw: String): URI? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (uri.userInfo != null || uri.rawFragment != null) return null
        if (scheme == "https") return uri
        if (scheme == "http" && allowLocalHttp && host in LOCAL_HOSTS) return uri
        return null
    }

    private fun sameOrigin(left: URI, right: URI): Boolean =
        left.scheme.equals(right.scheme, ignoreCase = true) &&
            left.host.equals(right.host, ignoreCase = true) &&
            port(left) == port(right)

    private fun port(uri: URI): Int = when {
        uri.port != -1 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        else -> 80
    }

    private fun readLimited(input: InputStream, limit: Int): ByteArray? {
        val output = ByteArrayOutputStream()
        input.use { stream ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (output.size() + read > limit) return null
                output.write(buffer, 0, read)
            }
        }
        return output.toByteArray()
    }

    companion object {
        const val MAX_RESPONSE_BYTES = LyricsReader.MAX_BYTES
        const val MAX_REDIRECTS = 3
        val USER_AGENT = "LocalMusic/${BuildConfig.VERSION_NAME} (https://github.com/${BuildConfig.UPDATE_REPO})"
        private val LOCAL_HOSTS = setOf("127.0.0.1", "localhost", "::1")
    }
}
