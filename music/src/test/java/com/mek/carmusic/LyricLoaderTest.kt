package com.mek.carmusic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LyricLoaderTest {
    private val song = Track(
        1L, "remote:demo:a", "A", "", "", 1000, "a.mp3", "https://example.org/a.mp3",
        "demo", true, lyricsUri = "https://example.org/a.lrc", modifiedMs = 3L,
    )

    @Test fun onlyChangesToTheSongOrLyricSourceRequireAnotherRead() {
        assertEquals(song.lyricKey, song.copy(coverPath = "new.jpg", playCount = 4).lyricKey)
        assertNotEquals(song.lyricKey, song.copy(id = 2).lyricKey)
        assertNotEquals(song.lyricKey, song.copy(identity = "remote:demo:b").lyricKey)
        assertNotEquals(song.lyricKey, song.copy(lyricsUri = null).lyricKey)
        assertNotEquals(song.lyricKey, song.copy(modifiedMs = 4).lyricKey)
        assertNotEquals(song.lyricKey, song.copy(available = false).lyricKey)
        assertNotEquals(song.lyricKey, song.copy(matchedLyricsAt = 9L).lyricKey)
    }

    @Test fun cancelledQueuedSongsAreSkippedAndReturningToTheFirstSongHasItsOwnSubscription() {
        val queue = ArrayDeque<Runnable>()
        val reads = mutableListOf<Long>()
        val loader = LyricLoader(Executor { queue.addLast(it) }) {
            reads.add(it.id)
            Lyrics(plainText = it.title)
        }
        val first = loader.request(song)
        first.cancel(false)
        loader.request(song.copy(id = 2L)).cancel(false)
        val again = loader.request(song.copy(coverPath = "cover.jpg"))
        while (queue.isNotEmpty()) queue.removeFirst().run()
        assertTrue(first.isCancelled)
        assertEquals("A", again.get(1, TimeUnit.SECONDS).plainText)
        assertEquals(listOf(1L), reads)
    }

    @Test fun blockedPrefetchIsSharedAndDoesNotDelayAnotherSongOrUpdatedVersion() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val preloader = Executors.newSingleThreadExecutor()
        val foreground = Executors.newSingleThreadExecutor()
        val reads = AtomicInteger()
        val loader = LyricLoader(foreground) {
            if (it.lyricKey == song.lyricKey) {
                reads.incrementAndGet()
                started.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
            Lyrics(plainText = "${it.id}/${it.modifiedMs}")
        }
        try {
            val prefetch = preloader.submit<Lyrics> { loader.load(song) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val current = loader.request(song.copy(playCount = 1))
            loader.request(song).cancel(false)
            assertFalse(current.isDone)
            assertEquals("2/3", loader.request(song.copy(id = 2)).get(2, TimeUnit.SECONDS).plainText)
            assertEquals("1/4", loader.request(song.copy(modifiedMs = 4)).get(2, TimeUnit.SECONDS).plainText)
            release.countDown()
            assertEquals("1/3", current.get(2, TimeUnit.SECONDS).plainText)
            assertEquals(prefetch.get(2, TimeUnit.SECONDS), current.get())
            assertEquals(1, reads.get())
        } finally {
            release.countDown()
            foreground.shutdownNow()
            preloader.shutdownNow()
        }
    }

    @Test fun failuresAreRetryableAndUnavailableSongsSkipIo() {
        var reads = 0
        val loader = LyricLoader(Executor { it.run() }) {
            if (++reads == 1) throw IOException()
            Lyrics(plainText = "OK")
        }
        assertEquals(Lyrics(), loader.load(song.copy(available = false)))
        assertEquals(0, reads)
        assertEquals(Lyrics(), loader.request(song).get())
        assertEquals("OK", loader.load(song).plainText)
        assertEquals(2, reads)
    }
}
