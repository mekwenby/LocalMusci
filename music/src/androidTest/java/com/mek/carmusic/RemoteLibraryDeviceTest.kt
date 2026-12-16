package com.mek.carmusic

import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@UnstableApi
@RunWith(AndroidJUnit4::class)
class RemoteLibraryDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val app: MusicApplication get() = context.applicationContext as MusicApplication
    private val repository get() = app.repository

    private fun ui(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun await(message: String, timeoutMs: Long = 30_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end && !condition()) Thread.sleep(50)
        assertTrue(message, condition())
    }

    private fun clearLibraryData() {
        repository.tracksForPlaylist(-1).forEach { repository.toggleFavorite(it.id) }
        repository.snapshot().sources.forEach { repository.removeSource(it.id) }
        repository.snapshot().playlists.forEach { playlist -> repository.deletePlaylist(playlist.id) }
        repository.saveQueue(SavedQueue())
        TestFixtures.call(context, "reset")
    }

    @Before fun reset() {
        clearLibraryData()
    }

    @After fun cleanup() {
        clearLibraryData()
    }

    private fun fixtureBytes(name: String): ByteArray =
        instrumentation.context.assets.open("music-fixtures/$name").use { it.readBytes() }

    private fun sampleCover(): ByteArray {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(60, 120, 200))
        return ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)
            bitmap.recycle()
            output.toByteArray()
        }
    }

    private fun newServer(trackCount: Int = 1) = FakeRemoteServer(
        audio = fixtureBytes("晚风.mp3"),
        cover = sampleCover(),
        lyrics = "[00:00.00]远程歌词\n[00:05.00]第二句\n".toByteArray(Charsets.UTF_8),
        trackCount = trackCount,
    )

    @Test fun delayedLyricAndCoverRefreshDoNotBlockOtherSongsOrDuplicateRequests() {
        newServer(3).use { server ->
            repository.addRemoteSource("测试在线库", "http://127.0.0.1:${server.port}/index.json", "test-token")
            await("all three covers cached") {
                repository.snapshot().tracks.count { it.coverPath != null } == 3
            }
            val (a, b, c) = repository.snapshot().tracks.sortedBy { it.contentUri }
            val uri = MusicArtworkProvider.artworkUri(context, a)
            server.holdFirstLyric = true
            val worker = Executors.newSingleThreadExecutor()
            try {
                val preload = worker.submit<Lyrics> { repository.loadLyrics(a) }
                assertTrue(server.firstLyricStarted.await(5, TimeUnit.SECONDS))
                val current = repository.requestLyrics(a.copy(coverPath = null))
                val other = repository.requestLyrics(b).get(4, TimeUnit.SECONDS)
                assertTrue(other.synced)
                assertFalse(current.isDone)
                repeat(5) {
                    context.contentResolver.openInputStream(checkNotNull(uri))!!.use { assertTrue(it.read() >= 0) }
                    assertEquals(uri, MusicArtworkProvider.artworkUri(context, a))
                }
                server.releaseLyric.countDown()
                assertEquals(preload.get(5, TimeUnit.SECONDS), current.get(5, TimeUnit.SECONDS))
                assertTrue(current.get().synced)
                assertEquals(1, server.firstLyricRequests.get())
                // A failed metadata cache write cannot suppress a valid downloaded LRC.
                val blocked = File(context.filesDir, "lyrics/${RemoteLibrary.sha256Hex(c.identity)}.lrc")
                assertTrue(blocked.mkdir())
                try {
                    assertTrue(repository.loadLyrics(c).synced)
                } finally {
                    blocked.delete()
                }
            } finally {
                server.releaseLyric.countDown()
                worker.shutdownNow()
            }
        }
    }

    /** A valid ID3v2.3 front cover larger than a Binder transaction, served over the test origin. */
    private fun mp3WithLargeCover(): ByteArray {
        val source = fixtureBytes("晚风.mp3")
        fun syncSafe(offset: Int): Int = (0..3).fold(0) { value, i ->
            (value shl 7) or (source[offset + i].toInt() and 127)
        }
        val audioOffset = if (String(source, 0, 3, Charsets.US_ASCII) == "ID3") 10 + syncSafe(6) else 0
        val jpeg = sampleCover().copyOf(2 * 1024 * 1024)
        val header = "\u0000image/jpeg\u0000\u0003\u0000".toByteArray(Charsets.US_ASCII)
        val size = jpeg.size + header.size
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeBytes("ID3\u0003\u0000\u0000")
            for (shift in 21 downTo 0 step 7) out.writeByte(((size + 10) shr shift) and 127)
            out.writeBytes("APIC")
            out.writeInt(size)
            out.writeShort(0)
            out.write(header)
            out.write(jpeg)
            out.write(source, audioOffset, source.size - audioOffset)
        }
        return bytes.toByteArray()
    }

    @Test fun largeEmbeddedPictureAndDelayedLyricsSurviveBackgroundAndUiRecreation() {
        FakeRemoteServer(mp3WithLargeCover(), sampleCover(), "[00:00.00]在线歌词".toByteArray()).use { server ->
            repository.addRemoteSource("大封面", "http://127.0.0.1:${server.port}/index.json", "test-token")
            await("online cover cached") { repository.snapshot().tracks.singleOrNull()?.coverPath != null }
            val track = repository.snapshot().tracks.single()
            val uri = MusicArtworkProvider.artworkUri(context, track)
            server.holdFirstLyric = true
            val client = PlaybackClient(context)
            val session = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val controller = MediaController.Builder(context, session)
                .setApplicationLooper(android.os.Looper.getMainLooper()).buildAsync().get(10, TimeUnit.SECONDS)
            try {
                ui { client.connect(); client.playTrack(track) }
                await("audio is playing with a bounded cover") {
                    var ready = false
                    ui {
                        val metadata = controller.mediaMetadata
                        ready = controller.isPlaying && metadata.artworkUri == uri &&
                            (metadata.artworkData?.size ?: 0) in 1..128 * 1024
                    }
                    ready
                }
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    assertTrue(server.firstLyricStarted.await(8, TimeUnit.SECONDS))
                    scenario.recreate()
                    server.releaseLyric.countDown()
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                    var position = 0L
                    ui { position = controller.currentPosition }
                    Thread.sleep(1_500)
                    ui {
                        assertTrue(controller.isPlaying)
                        assertTrue(controller.currentPosition > position)
                        assertEquals(uri, controller.mediaMetadata.artworkUri)
                    }
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    assertTrue(repository.loadLyrics(track).synced)
                    assertEquals(1, server.firstLyricRequests.get())
                }
            } finally {
                server.releaseLyric.countDown()
                ui { controller.pause(); client.disconnect(); controller.release() }
                context.stopService(Intent(context, PlaybackService::class.java))
            }
        }
    }

    // Start at the last entry so the target has not already been fetched by the next-three preloader.
    private fun withNetworkSwitch(test: (FakeRemoteServer, PlaybackClient, () -> PlaybackState) -> Unit) {
        newServer(6).use { server ->
            repository.addRemoteSource("切歌弱网测试", "http://127.0.0.1:${server.port}/index.json", "test-token")
            await("six playable songs") { repository.snapshot().tracks.count { it.coverPath != null } == 6 }
            val tracks = repository.snapshot().tracks.sortedBy { it.contentUri }
            val client = PlaybackClient(context)
            fun state(): PlaybackState {
                lateinit var value: PlaybackState
                ui { value = client.state }
                return value
            }
            try {
                ui { client.connect() }
                await("connected to service") { state().connected }
                ui { client.playTracks(tracks, tracks.lastIndex) }
                await("before switching") { state().let { it.isPlaying && it.queueIndex == tracks.lastIndex } }
                test(server, client, ::state)
            } finally {
                ui { if (client.state.isPlaying) client.toggle() }
                await("stopped") { !state().isPlaying }
                ui { client.disconnect() }
                context.stopService(Intent(context, PlaybackService::class.java))
            }
        }
    }

    @Test fun switchSurvivesFourTemporaryFailuresWithoutLosingPlaybackIntent() = withNetworkSwitch { server, client, state ->
        server.onAudio = { track, attempt ->
            when {
                track != 1 -> 200
                attempt <= 4 -> 503
                else -> 200
            }
        }
        ui { client.queueJump(0) }
        await("song recovers without pressing play", 20_000) {
            val value = state()
            assertTrue(value.connected)
            assertEquals("the temporary outage should stay in buffering", null, value.errorMessage)
            value.queueIndex == 0 && value.isPlaying && value.positionMs > 250
        }
        assertTrue(server.audioRequestsFor(1) >= 5)
        assertEquals(6, state().queue.size)
    }

    @Test fun slowOrDisconnectedSongCannotReclaimPlaybackAfterAnotherSwitch() = withNetworkSwitch { server, client, state ->
        server.onAudio = { track, attempt ->
            when {
                track != 1 -> 200
                attempt == 1 -> 0 // Disconnect before HTTP headers.
                else -> { Thread.sleep(1_800); 503 }
            }
        }
        ui { client.queueJump(0) }
        await("a retry is in progress") { server.audioRequestsFor(1) >= 2 }
        ui { client.queueJump(4) }
        await("new track plays") { state().let { it.queueIndex == 4 && it.isPlaying } }
        Thread.sleep(2_300)
        val current = state()
        assertEquals(4, current.queueIndex)
        assertTrue(current.connected && current.isPlaying && current.positionMs > 1_000)
        assertEquals(null, current.errorMessage)
    }

    @Test fun persistentOutageKeepsQueueAndManualResumeWorks() = withNetworkSwitch { server, client, state ->
        server.onAudio = { track, _ -> if (track == 1) 503 else 200 }
        ui { client.queueJump(0) }
        await("bounded retries", 20_000) { state().errorMessage != null }
        val stopped = state()
        assertTrue(stopped.connected && !stopped.isPlaying)
        assertTrue(stopped.track?.available == true)
        assertEquals(0, stopped.queueIndex)
        assertEquals(6, stopped.queue.size)
        assertEquals(6, server.audioRequestsFor(1))
        server.onAudio = null
        ui { client.toggle() }
        await("manual resume") { state().let { it.isPlaying && it.queueIndex == 0 && it.errorMessage == null } }
    }

    @Test fun rejectedAudioIsNotRetried() = withNetworkSwitch { server, client, state ->
        server.onAudio = { track, _ -> if (track == 1) 403 else 200 }
        ui { client.queueJump(0) }
        await("authorization failure") { state().errorMessage != null }
        assertTrue(state().errorMessage.orEmpty().contains("授权失效"))
        assertEquals(1, server.audioRequestsFor(1))
    }

    @Test fun pauseDuringRetryIsRespected() = withNetworkSwitch { server, client, state ->
        server.onAudio = { track, attempt -> if (track == 1 && attempt == 1) 503 else 200 }
        ui { client.queueJump(0) }
        await("request made") { server.audioRequestsFor(1) == 1 }
        ui { client.toggle() }
        Thread.sleep(1_800)
        assertTrue(state().connected && !state().isPlaying)
        ui { client.toggle() }
        await("user resumed the same song") { state().let { it.queueIndex == 0 && it.isPlaying } }
    }

    @Test fun interruptedBodyIsNotCachedAsACompleteSong() = withNetworkSwitch { server, client, state ->
        server.onAudio = { track, attempt -> if (track == 1 && attempt == 1) -1 else 200 }
        ui { client.queueJump(0) }
        await("interrupted transfer resumes") {
            state().let { it.queueIndex == 0 && it.isPlaying && it.positionMs > 1500 } &&
                server.audioRequestsFor(1) >= 2
        }
        assertEquals(null, state().errorMessage)
    }

    /** Run on a disposable AVD with -e remoteStress true and optionally -e soakSeconds 7200. */
    @Test fun remoteServiceLargeQueueStressAndSoak() {
        val args = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("remoteStress") == "true")
        val duration = args.getString("soakSeconds", "45").toLong() * 1000L
        val count = 652
        fun report(line: String) = instrumentation.sendStatus(0, Bundle().apply { putString("stream", "\n$line\n") })
        newServer(count).use { server ->
            val id = repository.addRemoteSource("长队列", "http://127.0.0.1:${server.port}/index.json", "test-token")
            await("full online catalog", 180_000) {
                val snapshot = repository.snapshot()
                snapshot.tracks.count { it.coverPath != null } == count &&
                    snapshot.sources.singleOrNull { it.id == id }?.status == SourceStatus.READY
            }
            val tracks = repository.snapshot().tracks
            val client = PlaybackClient(context)
            fun state(): PlaybackState {
                lateinit var value: PlaybackState
                ui { value = client.state }
                return value
            }
            try {
                ui { client.connect() }
                await("connected") { state().connected }
                ui { client.playTracks(tracks, 0) }
                await("remote playback started", 45_000) { state().isPlaying }
                report("START queue=${state().queue.size}")
                assertEquals(count, state().queue.size)
                repeat(100) { i ->
                    val index = ((i + 1) * 37) % count
                    ui { client.queueJump(index) }
                    await("jump $i") { state().let { it.queueIndex == index && it.isPlaying } }
                    if (i % 10 == 9) report("JUMPS ${i + 1}")
                }
                ui { client.queueJump(0) }
                await("back to first") { state().let { it.queueIndex == 0 && it.isPlaying } }
                val start = SystemClock.elapsedRealtime()
                var last = state()
                var progressAt = start
                var reportAt = start
                var cover = MusicArtworkProvider.artworkUri(context, last.track!!)
                while (SystemClock.elapsedRealtime() - start < duration) {
                    Thread.sleep(1000)
                    val now = SystemClock.elapsedRealtime()
                    val current = state()
                    assertTrue("session disconnected", current.connected)
                    assertEquals("player error", null, current.errorMessage)
                    if (current.positionMs > last.positionMs || current.queueIndex != last.queueIndex) progressAt = now
                    assertTrue("playback stopped at ${current.queueIndex}", now - progressAt < 10_000)
                    val image = MusicArtworkProvider.artworkUri(context, current.track!!)
                    assertNotNull(image)
                    if (current.queueIndex == last.queueIndex) assertEquals(cover, image)
                    else assertEquals(last.queueIndex + 1, current.queueIndex)
                    assertTrue(repository.loadLyrics(current.track).synced)
                    if (now >= reportAt) {
                        val mb = android.os.Debug.getPss() / 1024
                        report("SOAK elapsed=${(now - start)/1000}s index=${current.queueIndex} pss=${mb}MiB")
                        reportAt = now + 60_000
                    }
                    last = current
                    cover = image
                }
                if (duration > 42_000) assertTrue("automatic advance", last.queueIndex > 0)
                report("COMPLETE elapsed=${(SystemClock.elapsedRealtime() - start)/1000}s index=${last.queueIndex}")
            } finally {
                ui { if (client.state.isPlaying) client.toggle() }
                await("paused") { !state().isPlaying }
                ui { client.disconnect() }
                context.stopService(Intent(context, PlaybackService::class.java))
            }
        }
    }

    @Test fun remoteScanAuthCoverLyricsAndConditionalRefresh() {
        newServer().use { server ->
            val url = "http://127.0.0.1:${server.port}/index.json"
            val id = repository.addRemoteSource("测试在线库", url, "wrong-token")
            await("wrong token becomes AUTH_REQUIRED") {
                repository.snapshot().sources.firstOrNull { it.id == id }?.status == SourceStatus.AUTH_REQUIRED
            }
            val authSource = repository.snapshot().sources.single { it.id == id }
            assertEquals(SourceKind.REMOTE, authSource.kind)
            assertFalse(authSource.available)
            assertTrue(repository.snapshot().tracks.isEmpty())

            repository.updateRemoteSource(id, "测试在线库", "test-token")
            await("correct token scans and downloads cover") {
                val source = repository.snapshot().sources.firstOrNull { it.id == id }
                source?.status == SourceStatus.READY && source.songCount == 1 &&
                    repository.snapshot().tracks.singleOrNull()?.coverPath != null
            }
            val source = repository.snapshot().sources.single { it.id == id }
            assertTrue(source.available)
            assertEquals("在线 · 测试在线库", repository.snapshot().tracks.single().sourceLabel)
            val track = repository.snapshot().tracks.single()
            assertEquals("远程歌曲", track.title)
            assertEquals("远程歌手", track.artist)
            assertEquals("远程专辑", track.album)
            assertEquals("audio/mpeg", track.mimeType)
            assertEquals(SourceKind.REMOTE, source.kind)
            assertTrue(track.contentUri.startsWith("http://127.0.0.1:${server.port}/audio/"))
            assertNotNull(MusicArtworkProvider.coverFile(context, track))
            assertNotNull(MusicArtworkProvider.artworkUri(context, track))

            val lyrics = repository.loadLyrics(track)
            assertTrue("remote LRC is parsed", lyrics.synced)
            assertEquals("远程歌词", lyrics.lines.first().text)
            val lyricCache = java.io.File(java.io.File(context.filesDir, "lyrics"), RemoteLibrary.sha256Hex(track.identity) + ".lrc")
            assertTrue("LRC is cached locally", lyricCache.isFile && lyricCache.length() > 0)

            repository.scanSource(id)
            await("conditional refresh returns 304") {
                server.notModifiedResponses.get() > 0 &&
                    repository.snapshot().sources.single { it.id == id }.status == SourceStatus.READY &&
                    repository.snapshot().sources.single { it.id == id }.detail.startsWith("在线曲库已是最新")
            }
            assertEquals(1, repository.snapshot().tracks.size)
            assertEquals(1, repository.snapshot().tracks.count { it.available })
        }
    }

    @Test fun removingAndReaddingRemoteSourcePreservesPlaylistFavoriteAndPlayCount() {
        newServer().use { server ->
            val url = "http://127.0.0.1:${server.port}/index.json"
            val id = repository.addRemoteSource("在线收藏", url, "test-token")
            await("remote source scans") {
                repository.snapshot().sources.firstOrNull { it.id == id }?.status == SourceStatus.READY &&
                    repository.snapshot().tracks.size == 1
            }
            val track = repository.snapshot().tracks.single()
            val playlist = repository.createPlaylist("混合歌单")
            repository.addToPlaylist(playlist, listOf(track.id))
            assertTrue(repository.toggleFavorite(track.id))
            repository.recordPlay(track.id)
            await("play count persisted") { repository.resolveTrack(track.id)?.playCount == 1L }

            repository.removeSource(id)
            await("removed source clears library link") { repository.snapshot().tracks.isEmpty() }
            val retained = repository.tracksForPlaylist(playlist).single()
            assertEquals(track.id, retained.id)
            assertFalse(retained.available)
            assertTrue(repository.isFavorite(track.id))
            assertEquals(1L, repository.resolveTrack(track.id)?.playCount)
            assertEquals(null, context.getSharedPreferences(RemoteLibrary.TOKEN_PREFS, Context.MODE_PRIVATE)
                .getString(RemoteLibrary.tokenKey(id), null))

            val readded = repository.addRemoteSource("在线收藏", url, "test-token")
            await("re-added source restores availability") {
                repository.snapshot().sources.firstOrNull { it.id == readded }?.status == SourceStatus.READY &&
                    repository.snapshot().tracks.size == 1 && repository.snapshot().tracks.single().available
            }
            assertEquals(track.id, repository.snapshot().tracks.single().id)
            assertEquals(listOf(track.id), repository.tracksForPlaylist(playlist).map { it.id })
            assertTrue(repository.isFavorite(track.id))
            assertEquals(1L, repository.resolveTrack(track.id)?.playCount)
        }
    }

    @Test fun remotePlaybackDataSourceUsesAuthCachesAudioAndOfflineGating() {
        newServer().use { server ->
            val url = "http://127.0.0.1:${server.port}/index.json"
            val id = repository.addRemoteSource("在线播放", url, "test-token")
            await("remote source ready") {
                repository.snapshot().sources.firstOrNull { it.id == id }?.status == SourceStatus.READY &&
                    repository.snapshot().tracks.singleOrNull()?.coverPath != null
            }
            val track = repository.snapshot().tracks.single()
            val factory = RemotePlaybackDataSourceFactory(
                context, app.remoteMediaCache,
                { candidate -> repository.isRemoteUrl(candidate) },
                { candidate -> repository.remoteAuthHeaders(candidate) },
            )
            var player: ExoPlayer? = null
            try {
                ui {
                    val created = ExoPlayer.Builder(context)
                        .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(factory))
                        .build()
                    player = created
                    created.setMediaItem(MediaItem.Builder()
                        .setUri(track.contentUri).setMimeType(track.mimeType).build())
                    created.prepare()
                    created.play()
                }
                await("remote track plays through auth/cache data source") {
                    var playing = false
                    ui { playing = player?.isPlaying == true }
                    playing && server.audioRequests.get() > 0
                }
                await("played bytes enter the 960 MB audio cache") {
                    File(context.filesDir, "remote-audio-cache").walkTopDown().any { it.isFile && it.length() > 0 }
                }
            } finally {
                ui { player?.release(); player = null }
            }

            server.failConnections = true
            repository.scanSource(id)
            await("failed refresh marks source offline") {
                repository.snapshot().sources.firstOrNull { it.id == id }?.status == SourceStatus.OFFLINE &&
                    repository.resolveTrack(track.id)?.available == false
            }
            assertTrue("offline source tracks stay listed", repository.snapshot().sources.single { it.id == id }.songCount == 1)
            server.failConnections = false
            repository.scanSource(id)
            await("recovered source is ready again") {
                repository.snapshot().sources.firstOrNull { it.id == id }?.status == SourceStatus.READY &&
                    repository.resolveTrack(track.id)?.available == true
            }
        }
    }

    @Test fun preloadNextThreeTracksAndReuseCacheOnPlayback() {
        newServer(trackCount = 4).use { server ->
            val url = "http://127.0.0.1:${server.port}/index.json"
            val id = repository.addRemoteSource("预载测试", url, "test-token")
            await("four remote tracks ready with covers") {
                val source = repository.snapshot().sources.firstOrNull { it.id == id }
                source?.status == SourceStatus.READY && source.songCount == 4 &&
                    repository.snapshot().tracks.size == 4 && repository.snapshot().tracks.all { it.coverPath != null }
            }
            val tracks = repository.snapshot().tracks.sortedBy { it.title }
            assertEquals(listOf("远程歌曲", "远程歌曲 2", "远程歌曲 3", "远程歌曲 4"), tracks.map { it.title })

            val preloader = RemotePreloader(
                app.remoteMediaCache,
                { candidate -> repository.remoteAuthHeaders(candidate) },
                { track -> repository.loadLyrics(track) },
            )
            var player: ExoPlayer? = null
            try {
                preloader.setTargets(tracks.drop(1))
                await("preloader fetches next three tracks") {
                    (2..4).all { server.audioRequestsFor(it) > 0 }
                }
                await("preloaded audio is fully cached") {
                    val cache = app.remoteMediaCache.audioCache
                    tracks.drop(1).all { track ->
                        val length = ContentMetadata.getContentLength(cache.getContentMetadata(track.contentUri))
                        length > 0 && cache.getCachedBytes(track.contentUri, 0, length) >= length
                    }
                }
                await("preloader also warms next lyrics cache") {
                    tracks.drop(1).all { track ->
                        File(context.filesDir, "lyrics/${RemoteLibrary.sha256Hex(track.identity)}.lrc").isFile
                    }
                }

                val preloaded = tracks[1]
                val requestsBefore = server.audioRequestsFor(2)
                val factory = RemotePlaybackDataSourceFactory(
                    context, app.remoteMediaCache,
                    { candidate -> repository.isRemoteUrl(candidate) },
                    { candidate -> repository.remoteAuthHeaders(candidate) },
                )
                ui {
                    val created = ExoPlayer.Builder(context)
                        .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(factory))
                        .build()
                    player = created
                    created.setMediaItem(MediaItem.Builder()
                        .setUri(preloaded.contentUri).setMimeType(preloaded.mimeType).build())
                    created.prepare()
                    created.play()
                }
                await("preloaded track plays") {
                    var playing = false
                    ui { playing = player?.isPlaying == true }
                    playing
                }
                Thread.sleep(250)
                assertEquals("playback reuses preloaded cache without another request",
                    requestsBefore, server.audioRequestsFor(2))

                preloader.clear()
                server.failConnections = true
                preloader.setTargets(listOf(tracks[0]))
                Thread.sleep(400)
                assertEquals(SourceStatus.READY, repository.snapshot().sources.single { it.id == id }.status)
                server.failConnections = false
            } finally {
                preloader.release()
                ui { player?.release(); player = null }
            }
        }
    }

    @Test fun databaseMigrationV3ToV4PreservesExistingData() {
        val dbName = "remote-migration-test.db"
        context.deleteDatabase(dbName)
        val file = context.getDatabasePath(dbName)
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            db.execSQL("""CREATE TABLE sources (
                id INTEGER PRIMARY KEY AUTOINCREMENT, tree_uri TEXT NOT NULL UNIQUE, name TEXT NOT NULL,
                path TEXT NOT NULL, removable INTEGER NOT NULL, status TEXT NOT NULL, available INTEGER NOT NULL DEFAULT 1,
                progress INTEGER NOT NULL DEFAULT -1, detail TEXT NOT NULL DEFAULT '', scanned_at INTEGER NOT NULL DEFAULT 0)""")
            db.execSQL("""CREATE TABLE tracks (
                id INTEGER PRIMARY KEY AUTOINCREMENT, identity TEXT NOT NULL UNIQUE, title TEXT NOT NULL,
                artist TEXT NOT NULL, album TEXT NOT NULL, duration INTEGER NOT NULL DEFAULT 0,
                file_name TEXT NOT NULL, mime TEXT NOT NULL DEFAULT '', cover_path TEXT,
                size INTEGER NOT NULL DEFAULT -1, modified INTEGER NOT NULL DEFAULT 0,
                added_at INTEGER NOT NULL DEFAULT 0, play_count INTEGER NOT NULL DEFAULT 0)""")
            db.execSQL("""CREATE TABLE source_tracks (
                source_id INTEGER NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
                track_id INTEGER NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                uri TEXT NOT NULL, lyrics_uri TEXT, active INTEGER NOT NULL DEFAULT 1,
                PRIMARY KEY(source_id, track_id))""")
            db.execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, favorite INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("""CREATE TABLE playlist_tracks (
                playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
                track_id INTEGER NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                position INTEGER NOT NULL, PRIMARY KEY(playlist_id, track_id))""")
            db.execSQL("CREATE TABLE state (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("INSERT INTO sources(id, tree_uri, name, path, removable, status, available, scanned_at) VALUES(1, 'content://tree', '旧来源', '内置存储/Music', 0, 'READY', 1, 123)")
            db.execSQL("INSERT INTO tracks(id, identity, title, artist, album, duration, file_name, mime, size, modified, added_at, play_count) VALUES(7, 'file:/music/a.mp3', '旧歌', '旧歌手', '旧专辑', 1000, 'a.mp3', 'audio/mpeg', 500, 42, 111, 5)")
            db.execSQL("INSERT INTO source_tracks(source_id, track_id, uri, active) VALUES(1, 7, 'file:///music/a.mp3', 1)")
            db.execSQL("INSERT INTO playlists(id, name, favorite) VALUES(1, '收藏', 1)")
            db.execSQL("INSERT INTO playlists(id, name, favorite) VALUES(2, '旧歌单', 0)")
            db.execSQL("INSERT INTO playlist_tracks(playlist_id, track_id, position) VALUES(1, 7, 0)")
            db.execSQL("INSERT INTO playlist_tracks(playlist_id, track_id, position) VALUES(2, 7, 0)")
            db.execSQL("INSERT INTO state(key, value) VALUES('queue', '{\"ids\":[7],\"index\":0,\"position\":321,\"mode\":\"SHUFFLE\"}')")
            db.version = 3
        } finally {
            db.close()
        }
        val upgraded = MusicDatabase(context, dbName)
        try {
            val writable = upgraded.writableDatabase
            assertEquals(4, writable.version)
            writable.rawQuery("SELECT kind, etag, last_modified FROM sources WHERE id = 1", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("LOCAL", c.getString(0))
                assertTrue(c.isNull(1))
                assertTrue(c.isNull(2))
            }
            writable.rawQuery("SELECT title, added_at, play_count FROM tracks WHERE id = 7", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("旧歌", c.getString(0))
                assertEquals(111L, c.getLong(1))
                assertEquals(5L, c.getLong(2))
            }
            writable.rawQuery("SELECT COUNT(*) FROM playlist_tracks WHERE track_id = 7", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(2, c.getInt(0))
            }
            writable.rawQuery("SELECT value FROM state WHERE key = 'queue'", null).use { c ->
                assertTrue(c.moveToFirst())
                assertTrue(c.getString(0).contains("\"position\":321"))
            }
        } finally {
            upgraded.close()
            context.deleteDatabase(dbName)
        }
    }
}

private class FakeRemoteServer(
    private val audio: ByteArray,
    private val cover: ByteArray,
    private val lyrics: ByteArray,
    private val trackCount: Int = 1,
) : Closeable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int = server.localPort
    @Volatile var requiredToken: String = "test-token"
    @Volatile var failConnections = false
    @Volatile var onAudio: ((track: Int, attempt: Int) -> Int)? = null
    val indexRequests = AtomicInteger()
    val notModifiedResponses = AtomicInteger()
    val audioRequests = AtomicInteger()
    @Volatile var holdFirstLyric = false
    val firstLyricStarted = CountDownLatch(1)
    val releaseLyric = CountDownLatch(1)
    val firstLyricRequests = AtomicInteger()
    private val clients = Executors.newFixedThreadPool(5)
    private val trackAudioRequests = ConcurrentHashMap<Int, AtomicInteger>()

    fun audioRequestsFor(track: Int): Int = trackAudioRequests[track]?.get() ?: 0
    private val running = AtomicBoolean(true)
    private val thread = Thread({
        while (running.get()) {
            val client = try { server.accept() } catch (_: Exception) { break }
            clients.execute { runCatching { client.use { handle(it) } } }
        }
    }, "FakeRemoteServer").apply { isDaemon = true; start() }

    private fun readLine(input: InputStream): String? {
        val builder = StringBuilder()
        while (true) {
            val value = input.read()
            if (value < 0) return if (builder.isEmpty()) null else builder.toString()
            if (value == '\n'.code) return builder.toString().trimEnd('\r')
            builder.append(value.toChar())
        }
    }

    private fun handle(socket: Socket) {
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2) return
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        if (failConnections) return
        if (headers["authorization"] != "Bearer $requiredToken") {
            respond(output, 401, "application/json", ByteArray(0), mapOf("WWW-Authenticate" to "Bearer"))
            return
        }
        val path = parts[1].substringBefore('?')
        if (path == "/index.json") {
            indexRequests.incrementAndGet()
            val etag = "\"index-v1\""
            if (headers["if-none-match"] == etag) {
                notModifiedResponses.incrementAndGet()
                respond(output, 304, null, null, mapOf("ETag" to etag))
                return
            }
            val body = indexJson().toByteArray(Charsets.UTF_8)
            respond(output, 200, "application/json", body, mapOf("ETag" to etag))
            return
        }
        val audioMatch = Regex("^/audio/track(\\d+)\\.mp3$").matchEntire(path)
        if (audioMatch != null) {
            val track = audioMatch.groupValues[1].toIntOrNull()
            if (track != null && track in 1..trackCount) {
                audioRequests.incrementAndGet()
                val attempt = trackAudioRequests.computeIfAbsent(track) { AtomicInteger() }.incrementAndGet()
                val response = onAudio?.invoke(track, attempt) ?: 200
                if (response == 0) return
                if (response == -1) {
                    output.write(("HTTP/1.1 200 OK\r\nContent-Length: ${audio.size}\r\n" +
                        "Content-Type: audio/mpeg\r\nConnection: close\r\n\r\n").toByteArray())
                    output.write(audio, 0, 16_384)
                    output.flush()
                    return
                }
                if (response != 200) {
                    respond(output, response, "text/plain", ByteArray(0))
                    return
                }
                serveAudio(output, headers["range"])
                return
            }
        }
        val coverMatch = Regex("^/covers/track(\\d+)\\.jpg$").matchEntire(path)
        val coverTrack = coverMatch?.groupValues?.get(1)?.toIntOrNull()
        if (coverTrack != null && coverTrack in 1..trackCount) {
            respond(output, 200, "image/jpeg", cover, mapOf("ETag" to "\"cover-v1\""))
            return
        }
        val lyricsMatch = Regex("^/lyrics/track(\\d+)\\.lrc$").matchEntire(path)
        val lyricsTrack = lyricsMatch?.groupValues?.get(1)?.toIntOrNull()
        if (lyricsTrack != null && lyricsTrack in 1..trackCount) {
            if (lyricsTrack == 1) {
                firstLyricRequests.incrementAndGet()
                firstLyricStarted.countDown()
                if (holdFirstLyric) releaseLyric.await(10, TimeUnit.SECONDS)
            }
            respond(output, 200, "text/plain; charset=utf-8", lyrics, mapOf("ETag" to "\"lyrics-v1\""))
            return
        }
        respond(output, 404, "text/plain", ByteArray(0))
    }

    private fun indexJson(): String {
        val tracks = (1..trackCount).joinToString(",") { number ->
            val title = if (number == 1) "远程歌曲" else "远程歌曲 $number"
            """{"id":"track$number","title":"$title","artist":"远程歌手","album":"远程专辑","durationMs":28000,"mime":"audio/mpeg","size":${audio.size},"url":"audio/track$number.mp3","coverUrl":"covers/track$number.jpg","lyricsUrl":"lyrics/track$number.lrc","updatedAt":111}"""
        }
        return """{"version":1,"name":"Fake Remote","updatedAt":123456,"tracks":[$tracks]}"""
    }

    private fun serveAudio(output: OutputStream, range: String?) {
        val etag = "\"audio-v1\""
        if (range != null && range.startsWith("bytes=")) {
            val spec = range.removePrefix("bytes=").substringBefore(',')
            val startText = spec.substringBefore('-')
            val endText = spec.substringAfter('-')
            val start = if (startText.isEmpty()) 0 else startText.toIntOrNull() ?: 0
            val end = if (endText.isEmpty()) audio.size - 1 else minOf(endText.toIntOrNull() ?: (audio.size - 1), audio.size - 1)
            if (start > end || start >= audio.size) {
                respond(output, 416, "text/plain", ByteArray(0), mapOf("ETag" to etag, "Content-Range" to "bytes */${audio.size}"))
                return
            }
            respond(output, 206, "audio/mpeg", audio.copyOfRange(start, end + 1),
                mapOf("ETag" to etag, "Content-Range" to "bytes $start-$end/${audio.size}", "Accept-Ranges" to "bytes"))
        } else {
            respond(output, 200, "audio/mpeg", audio, mapOf("ETag" to etag, "Accept-Ranges" to "bytes"))
        }
    }

    private fun respond(
        output: OutputStream,
        code: Int,
        contentType: String?,
        body: ByteArray?,
        headers: Map<String, String> = emptyMap(),
    ) {
        val reason = when (code) {
            200 -> "OK"; 206 -> "Partial Content"; 304 -> "Not Modified"; 401 -> "Unauthorized"
            404 -> "Not Found"; 416 -> "Range Not Satisfiable"; else -> "Error"
        }
        val builder = StringBuilder("HTTP/1.1 $code $reason\r\nConnection: close\r\n")
        if (contentType != null) builder.append("Content-Type: $contentType\r\n")
        if (body != null) builder.append("Content-Length: ${body.size}\r\n")
        for ((name, value) in headers) builder.append("$name: $value\r\n")
        builder.append("\r\n")
        output.write(builder.toString().toByteArray(Charsets.ISO_8859_1))
        if (body != null && code != 304) output.write(body)
        output.flush()
    }

    override fun close() {
        running.set(false)
        runCatching { server.close() }
        runCatching { thread.join(1000) }
        clients.shutdownNow()
    }
}
