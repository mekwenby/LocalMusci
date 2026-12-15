package com.mek.carmusic

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale

/** Fetches remote index/resource bytes with bearer auth, ETag support and strict redirect checks. */
internal class RemoteIndexClient(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000,
) {
    fun fetchIndex(
        indexUrl: String,
        token: String?,
        etag: String? = null,
        lastModified: String? = null,
        allowLocalHttp: Boolean = false,
    ): RemoteFetchResult = fetch(
        initialUrl = indexUrl,
        token = token,
        allowLocalHttp = allowLocalHttp,
        maxBytes = RemoteLibrary.MAX_INDEX_BYTES,
        accept = "application/json",
        etag = etag,
        lastModified = lastModified,
        oversizedMessage = "在线音乐库索引文件过大",
    )

    fun fetchResource(
        url: String,
        token: String?,
        maxBytes: Int,
        allowLocalHttp: Boolean = false,
    ): RemoteFetchResult = fetch(
        initialUrl = url,
        token = token,
        allowLocalHttp = allowLocalHttp,
        maxBytes = maxBytes,
        accept = "*/*",
        etag = null,
        lastModified = null,
        oversizedMessage = "在线音乐库资源文件过大",
    )

    private fun fetch(
        initialUrl: String,
        token: String?,
        allowLocalHttp: Boolean,
        maxBytes: Int,
        accept: String,
        etag: String?,
        lastModified: String?,
        oversizedMessage: String,
    ): RemoteFetchResult {
        val initialUri = parseAllowedUrl(initialUrl, allowLocalHttp)
            ?: return RemoteFetchResult.Failure(RemoteFailureKind.INVALID, "在线音乐库地址无效")
        val initialOrigin = originKey(initialUri)
            ?: return RemoteFetchResult.Failure(RemoteFailureKind.INVALID, "在线音乐库地址无效")
        var currentUrl = initialUri.toASCIIString()
        var redirects = 0

        while (true) {
            val uri = runCatching { URI(currentUrl) }.getOrNull()
                ?: return RemoteFetchResult.Failure(RemoteFailureKind.INVALID, "在线音乐库地址无效")
            val connection = try {
                URL(currentUrl).openConnection() as HttpURLConnection
            } catch (_: Exception) {
                return RemoteFetchResult.Failure(RemoteFailureKind.NETWORK, "无法连接在线音乐库")
            }
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = connectTimeoutMs
                connection.readTimeout = readTimeoutMs
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", "LocalMusic/${BuildConfig.VERSION_NAME}")
                connection.setRequestProperty("Accept", accept)
                connection.setRequestProperty("Accept-Encoding", "identity")
                RemoteLibrary.authHeaders(token).forEach { (name, value) -> connection.setRequestProperty(name, value) }
                if (!etag.isNullOrBlank()) connection.setRequestProperty("If-None-Match", etag)
                if (!lastModified.isNullOrBlank()) connection.setRequestProperty("If-Modified-Since", lastModified)
                connection.connect()
                val code = connection.responseCode
                if (code in REDIRECT_CODES) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank()) {
                        return RemoteFetchResult.Failure(RemoteFailureKind.HTTP, "在线音乐库重定向地址缺失")
                    }
                    redirects++
                    if (redirects > MAX_REDIRECTS) {
                        return RemoteFetchResult.Failure(RemoteFailureKind.HTTP, "在线音乐库重定向次数过多")
                    }
                    val next = resolveRedirect(uri, location, initialOrigin, allowLocalHttp)
                        ?: return RemoteFetchResult.Failure(RemoteFailureKind.INVALID, "在线音乐库重定向地址无效")
                    currentUrl = next
                    continue
                }
                if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                    return RemoteFetchResult.NotModified(
                        connection.getHeaderField("ETag") ?: etag,
                        connection.getHeaderField("Last-Modified") ?: lastModified,
                    )
                }
                if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) {
                    return RemoteFetchResult.AuthRequired(code)
                }
                if (code != HttpURLConnection.HTTP_OK) return RemoteLibrary.httpFailure(code)
                val data = readLimited(connection.inputStream, maxBytes)
                    ?: return RemoteFetchResult.Failure(RemoteFailureKind.INVALID, oversizedMessage)
                return RemoteFetchResult.Success(data, connection.getHeaderField("ETag"), connection.getHeaderField("Last-Modified"))
            } catch (_: SocketTimeoutException) {
                return RemoteFetchResult.Failure(RemoteFailureKind.NETWORK, "连接在线音乐库超时")
            } catch (_: UnknownHostException) {
                return RemoteFetchResult.Failure(RemoteFailureKind.NETWORK, "无法解析在线音乐库地址")
            } catch (_: ConnectException) {
                return RemoteFetchResult.Failure(RemoteFailureKind.NETWORK, "无法连接在线音乐库，请检查网络")
            } catch (_: IOException) {
                return RemoteFetchResult.Failure(RemoteFailureKind.NETWORK, "在线音乐库请求失败")
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun parseAllowedUrl(raw: String, allowLocalHttp: Boolean): URI? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (uri.userInfo != null || uri.rawFragment != null) return null
        if (scheme == "https") return uri
        if (allowLocalHttp && scheme == "http" && RemoteLibrary.isLocalTestHost(host)) return uri
        return null
    }

    private fun originKey(uri: URI): Triple<String, String, Int>? {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val port = when {
            uri.port != -1 -> uri.port
            scheme == "https" -> 443
            else -> 80
        }
        return Triple(scheme, host, port)
    }

    private fun resolveRedirect(current: URI, location: String, expectedOrigin: Triple<String, String, Int>, allowLocalHttp: Boolean): String? {
        val target = runCatching { current.resolve(location.trim()).normalize() }.getOrNull() ?: return null
        val validated = parseAllowedUrl(target.toASCIIString(), allowLocalHttp) ?: return null
        if (originKey(validated) != expectedOrigin) return null
        return validated.toASCIIString()
    }

    private fun readLimited(input: InputStream, maxBytes: Int): ByteArray? {
        val output = ByteArrayOutputStream()
        input.use { stream ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                if (output.size() + read > maxBytes) return null
                output.write(buffer, 0, read)
            }
        }
        return output.toByteArray()
    }

    private companion object {
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        const val MAX_REDIRECTS = 3
    }
}