package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteLibraryTest {
    @Test fun normalizesIndexUrls() {
        assertEquals("https://music.example.com/index.json", RemoteLibrary.normalizeIndexUrl("HTTPS://Music.Example.com:443/index.json"))
        assertEquals("https://music.example.com:9445/music/index.json", RemoteLibrary.normalizeIndexUrl("https://music.example.com:9445/music/index.json"))
        assertTrue(runCatching { RemoteLibrary.normalizeIndexUrl("http://music.example.com/index.json") }.isFailure)
        assertEquals("http://127.0.0.1:8080/index.json", RemoteLibrary.normalizeIndexUrl("http://127.0.0.1:8080/index.json", allowLocalHttp = true))
        assertTrue(runCatching { RemoteLibrary.normalizeIndexUrl("http://example.com/index.json", allowLocalHttp = true) }.isFailure)
        assertTrue(runCatching { RemoteLibrary.normalizeIndexUrl("https://music.example.com/index.json?token=secret") }.isFailure)
        assertTrue(runCatching { RemoteLibrary.normalizeIndexUrl("https://user:pass@music.example.com/index.json") }.isFailure)
    }

    @Test fun resolvesOnlySameOriginResources() {
        val index = "https://music.example.com:9445/music/index.json"
        assertEquals("https://music.example.com:9445/music/audio/a.mp3", RemoteLibrary.resolveResourceUrl(index, "audio/a.mp3"))
        assertEquals("https://music.example.com:9445/covers/a.jpg", RemoteLibrary.resolveResourceUrl(index, "https://music.example.com:9445/covers/a.jpg"))
        assertTrue(runCatching { RemoteLibrary.resolveResourceUrl(index, "https://evil.example.com:9445/audio/a.mp3") }.isFailure)
        assertTrue(runCatching { RemoteLibrary.resolveResourceUrl(index, "http://music.example.com:9445/audio/a.mp3") }.isFailure)
        val localIndex = "http://127.0.0.1:8080/music/index.json"
        assertEquals("http://127.0.0.1:8080/music/audio/a.mp3", RemoteLibrary.resolveResourceUrl(localIndex, "audio/a.mp3", allowLocalHttp = true))
        assertTrue(runCatching { RemoteLibrary.resolveResourceUrl(localIndex, "audio/a.mp3") }.isFailure)
    }

    @Test fun buildsStableRemoteIdentityAndMatchesBases() {
        val index = "https://music.example.com:9445/library/index.json"
        assertEquals("remote:$index:track-1", RemoteLibrary.trackIdentity(index, "track-1"))
        assertTrue(RemoteLibrary.matchesRemoteBase(index, "https://music.example.com:9445/library/audio/track-1.mp3"))
        assertTrue(RemoteLibrary.matchesRemoteBase(index, "https://music.example.com:9445/library/covers/track-1.jpg"))
        assertFalse(RemoteLibrary.matchesRemoteBase(index, "https://music.example.com:9445/other/audio/track-1.mp3"))
        assertFalse(RemoteLibrary.matchesRemoteBase(index, "https://other.example.com:9445/library/audio/track-1.mp3"))
        assertFalse(RemoteLibrary.matchesRemoteBase(index, "http://music.example.com:9445/library/audio/track-1.mp3"))
    }

    @Test fun parsesIndexAndResolvesTrackUrls() {
        val indexUrl = "https://music.example.com:9445/index.json"
        val json = """
            {
              "version": 1,
              "name": "Test Library",
              "updatedAt": 1234,
              "tracks": [
                {"id":"a1","title":"歌名","artist":"歌手","album":"专辑","durationMs":245000,"mime":"audio/mpeg","size":100,"url":"audio/a1.mp3","coverUrl":"covers/a1.jpg","lyricsUrl":"lyrics/a1.lrc","updatedAt":99},
                {"id":"b2","url":"audio/b2.mp3"}
              ]
            }
        """.trimIndent()
        val parsed = RemoteLibrary.parseIndex(json, indexUrl)
        assertEquals("Test Library", parsed.name)
        assertEquals(2, parsed.tracks.size)
        val first = parsed.tracks[0]
        assertEquals("歌名", first.title)
        assertEquals("https://music.example.com:9445/audio/a1.mp3", first.url)
        assertEquals("https://music.example.com:9445/covers/a1.jpg", first.coverUrl)
        assertEquals("https://music.example.com:9445/lyrics/a1.lrc", first.lyricsUrl)
        assertEquals(245000L, first.durationMs)
        val second = parsed.tracks[1]
        assertEquals("未知曲目", second.title)
        assertEquals("未知歌手", second.artist)
        assertEquals("未知专辑", second.album)
        assertEquals("audio/mpeg", second.mime)
        assertNull(second.coverUrl)
        assertNull(second.lyricsUrl)
    }

    @Test fun rejectsInvalidIndexes() {
        val indexUrl = "https://music.example.com/index.json"
        assertTrue(runCatching { RemoteLibrary.parseIndex("not json", indexUrl) }.isFailure)
        assertTrue(runCatching { RemoteLibrary.parseIndex("""{"version":2,"tracks":[]}""", indexUrl) }.isFailure)
        assertTrue(runCatching { RemoteLibrary.parseIndex("""{"version":1}""", indexUrl) }.isFailure)
        assertTrue(runCatching { RemoteLibrary.parseIndex("""{"version":1,"tracks":[{"id":"bad id","url":"audio/a.mp3"}]}""", indexUrl) }.isFailure)
        assertTrue(runCatching {
            RemoteLibrary.parseIndex("""{"version":1,"tracks":[{"id":"a","url":"audio/a.mp3"},{"id":"a","url":"audio/b.mp3"}]}""", indexUrl)
        }.isFailure)
        assertTrue(runCatching { RemoteLibrary.parseIndex("""{"version":1,"tracks":[{"id":"a"}]}""", indexUrl) }.isFailure)
        assertTrue(runCatching { RemoteLibrary.parseIndex("""{"version":1,"tracks":[{"id":"a","url":"https://evil.test/a.mp3"}]}""", indexUrl) }.isFailure)
        val oversized = "x".repeat(RemoteLibrary.MAX_INDEX_BYTES + 1)
        assertTrue(runCatching { RemoteLibrary.parseIndex(oversized, indexUrl) }.isFailure)
    }

    @Test fun buildsAuthHeadersAndMapsStatuses() {
        assertTrue(RemoteLibrary.authHeaders(null).isEmpty())
        assertTrue(RemoteLibrary.authHeaders("  ").isEmpty())
        assertEquals("Bearer abc123", RemoteLibrary.authHeaders(" abc123 ")["Authorization"])
        val notFound = RemoteLibrary.httpFailure(404)
        assertNotNull(notFound)
        assertEquals(RemoteFailureKind.HTTP, notFound.kind)
        val server = RemoteLibrary.httpFailure(503)
        assertEquals(RemoteFailureKind.SERVER, server.kind)
        assertNotNull(RemoteLibrary.guessMime("https://x.test/a.flac"))
        assertEquals("audio/flac", RemoteLibrary.guessMime("https://x.test/a.flac"))
        assertEquals("audio/mp4", RemoteLibrary.guessMime("https://x.test/a.m4a"))
        assertEquals("audio/mpeg", RemoteLibrary.guessMime("https://x.test/a.mp3"))
    }
}