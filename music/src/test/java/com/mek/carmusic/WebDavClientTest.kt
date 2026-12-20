package com.mek.carmusic

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64

class WebDavClientTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() { server.shutdown() }

    private fun config(credentials: WebDavCredentials = WebDavCredentials(), allowCleartext: Boolean = true, pin: String? = null) =
        WebDavConnectionConfig(server.url("/dav/").toString(), credentials, allowCleartext, pin)

    private fun multistatus(body: String = "") = """
        <?xml version="1.0" encoding="utf-8"?>
        <d:multistatus xmlns:d="DAV:">
          <d:response><d:href>/dav/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
          $body
        </d:multistatus>
    """.trimIndent()

    @Test fun listsWithPropfindAndDecodesEntries() {
        val body = """
            <d:response><d:href>/dav/sub/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype><d:displayname>子目录</d:displayname></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
            <d:response><d:href>/dav/song%201.mp3</d:href><d:propstat><d:prop><d:resourcetype/><d:getcontentlength>2048</d:getcontentlength><d:getetag>"abc"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
            <d:response><d:href>/outside/secret.txt</d:href><d:propstat><d:prop><d:resourcetype/><d:getcontentlength>1</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(207).setHeader("Content-Type", "application/xml").setBody(multistatus(body)))
        val listingResult = WebDavSession(config()).use { it.list(config().baseUrl) }
        assertTrue("unexpected result: $listingResult", listingResult is WebDavResult.Success)
        val listing = listingResult as WebDavResult.Success
        assertEquals("", listing.value.directoryPath)
        assertEquals(2, listing.value.entries.size)
        val folder = listing.value.entries[0]
        assertTrue(folder.isDirectory)
        assertEquals("sub", folder.path)
        assertEquals("子目录", folder.name)
        val file = listing.value.entries[1]
        assertEquals("song 1.mp3", file.path)
        assertEquals(2048L, file.size)
        assertEquals("\"abc\"", file.etag)
        val request = server.takeRequest()
        assertEquals("PROPFIND", request.method)
        assertEquals("1", request.getHeader("Depth"))
        assertEquals("/dav/", request.path)
        assertTrue(request.getHeader("User-Agent")!!.startsWith("LocalMusic/"))
        assertNull(request.getHeader("Authorization"))
    }

    @Test fun basicCredentialsAreSentOnlyAfterChallenge() {
        server.enqueue(MockResponse().setResponseCode(401).setHeader("WWW-Authenticate", "Basic realm=\"dav\""))
        server.enqueue(MockResponse().setResponseCode(207).setBody(multistatus()))
        val creds = WebDavCredentials("alice", "secret")
        val result = WebDavSession(config(creds)).use { it.list(config().baseUrl) }
        assertTrue(result is WebDavResult.Success)
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertNull(first.getHeader("Authorization"))
        assertEquals("Basic " + Base64.getEncoder().encodeToString("alice:secret".toByteArray()), second.getHeader("Authorization"))
    }

    @Test fun digestChallengeIsAnsweredOnRetry() {
        server.enqueue(
            MockResponse().setResponseCode(401)
                .setHeader("WWW-Authenticate", "Digest realm=\"dav\", nonce=\"n-1\", qop=\"auth\", algorithm=MD5")
        )
        server.enqueue(MockResponse().setResponseCode(207).setBody(multistatus()))
        val result = WebDavSession(config(WebDavCredentials("u", "p"))).use { it.list(config().baseUrl) }
        assertTrue(result is WebDavResult.Success)
        server.takeRequest()
        val auth = server.takeRequest().getHeader("Authorization")
        assertTrue(auth!!.startsWith("Digest "))
        assertTrue(auth.contains("nonce=\"n-1\""))
        assertTrue(auth.contains("qop=auth"))
        assertTrue(auth.contains("nc=00000001"))
    }

    @Test fun rejectsCrossOriginRedirectWithoutFollowingIt() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://evil.example/steal"))
        val result = WebDavSession(config()).use { it.list(config().baseUrl) }
        assertTrue(result is WebDavResult.Failure)
        assertEquals(1, server.requestCount)
    }

    @Test fun refusesCleartextUnlessExplicitlyEnabled() {
        val denied = WebDavSession(config(allowCleartext = false)).use { it.list(config().baseUrl) }
        assertTrue(denied is WebDavResult.Failure)
        assertEquals(0, server.requestCount)

        server.enqueue(MockResponse().setResponseCode(207).setBody(multistatus()))
        val allowed = WebDavSession(config(allowCleartext = true)).use { it.list(config().baseUrl) }
        assertTrue(allowed is WebDavResult.Success)
    }

    @Test fun resumesWithRangeAndIfRange() {
        server.enqueue(
            MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 2-5/6").setHeader("ETag", "\"v1\"").setBody("cdef")
        )
        val base = server.url("/dav/")
        val fileUrl = base.newBuilder().addPathSegment("song.bin").build().toString()
        val opened = WebDavSession(config()).use { it.openDownload(fileUrl, 2L, "\"v1\"") }
        val stream = (opened as WebDavOpenResult.Stream).stream
        assertEquals(206, stream.httpCode)
        assertEquals(2L, stream.rangeStart)
        assertEquals(6L, stream.rangeTotal)
        assertEquals("cdef", stream.input.readBytes().toString(Charsets.UTF_8))
        stream.closeable.close()
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("bytes=2-", request.getHeader("Range"))
        assertEquals("\"v1\"", request.getHeader("If-Range"))
        assertEquals("identity", request.getHeader("Accept-Encoding"))
    }

    @Test fun acceptsFullResponseWhenRangeIsIgnored() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("abcdef"))
        val fileUrl = server.url("/dav/song.bin").toString()
        val opened = WebDavSession(config()).use { it.openDownload(fileUrl, 2L, "\"v1\"") }
        val stream = (opened as WebDavOpenResult.Stream).stream
        assertEquals(200, stream.httpCode)
        assertEquals(0L, stream.rangeStart)
        assertEquals(6L, stream.rangeTotal)
        assertEquals("abcdef", stream.input.readBytes().toString(Charsets.UTF_8))
        stream.closeable.close()
    }

    @Test fun selfSignedCertificateRequiresExplicitPinConfirmation() {
        val held = HeldCertificate.Builder()
            .commonName("nas.local")
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(held).build()
        val tlsServer = MockWebServer()
        tlsServer.useHttps(serverCertificates.sslSocketFactory(), false)
        tlsServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.method == "PROPFIND") MockResponse().setResponseCode(207).setBody(multistatus())
                else MockResponse().setResponseCode(200).setBody("")
        }
        tlsServer.start()
        try {
            val base = "https://localhost:${tlsServer.port}/dav/"
            val unpinned = WebDavSession(WebDavConnectionConfig(base, WebDavCredentials(), false, null)).use { it.list(base) }
            val required = unpinned as WebDavResult.CertificateRequired
            val info = required.info ?: error("certificate probe should return details")
            assertEquals(WebDavSession.certificateSha256(held.certificate), info.sha256)
            assertFalse(required.changed)

            val pinned = WebDavSession(WebDavConnectionConfig(base, WebDavCredentials(), false, info.sha256)).use { it.list(base) }
            assertTrue(pinned is WebDavResult.Success)

            val wrong = WebDavSession(WebDavConnectionConfig(base, WebDavCredentials(), false, "0".repeat(64))).use { it.list(base) }
            assertTrue(wrong is WebDavResult.CertificateRequired)
            assertTrue((wrong as WebDavResult.CertificateRequired).changed)
            assertEquals(info.sha256, wrong.info?.sha256)
        } finally {
            tlsServer.shutdown()
        }
    }

    @Test fun reportsRetryAfterAndRejectsCompressedOrInvalidRangeResponses() {
        server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "7"))
        val fileUrl = server.url("/dav/song.bin").toString()
        val busy = WebDavSession(config()).use { it.openDownload(fileUrl) } as WebDavOpenResult.FailureResult
        val failure = busy.result as WebDavResult.Failure
        assertEquals(WebDavFailureKind.SERVER, failure.kind)
        assertEquals(7, failure.retryAfterSeconds)

        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Encoding", "gzip").setBody("plain"))
        val encoded = WebDavSession(config()).use { it.openDownload(fileUrl) } as WebDavOpenResult.FailureResult
        assertEquals(WebDavFailureKind.INVALID, (encoded.result as WebDavResult.Failure).kind)

        server.enqueue(MockResponse().setResponseCode(206).setBody("cdef"))
        val invalid = WebDavSession(config()).use { it.openDownload(fileUrl, 2L, "\"v1\"") } as WebDavOpenResult.FailureResult
        assertEquals(WebDavFailureKind.INVALID, (invalid.result as WebDavResult.Failure).kind)
    }
}