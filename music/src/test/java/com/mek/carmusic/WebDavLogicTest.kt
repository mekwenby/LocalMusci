package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class WebDavLogicTest {
    @Test fun normalizesBaseUrlsAndRejectsUnsafeParts() {
        assertEquals("https://nas.example.com/dav/", WebDavUrl.normalizeBaseUrl("HTTPS://Nas.Example.com:443/dav"))
        assertEquals("https://nas.example.com:9443/", WebDavUrl.normalizeBaseUrl("https://nas.example.com:9443"))
        assertEquals("http://192.168.1.5:8080/files/", WebDavUrl.normalizeBaseUrl("http://192.168.1.5:8080/files/"))
        assertEquals("http://[fd00::1]:8080/dav/", WebDavUrl.normalizeBaseUrl("http://[fd00::1]:8080/dav"))
        assertTrue(runCatching { WebDavUrl.normalizeBaseUrl("ftp://nas.example.com/") }.isFailure)
        assertTrue(runCatching { WebDavUrl.normalizeBaseUrl("https://user:pass@nas.example.com/") }.isFailure)
        assertTrue(runCatching { WebDavUrl.normalizeBaseUrl("https://nas.example.com/dav?token=x") }.isFailure)
        assertTrue(runCatching { WebDavUrl.normalizeBaseUrl("https://nas.example.com/dav/%2e%2e/secret/") }.isFailure)
        assertTrue(runCatching { WebDavUrl.normalizeBaseUrl("https://nas.example.com/dav/a%2Fb/") }.isFailure)
    }

    @Test fun resolvesOnlySameOriginAndComputesRelativePaths() {
        val root = "https://nas.example.com/dav/music/"
        assertEquals("https://nas.example.com/dav/music/a%20b.mp3", WebDavUrl.resolveSameOrigin(root, "a%20b.mp3"))
        assertEquals("https://nas.example.com/dav/music/a%20b.mp3", WebDavUrl.resolveSameOrigin(root, "a b.mp3"))
        assertEquals("https://nas.example.com/dav/music/sub/file.flac?download=1", WebDavUrl.resolveSameOrigin(root, "/dav/music/sub/file.flac?download=1"))
        assertNull(WebDavUrl.resolveSameOrigin(root, "https://evil.example/dav/music/a.mp3"))
        assertNull(WebDavUrl.resolveSameOrigin(root, "http://nas.example.com/dav/music/a.mp3"))
        assertNull(WebDavUrl.resolveSameOrigin(root, "//evil.example/a.mp3"))

        assertEquals("sub/file.flac", WebDavUrl.relativePath(root, "https://nas.example.com/dav/music/sub/file.flac"))
        assertEquals("", WebDavUrl.relativePath(root, root))
        assertNull(WebDavUrl.relativePath(root, "https://nas.example.com/dav/other/file.flac"))
        assertEquals("https://nas.example.com/dav/music/sub/", WebDavUrl.directoryUrlFor(root, "sub"))
        assertEquals("https://nas.example.com/dav/music/", WebDavUrl.parentDirectoryUrl(root, "https://nas.example.com/dav/music/sub/"))
        assertNull(WebDavUrl.parentDirectoryUrl(root, root))
        assertEquals("https://nas.example.com/dav/music/%E4%B8%AD%E6%96%87%20%E6%AD%8C/", WebDavUrl.directoryUrlFor(root, "中文 歌"))
    }

    @Test fun sanitizesNamesAndKeepsExtensionsWhenRenaming() {
        assertEquals("a_b_c.mp3", WebDavPaths.sanitizeSegment("a/b:c.mp3"))
        assertEquals("file", WebDavPaths.sanitizeSegment(".."))
        assertEquals("_hidden", WebDavPaths.sanitizeSegment(".hidden"))
        assertEquals("_CON", WebDavPaths.sanitizeSegment("CON."))
        assertEquals(listOf("Folder", "Sub"), WebDavPaths.targetForRemotePath("Folder/Sub/song.flac")?.first)
        assertEquals("song.flac", WebDavPaths.targetForRemotePath("Folder/Sub/song.flac")?.second)
        assertNull(WebDavPaths.targetForRemotePath(""))
        val existing = setOf("song.mp3", "song (1).mp3")
        assertEquals("song (2).mp3", WebDavPaths.uniqueName("song.mp3", exists = { it in existing }))
        val long = "a".repeat(140) + ".flac"
        assertTrue(WebDavPaths.sanitizeSegment(long).toByteArray().size <= 100)
        assertTrue(WebDavPaths.sanitizeSegment(long).endsWith(".flac"))
        assertTrue(WebDavPaths.partName("song.mp3").endsWith(".localmusic-part"))
    }

    @Test fun parsesNamespacedMultistatusAndSkipsErrors() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/music/</d:href>
                <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype><d:displayname>music</d:displayname></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/music/song%201.mp3</d:href>
                <d:propstat><d:prop><d:resourcetype/><d:getcontentlength>1234</d:getcontentlength><d:getlastmodified>Wed, 21 Oct 2015 07:28:00 GMT</d:getlastmodified><d:getetag>"abc"</d:getetag></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/music/sub/</d:href>
                <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype><d:displayname>Sub Folder</d:displayname></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/music/missing</d:href>
                <d:status>HTTP/1.1 404 Not Found</d:status>
              </d:response>
            </d:multistatus>
        """.trimIndent()
        val parsed = WebDavXml.parse(xml.toByteArray())
        assertEquals(3, parsed.size)
        assertEquals("/dav/music/song%201.mp3", parsed[1].href)
        assertEquals(1234L, parsed[1].size)
        assertEquals("\"abc\"", parsed[1].etag)
        assertEquals(1445412480000L, parsed[1].lastModifiedMs)
        assertTrue(parsed[2].isDirectory)
        assertEquals("Sub Folder", parsed[2].displayName)
        assertTrue(runCatching { WebDavXml.parse("<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><x/>".toByteArray()) }.isFailure)
    }

    @Test fun basicCredentialsAppearOnlyAfterChallenge() {
        val session = WebDavAuthSession(WebDavCredentials("alice", "secret"))
        assertNull(session.authorization("GET", "https://nas.example.com/a"))
        assertTrue(session.acceptChallenge(listOf("Basic realm=\"dav\"")))
        assertEquals("Basic " + Base64.getEncoder().encodeToString("alice:secret".toByteArray()), session.authorization("GET", "https://nas.example.com/a"))
        assertFalse(WebDavAuthSession(WebDavCredentials()).acceptChallenge(listOf("Basic realm=\"dav\"")))
    }

    @Test fun digestResponseMatchesRfcCalculation() {
        val session = WebDavAuthSession(WebDavCredentials("Mufasa", "Circle Of Life"))
        val challenge = "Digest realm=\"testrealm@host.com\", qop=\"auth,auth-int\", nonce=\"dcd98b7102dd2f0e8b11d0f600bfb0c093\", opaque=\"5ccc069c403ebaf9f0171e9517f40e41\""
        assertTrue(session.acceptChallenge(listOf(challenge)))
        val header = session.authorization("GET", "http://example.com/dir/index.html")!!
        assertTrue(header.startsWith("Digest "))
        fun value(name: String): String {
            val match = Regex("$name=\"([^\"]*)\"|$name=([^,\\s]+)").find(header) ?: error("missing $name in $header")
            return match.groupValues[1].ifEmpty { match.groupValues[2] }
        }
        assertEquals("testrealm@host.com", value("realm"))
        assertEquals("Mufasa", value("username"))
        assertEquals("/dir/index.html", value("uri"))
        assertEquals("auth", value("qop"))
        assertEquals("00000001", value("nc"))
        val cnonce = value("cnonce")
        val expected = md5(
            md5("Mufasa:testrealm@host.com:Circle Of Life") + ":dcd98b7102dd2f0e8b11d0f600bfb0c093:00000001:" +
                cnonce + ":auth:" + md5("GET:/dir/index.html")
        )
        assertEquals(expected, value("response"))
        assertTrue(WebDavAuthSession(WebDavCredentials("u", "p")).let { session ->
            session.acceptChallenge(listOf("Digest realm=\"x\", nonce=\"y\", qop=\"auth-int\""))
        }.not())
    }

    private fun md5(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}