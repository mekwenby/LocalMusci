package com.mek.carmusic

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

internal data class WebDavConnectionConfig(
    val baseUrl: String,
    val credentials: WebDavCredentials,
    val allowCleartext: Boolean,
    val certSha256: String?,
)

internal fun normalizeWebDavPin(raw: String?): String? {
    val text = raw?.trim()?.lowercase(Locale.ROOT)?.replace(":", "")?.replace(" ", "") ?: return null
    if (text.isEmpty()) return null
    require(text.length == 64 && text.all { it in "0123456789abcdef" }) { "证书指纹格式不正确" }
    return text
}

/** Per-mount WebDAV session: strict same-origin redirects, challenge-only credentials and streaming GET. */
internal class WebDavSession(val config: WebDavConnectionConfig) : AutoCloseable {
    private val baseUrl = WebDavUrl.normalizeBaseUrl(config.baseUrl)
    private val pin = normalizeWebDavPin(config.certSha256)
    private val auth = WebDavAuthSession(config.credentials)
    private val client: OkHttpClient = buildClient()

    private fun buildClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .proxy(Proxy.NO_PROXY)
        if (pin != null) {
            val trust = PinnedTrustManager(systemTrustManager(), pin)
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf<X509TrustManager>(trust), SecureRandom()) }
            builder.sslSocketFactory(ssl.socketFactory, trust)
        }
        return builder.build()
    }

    fun list(directoryUrl: String): WebDavResult<WebDavListing> {
        val policy = checkUrl(directoryUrl)
        if (policy != null) return policy
        val responseResult = execute("PROPFIND", directoryUrl, PROPFIND_BODY, mapOf("Depth" to "1", "Accept" to "application/xml"))
        val response = when (responseResult) {
            is Exec.HttpResponse -> responseResult.response
            is Exec.Failed -> return responseResult.result
        }
        response.use {
            val code = it.code
            if (code != 207 && code != 200) return httpFailure(code, it)
            val body = try { readLimited(it.body?.byteStream() ?: return WebDavResult.Failure(WebDavFailureKind.INVALID, "WebDAV 返回了空目录响应"), MAX_DIRECTORY_BYTES) }
            catch (_: ResponseTooLarge) { return WebDavResult.Failure(WebDavFailureKind.INVALID, "WebDAV 目录内容过大") }
            catch (_: IOException) { return WebDavResult.Failure(WebDavFailureKind.NETWORK, "读取 WebDAV 目录失败") }
            val parsed = try { WebDavXml.parse(body) } catch (_: Exception) {
                return WebDavResult.Failure(WebDavFailureKind.INVALID, "WebDAV 返回的目录内容无法解析")
            }
            val currentPath = WebDavUrl.relativePath(baseUrl, directoryUrl) ?: ""
            val seen = HashSet<String>()
            val entries = ArrayList<WebDavEntry>()
            for (item in parsed) {
                val resolved = WebDavUrl.resolveSameOrigin(directoryUrl, item.href) ?: continue
                val relative = WebDavUrl.relativePath(baseUrl, resolved) ?: continue
                if (relative.isEmpty() || relative == currentPath) continue
                if (!seen.add(resolved)) continue
                val name = item.displayName.ifBlank { WebDavUrl.displayName(relative) }
                entries += WebDavEntry(name, relative, resolved, item.isDirectory, item.size, item.lastModifiedMs, item.etag)
            }
            entries.sortWith(compareBy<WebDavEntry> { !it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            return WebDavResult.Success(WebDavListing(currentPath, entries))
        }
    }

    fun openDownload(url: String, rangeFrom: Long = 0L, ifRange: String? = null): WebDavOpenResult {
        checkUrl(url)?.let { return WebDavOpenResult.FailureResult(it) }
        val headers = LinkedHashMap<String, String>()
        headers["Accept"] = "*/*"
        headers["Accept-Encoding"] = "identity"
        if (rangeFrom > 0L) {
            headers["Range"] = "bytes=$rangeFrom-"
            if (!ifRange.isNullOrBlank()) headers["If-Range"] = ifRange.trim()
        }
        val responseResult = execute("GET", url, null, headers)
        val response = when (responseResult) {
            is Exec.HttpResponse -> responseResult.response
            is Exec.Failed -> return WebDavOpenResult.FailureResult(responseResult.result)
        }
        val code = response.code
        if (code == 416) {
            response.close()
            return WebDavOpenResult.RangeNotSatisfiable
        }
        if (code != 200 && code != 206) {
            val failure = httpFailure(code, response)
            response.close()
            return WebDavOpenResult.FailureResult(failure)
        }
        val encoding = response.header("Content-Encoding")
        if (!encoding.isNullOrBlank() && !encoding.equals("identity", ignoreCase = true)) {
            response.close()
            return WebDavOpenResult.FailureResult(WebDavResult.Failure(WebDavFailureKind.INVALID, "服务器对文件启用了压缩，无法安全保存原文件"))
        }
        val body = response.body
        if (body == null) {
            response.close()
            return WebDavOpenResult.FailureResult(WebDavResult.Failure(WebDavFailureKind.INVALID, "WebDAV 返回了空文件"))
        }
        val length = body.contentLength()
        val range = parseContentRange(response.header("Content-Range"))
        if (code == 206) {
            if (range == null) {
                response.close()
                return WebDavOpenResult.FailureResult(WebDavResult.Failure(WebDavFailureKind.INVALID, "服务器返回了无效的续传范围"))
            }
            if (rangeFrom > 0L && range.first != rangeFrom) {
                response.close()
                return WebDavOpenResult.FailureResult(WebDavResult.Failure(WebDavFailureKind.INVALID, "服务器返回的续传位置不正确"))
            }
        }
        val start = if (code == 206) range!!.first else 0L
        val total = when {
            code == 206 && range!!.second >= 0L -> range.second
            length >= 0L -> length
            else -> -1L
        }
        val stream = WebDavStream(body.byteStream(), response, code, start, total, length, response.header("ETag"), response.header("Last-Modified"))
        return WebDavOpenResult.Stream(stream)
    }

    private fun checkUrl(url: String): WebDavResult.Failure? {
        val origin = WebDavUrl.origin(url)
            ?: return WebDavResult.Failure(WebDavFailureKind.INVALID, "WebDAV 地址无效")
        if (!WebDavUrl.sameOrigin(baseUrl, url)) return WebDavResult.Failure(WebDavFailureKind.INVALID, "WebDAV 返回了其他服务器的地址")
        if (origin.scheme == "http" && !config.allowCleartext) {
            return WebDavResult.Failure(WebDavFailureKind.INVALID, "此 WebDAV 使用明文 HTTP，需要先在挂载设置中明确允许")
        }
        return null
    }

    private fun execute(
        method: String,
        initialUrl: String,
        body: okhttp3.RequestBody?,
        headers: Map<String, String>,
    ): Exec {
        var currentUrl = initialUrl
        var redirects = 0
        var authAttempts = 0
        while (true) {
            val request = try {
                Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", "LocalMusic/${BuildConfig.VERSION_NAME}")
                    .method(method, body)
                    .apply {
                        headers.forEach { (name, value) -> header(name, value) }
                        auth.authorization(method, currentUrl)?.let { header("Authorization", it) }
                    }
                    .build()
            } catch (e: Exception) {
                return Exec.Failed(WebDavResult.Failure(WebDavFailureKind.INVALID, "WebDAV 地址无效"))
            }
            val response = try {
                client.newCall(request).execute()
            } catch (e: Exception) {
                return Exec.Failed(mapException(e))
            }
            val code = response.code
            if (code == 401) {
                val headers401 = response.headers("WWW-Authenticate")
                response.close()
                if (authAttempts < 2 && auth.acceptChallenge(headers401)) {
                    authAttempts++
                    continue
                }
                return Exec.Failed(WebDavResult.AuthRequired())
            }
            if (code in REDIRECT_CODES) {
                val location = response.header("Location")
                response.close()
                redirects++
                if (location.isNullOrBlank()) return Exec.Failed(WebDavResult.Failure(WebDavFailureKind.HTTP, "WebDAV 重定向缺少目标地址", code))
                if (redirects > MAX_REDIRECTS) return Exec.Failed(WebDavResult.Failure(WebDavFailureKind.HTTP, "WebDAV 重定向次数过多", code))
                val next = WebDavUrl.resolveSameOrigin(currentUrl, location)
                    ?: return Exec.Failed(WebDavResult.Failure(WebDavFailureKind.INVALID, "WebDAV 重定向到了不受信任的地址"))
                checkUrl(next)?.let { return Exec.Failed(it) }
                currentUrl = next
                continue
            }
            return Exec.HttpResponse(response)
        }
    }

    private fun mapException(error: Exception): WebDavResult<Nothing> {
        if (error is SSLHandshakeException) {
            val info = probeCertificate(config)
            return if (pin != null) {
                WebDavResult.CertificateRequired(info = info, changed = true, message = "服务器证书与已确认的指纹不一致或已过期，请重新确认")
            } else {
                WebDavResult.CertificateRequired(info = info, message = "服务器使用不受信任的证书，请核对指纹后确认")
            }
        }
        if (error is SSLPeerUnverifiedException) {
            return WebDavResult.Failure(WebDavFailureKind.TLS, "服务器证书与 WebDAV 地址不匹配")
        }
        return when (error) {
            is SocketTimeoutException -> WebDavResult.Failure(WebDavFailureKind.NETWORK, "连接 WebDAV 超时")
            is UnknownHostException -> WebDavResult.Failure(WebDavFailureKind.NETWORK, "无法解析 WebDAV 地址")
            is ConnectException -> WebDavResult.Failure(WebDavFailureKind.NETWORK, "无法连接 WebDAV，请检查网络")
            is IOException -> WebDavResult.Failure(WebDavFailureKind.NETWORK, "WebDAV 网络请求失败：${error.message ?: error.javaClass.simpleName}")
            else -> WebDavResult.Failure(WebDavFailureKind.INVALID, "WebDAV 请求失败")
        }
    }

    private fun httpFailure(code: Int, response: okhttp3.Response): WebDavResult.Failure {
        val retryAfter = if (code == 429 || code == 503) parseRetryAfter(response.header("Retry-After")) else null
        return when {
            code == 403 -> WebDavResult.Failure(WebDavFailureKind.HTTP, "没有访问权限 (403)", code)
            code == 404 -> WebDavResult.Failure(WebDavFailureKind.HTTP, "WebDAV 地址或文件不存在 (404)", code)
            code == 405 -> WebDavResult.Failure(WebDavFailureKind.HTTP, "服务器不支持此 WebDAV 操作 (405)", code)
            code == 429 -> WebDavResult.Failure(WebDavFailureKind.HTTP, "WebDAV 请求过于频繁 (429)", code, retryAfter)
            code in 500..599 -> WebDavResult.Failure(WebDavFailureKind.SERVER, "WebDAV 服务器错误 ($code)", code, retryAfter)
            else -> WebDavResult.Failure(WebDavFailureKind.HTTP, "WebDAV 请求失败 ($code)", code)
        }
    }

    override fun close() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private sealed class Exec {
        data class HttpResponse(val response: okhttp3.Response) : Exec()
        data class Failed(val result: WebDavResult<Nothing>) : Exec()
    }

    private class ResponseTooLarge : Exception()

    private class PinnedTrustManager(
        private val system: X509TrustManager,
        private val sha256: String,
    ) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (chain.isNullOrEmpty()) throw CertificateException("服务器没有提供证书")
            try {
                system.checkServerTrusted(chain, authType)
                return
            } catch (_: CertificateException) { }
            val leaf = chain[0]
            if (certificateSha256(leaf) != sha256) throw CertificateException("服务器证书与已确认的指纹不一致")
            chain.forEach { it.checkValidity() }
            for (index in 0 until chain.size - 1) chain[index].verify(chain[index + 1].publicKey)
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }

    companion object {
        private const val MAX_DIRECTORY_BYTES = 8 * 1024 * 1024
        private const val MAX_REDIRECTS = 3
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val PROPFIND_XML = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:"><d:prop>
              <d:displayname/><d:resourcetype/><d:getcontentlength/>
              <d:getlastmodified/><d:getetag/><d:getcontenttype/>
            </d:prop></d:propfind>
        """.trimIndent()
        private val PROPFIND_BODY = PROPFIND_XML.toRequestBody("application/xml; charset=utf-8".toMediaType())

        fun probeCertificate(config: WebDavConnectionConfig): WebDavCertInfo? {
            val base = runCatching { WebDavUrl.normalizeBaseUrl(config.baseUrl) }.getOrNull() ?: return null
            var captured: X509Certificate? = null
            val trust = object : X509TrustManager {
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    captured = chain?.firstOrNull()
                }
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf<X509TrustManager>(trust), SecureRandom()) }
            val probeClient = OkHttpClient.Builder()
                .sslSocketFactory(ssl.socketFactory, trust)
                .hostnameVerifier { _, _ -> true }
                .followRedirects(false)
                .followSslRedirects(false)
                .proxy(Proxy.NO_PROXY)
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.SECONDS)
                .build()
            try {
                val request = Request.Builder().url(base).method("GET", null).build()
                probeClient.newCall(request).execute().close()
            } catch (_: Exception) {
                // The handshake may be intentionally incomplete after the certificate was captured.
            } finally {
                probeClient.connectionPool.evictAll()
                probeClient.dispatcher.executorService.shutdown()
            }
            val leaf = captured ?: return null
            return WebDavCertInfo(
                subject = leaf.subjectX500Principal.name,
                issuer = leaf.issuerX500Principal.name,
                sha256 = certificateSha256(leaf),
                validFromMs = leaf.notBefore.time,
                validToMs = leaf.notAfter.time,
            )
        }

        fun certificateSha256(certificate: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }

        private fun systemTrustManager(): X509TrustManager {
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(null as KeyStore?)
            return factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
                ?: throw IllegalStateException("系统证书存储不可用")
        }

        
        private fun parseContentRange(value: String?): Pair<Long, Long>? {
            val match = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE).find(value?.trim().orEmpty()) ?: return null
            val start = match.groupValues[1].toLongOrNull() ?: return null
            val end = match.groupValues[2].toLongOrNull() ?: return null
            val total = match.groupValues[3].let { if (it == "*") -1L else it.toLongOrNull() ?: return null }
            if (end < start) return null
            return start to total
        }

        private fun parseRetryAfter(value: String?): Int? {
            val text = value?.trim().orEmpty()
            if (text.isEmpty()) return null
            text.toIntOrNull()?.let { return it.coerceIn(0, 3600) }
            return runCatching {
                val date = java.time.ZonedDateTime.parse(text, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                ((date - System.currentTimeMillis()) / 1000L).coerceIn(0L, 3600L).toInt()
            }.getOrNull()
        }

        private fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
            input.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (output.size() + read > maxBytes) throw ResponseTooLarge()
                    output.write(buffer, 0, read)
                }
                return output.toByteArray()
            }
        }
    }
}