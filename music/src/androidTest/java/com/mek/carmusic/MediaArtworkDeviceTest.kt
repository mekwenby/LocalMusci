package com.mek.carmusic

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@UnstableApi
@RunWith(AndroidJUnit4::class)
class MediaArtworkDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val directory = File(context.filesDir, "covers").apply { mkdirs() }
    private val name = RemoteLibrary.sha256Hex(UUID.randomUUID().toString())
    private val file = File(directory, "$name.jpg")
    private val temporary = File(directory, "$name.tmp")
    private val track = Track(7, "remote:$name", "Title", "Artist", "Album", 10_000,
        "test.mp3", "https://example.invalid/test.mp3", "在线", true, file.absolutePath)

    @After fun cleanUp() {
        temporary.delete()
        file.delete()
    }

    private fun writeJpeg(color: Int) {
        val image = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(color)
            temporary.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 88, it)) }
            assertTrue(MusicArtworkProvider.publishCover(temporary, file))
        } finally { image.recycle() }
    }

    private fun uri() = requireNotNull(MusicArtworkProvider.artworkUri(context, track))

    private fun <T> ui(block: () -> T): T {
        val task = FutureTask<T> { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    @Test fun readsAndIdenticalDownloadsPreserveVersionButRealReplacementChangesIt() {
        writeJpeg(Color.RED)
        assertTrue(file.setLastModified(System.currentTimeMillis() - 60_000))
        val version = uri()
        val written = file.lastModified()
        repeat(30) {
            MusicArtworkProvider.recordAccess(requireNotNull(MusicArtworkProvider.coverFile(context, track)))
            assertEquals(version, uri())
        }
        val accessed = MusicArtworkProvider.lastAccess(file)
        assertTrue("Cover access must advance independently of mtime ($accessed, $written)", accessed > written)
        writeJpeg(Color.RED)
        assertEquals(version, uri())
        assertEquals(written, file.lastModified())
        // Simulate another image with the same byte count arriving on the same clock tick.
        val changed = file.readBytes().also { it[it.lastIndex / 2] = (it[it.lastIndex / 2] + 1).toByte() }
        temporary.writeBytes(changed)
        assertTrue(temporary.setLastModified(written))
        assertTrue(MusicArtworkProvider.publishCover(temporary, file))
        assertNotEquals(version, uri())
        assertArrayEquals(changed, file.readBytes())
    }

    @Test fun staleAndDuplicateThumbnailRequestsNeverReplaceTheCurrentPicture() {
        writeJpeg(Color.BLUE)
        val stale = uri()
        val cache = MediaArtworkCache(context)
        val ready = CountDownLatch(1)
        var callbacks = 0
        try {
            ui {
                cache.load(track, stale) { callbacks++ }
                // Hold the looper until the file has changed, even if decoding finished already.
                writeJpeg(Color.RED)
                val current = uri()
                repeat(20) {
                    cache.load(track, current) {
                        callbacks++
                        ready.countDown()
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            ui {
                assertNull(cache.cachedData(stale))
                assertTrue(requireNotNull(cache.cachedData(uri())).size in 1..128 * 1024)
                repeat(20) { cache.load(track, uri()) { callbacks++ } }
                assertEquals(1, callbacks)
            }
        } finally { ui { cache.close() } }
        ui {
            cache.load(track, uri()) { callbacks++ }
            assertNull(cache.cachedData(uri()))
            assertEquals(1, callbacks)
        }
    }

    @Test fun sessionGetterAndEventsNeverExposeAnOversizeEmbeddedPicture() {
        val exo = ui { ExoPlayer.Builder(context).build() }
        val events = mutableListOf<MediaMetadata>()
        val pending = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val thumbnail = byteArrayOf(4, 5, 6)
        val art = Uri.parse("content://${context.packageName}.artwork/7?v=1")
        val sessionPlayer = ui {
            val embedded = ByteArray(1024 * 1024)
            // Simulate the APIC merged by the extractor, leaving the queue entry bounded.
            val merged = object : ForwardingPlayer(exo) {
                override fun getMediaMetadata(): MediaMetadata = super.getMediaMetadata().buildUpon()
                    .setArtworkData(embedded, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build()
            }
            SessionArtworkPlayer(merged).apply {
                addListener(object : Player.Listener {
                    override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                        events.add(mediaMetadata)
                        if (mediaMetadata.title.toString() == "pending") pending.countDown()
                        if (mediaMetadata.title.toString() == "ready") ready.countDown()
                    }
                })
            }
        }
        fun setItem(title: String, data: ByteArray?) = ui {
            exo.setMediaItem(MediaItem.Builder().setUri(track.contentUri)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtworkUri(art)
                    .setArtworkData(data, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build()).build())
        }
        try {
            // MediaSession reads the initial state before playback. SimpleBasePlayer lazily
            // initializes that baseline on the first getter, not on listener registration.
            ui { assertNull(sessionPlayer.mediaMetadata.artworkData) }
            setItem("pending", null)
            assertTrue("Missing initial metadata callback", pending.await(5, TimeUnit.SECONDS))
            ui {
                assertNull(sessionPlayer.mediaMetadata.artworkData)
                assertEquals(art, sessionPlayer.mediaMetadata.artworkUri)
            }
            setItem("ready", thumbnail)
            assertTrue("Missing thumbnail metadata callback", ready.await(5, TimeUnit.SECONDS))
            ui {
                assertArrayEquals(thumbnail, sessionPlayer.mediaMetadata.artworkData)
                assertEquals("ready", events.last().title.toString())
                assertArrayEquals(thumbnail, events.last().artworkData)
                assertTrue(events.all { (it.artworkData?.size ?: 0) <= 128 * 1024 })
            }
        } finally { ui { sessionPlayer.release() } }
    }
}
