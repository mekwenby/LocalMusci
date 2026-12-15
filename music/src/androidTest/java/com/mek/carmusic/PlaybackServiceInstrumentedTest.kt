package com.mek.carmusic

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Uses real codecs and a test-APK-only SAF provider; never adds sample tracks to the shipped app. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaybackServiceInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val repository get() = (context.applicationContext as MusicApplication).repository
    private lateinit var client: PlaybackClient
    private var activity: Activity? = null
    private var systemController: MediaController? = null

    @Before fun prepare() {
        TestFixtures.call(context, "reset")
        repository.snapshot().sources.forEach { repository.removeSource(it.id) }
        repository.saveQueue(SavedQueue())
        val primary = TestFixtures.call(context, "grant", "primary:Music")!!.getString("treeUri")!!
        val usb = TestFixtures.call(context, "grant", "USB:Music")!!.getString("treeUri")!!
        repository.addSource(Uri.parse(primary))
        repository.addSource(Uri.parse(usb))
        await("fixture indexing") {
            val library = repository.snapshot()
            library.sources.size == 2 && library.sources.all { it.status == SourceStatus.READY } &&
                library.tracks.count { it.available } >= 6
        }
        // Android 15+ only grants audio focus while an activity or media foreground service is active.
        activity = instrumentation.startActivitySync(Intent(Intent.ACTION_MAIN).apply {
            component = ComponentName(context.packageName, "${context.packageName}.MainActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        client = ui { PlaybackClient(context) }
    }

    @After fun cleanup() {
        if (::client.isInitialized) ui {
            if (client.state.isPlaying) client.toggle()
            client.disconnect()
            systemController?.release()
            systemController = null
            activity?.finish()
            activity = null
        }
        TestFixtures.call(context, "reconnect", "USB:Music")
        context.stopService(Intent(context, PlaybackService::class.java))
    }

    @Test fun pendingQueueCommandsSeekAndBackgroundPlaybackSurviveServiceRestartPaused() {
        val track = repository.snapshot().tracks.first { it.fileName.endsWith(".mp3", true) && it.durationMs > 10_000 }
        // playTracks has to work before the asynchronous MediaController connection has finished.
        ui { client.playTracks(listOf(track)) }
        await("MP3 playback") { state().isPlaying && state().track?.id == track.id }
        ui { client.setMode(PlayMode.REPEAT_ONE); client.seekTo(7_000) }
        await("seek and repeat mode") { state().positionMs >= 7_000 && state().mode == PlayMode.REPEAT_ONE }
        ui { client.disconnect() }
        context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        SystemClock.sleep(500)
        val controller = connectSystemController()
        assertTrue(ui { controller.isPlaying })
        assertEquals(track.title, ui { controller.mediaMetadata.title.toString() })
        assertEquals(track.album, ui { controller.mediaMetadata.albumTitle.toString() })
        ui { controller.pause() }
        await("pause persisted") { repository.restoredQueue().positionMs >= 7_000 }
        val before = repository.restoredQueue()
        ui {
            controller.release(); systemController = null
            activity?.finish(); activity = null
        }
        instrumentation.waitForIdleSync()
        context.stopService(Intent(context, PlaybackService::class.java))
        instrumentation.waitForIdleSync()
        SystemClock.sleep(500)
        ui { client.connect() }
        await("paused restored queue") { state().connected && state().track?.id == track.id }
        assertFalse(state().isPlaying)
        assertEquals(PlayMode.REPEAT_ONE, state().mode)
        assertEquals(before.trackIds, state().queue.map { it.id })
        assertTrue(kotlin.math.abs(state().positionMs - before.positionMs) < 1_000)
    }

    @Test fun disconnectedUsbPausesWithoutDroppingQueueAndReconnectRequiresUserPlay() {
        val tracks = repository.snapshot().tracks.filter { it.contentUri.contains("USB") && it.available }
        val track = tracks.first { it.fileName.endsWith(".ogg", true) }
        val selected = tracks.indexOf(track)
        ui { client.playTracks(tracks, selected) }
        await("USB playback") { state().isPlaying && state().track?.id == track.id }
        ui { client.seekTo(5_000) }
        await("USB seek") { state().positionMs >= 5_000 }
        TestFixtures.call(context, "disconnect", "USB:Music")
        repository.refreshSourceAvailability()
        await("USB pause") { state().track?.available == false && !state().isPlaying }
        val paused = state().positionMs
        assertEquals(track.id, state().track?.id)
        assertEquals(tracks.map { it.id }, state().queue.map { it.id })
        assertNotNull(state().errorMessage)
        val controller = connectSystemController()
        ui { controller.play() }
        SystemClock.sleep(300)
        assertFalse(ui { controller.isPlaying })
        TestFixtures.call(context, "reconnect", "USB:Music")
        repository.refreshSourceAvailability()
        await("USB reconnect") { state().track?.available == true }
        assertFalse(state().isPlaying)
        assertTrue(kotlin.math.abs(state().positionMs - paused) < 1_000)
        ui { client.toggle() }
        await("explicit USB resume") { state().isPlaying && state().positionMs >= paused }
    }

    @Test fun actualPlayCountsDeduplicatePauseSeekAndFocusButCountReselectionNextAndReplay() {
        ui { client.connect() }
        await("connected before play-count baseline") { state().connected }
        if (state().isPlaying) ui { client.toggle() }
        await("paused before play-count baseline") { !state().isPlaying }
        val tracks = listOf("晚风.mp3", "微光.flac").map { name ->
            repository.snapshot().tracks.single { it.fileName == name && !it.contentUri.contains("USB") }
        }
        val firstBase = playCount(tracks[0].id)
        val secondBase = playCount(tracks[1].id)
        ui { client.setMode(PlayMode.SEQUENTIAL); client.playTracks(tracks) }
        await("first counted actual playback") { state().isPlaying && state().track?.id == tracks[0].id }
        awaitStablePlayCount(tracks[0].id, firstBase + 1)
        assertStablePlayCount(tracks[1].id, secondBase)

        ui { client.toggle() }
        await("pause keeps one counted playback") { !state().isPlaying }
        ui { client.seekTo(4_000) }
        await("paused seek is not another playback") { !state().isPlaying && state().positionMs >= 4_000 }
        assertStablePlayCount(tracks[0].id, firstBase + 1)
        ui { client.toggle() }
        await("resume counted song") { state().isPlaying }
        assertStablePlayCount(tracks[0].id, firstBase + 1)

        val manager = context.getSystemService(AudioManager::class.java)
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { }.build()
        try {
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, ui { manager.requestAudioFocus(request) })
            await("focus suppresses counted song") { !state().isPlaying }
            assertStablePlayCount(tracks[0].id, firstBase + 1)
            ui { manager.abandonAudioFocusRequest(request) }
            await("focus resumes same counted song") { state().isPlaying }
            assertStablePlayCount(tracks[0].id, firstBase + 1)
        } finally {
            ui { manager.abandonAudioFocusRequest(request) }
        }

        ui { client.queueJump(0) }
        await("explicit same-song selection plays from start") {
            state().isPlaying && state().track?.id == tracks[0].id && state().positionMs < 3_000
        }
        awaitStablePlayCount(tracks[0].id, firstBase + 2)
        ui { client.playTracks(tracks) }
        await("explicit queue replacement reselects the same song") { state().isPlaying && state().track?.id == tracks[0].id }
        awaitStablePlayCount(tracks[0].id, firstBase + 3)
        ui { client.next() }
        await("manual next counts the next song") { state().isPlaying && state().track?.id == tracks[1].id }
        awaitStablePlayCount(tracks[1].id, secondBase + 1)
        val controller = connectSystemController()
        val duration = state().durationMs
        assertTrue(duration > 10_000)
        ui { client.seekTo(duration - 300) }
        await("last queue item reaches natural end") { !state().isPlaying && ui { controller.playbackState == Player.STATE_ENDED } }
        assertFalse(state().isPlaying)
        assertStablePlayCount(tracks[1].id, secondBase + 1)
        ui { controller.play() }
        await("explicit PLAY replays ended song") {
            state().isPlaying && state().track?.id == tracks[1].id && state().positionMs < 3_000
        }
        awaitStablePlayCount(tracks[1].id, secondBase + 2)
        assertStablePlayCount(tracks[0].id, firstBase + 3)
    }

    @Test fun failedPreparationDoesNotCountButAutoRepeatAndRestoredExplicitResumeDo() {
        ui { client.connect() }
        await("connected before failed-play baseline") { state().connected }
        if (state().isPlaying) ui { client.toggle() }
        await("paused before failed-play baseline") { !state().isPlaying }
        val failed = repository.snapshot().tracks.first { it.fileName.endsWith(".wav", true) && it.available }
        val failedBase = playCount(failed.id)
        TestFixtures.call(context, "delete", android.provider.DocumentsContract.getDocumentId(Uri.parse(failed.contentUri)))
        ui { client.playTrack(failed) }
        await("deleted file cannot actually play") {
            state().track?.id == failed.id && state().errorMessage != null && !state().isPlaying
        }
        assertStablePlayCount(failed.id, failedBase)

        val tracks = listOf("晚风.mp3", "微光.flac").map { name ->
            repository.snapshot().tracks.single { it.fileName == name && !it.contentUri.contains("USB") }
        }
        val firstBase = playCount(tracks[0].id)
        val secondBase = playCount(tracks[1].id)
        ui { client.setMode(PlayMode.SEQUENTIAL); client.playTracks(tracks) }
        await("first song before automatic transition") { state().isPlaying && state().track?.id == tracks[0].id }
        awaitStablePlayCount(tracks[0].id, firstBase + 1)
        val firstDuration = state().durationMs
        assertTrue(firstDuration > 10_000)
        ui { client.seekTo(firstDuration - 300) }
        await("natural next transition starts another song") { state().isPlaying && state().track?.id == tracks[1].id }
        awaitStablePlayCount(tracks[1].id, secondBase + 1)
        ui { client.setMode(PlayMode.REPEAT_ONE) }
        await("repeat-one applied before cycle") { state().mode == PlayMode.REPEAT_ONE }
        val secondDuration = state().durationMs
        assertTrue(secondDuration > 10_000)
        ui { client.seekTo(secondDuration - 300) }
        await("same-song repeat cycle returns to start") {
            state().isPlaying && state().track?.id == tracks[1].id && state().positionMs < 3_000 &&
                playCount(tracks[1].id) >= secondBase + 2
        }
        awaitStablePlayCount(tracks[1].id, secondBase + 2)
        assertStablePlayCount(tracks[0].id, firstBase + 1)

        ui { client.toggle() }
        await("pause before counted service recreation") { !state().isPlaying }
        await("counted queue persisted") {
            repository.restoredQueue().let { it.trackIds == tracks.map { track -> track.id } && it.index == 1 && it.mode == PlayMode.REPEAT_ONE }
        }
        val (oldService, connection) = bindPlaybackServiceInstance()
        ui {
            context.unbindService(connection)
            client.disconnect()
            activity?.finish(); activity = null
        }
        instrumentation.waitForIdleSync()
        ui { context.stopService(Intent(context, PlaybackService::class.java)) }
        await("old counted service releases its session") {
            ui { PlaybackService::class.java.getDeclaredField("session").apply { isAccessible = true }.get(oldService) == null }
        }
        ui { client.connect() }
        await("counted queue restores without audio") {
            state().connected && state().track?.id == tracks[1].id && state().queue.map { it.id } == tracks.map { it.id }
        }
        assertFalse(state().isPlaying)
        assertStablePlayCount(tracks[1].id, secondBase + 2)
        // Give the resumed player a visible activity for Android 15+ audio-focus admission.
        activity = instrumentation.startActivitySync(Intent(Intent.ACTION_MAIN).apply {
            component = ComponentName(context.packageName, "${context.packageName}.MainActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        ui { client.toggle() }
        await("first explicit playback in restored service") { state().isPlaying && state().track?.id == tracks[1].id }
        awaitStablePlayCount(tracks[1].id, secondBase + 3)
        assertStablePlayCount(failed.id, failedBase)
    }

    @Test fun unavailableFileReportsErrorAndDoesNotAutoSkipOrClearLibrary() {
        val tracks = repository.snapshot().tracks.filter { it.available }
        val selected = tracks.indexOfFirst { it.fileName.endsWith(".wav", true) }
        assertTrue(selected >= 0)
        val track = tracks[selected]
        val documentId = android.provider.DocumentsContract.getDocumentId(Uri.parse(track.contentUri))
        TestFixtures.call(context, "delete", documentId)
        ui { client.playTracks(tracks, selected) }
        await("unavailable file error") { state().track?.id == track.id && state().errorMessage != null && !state().isPlaying }
        assertEquals(track.id, state().track?.id)
        assertEquals(tracks.map { it.id }, state().queue.map { it.id })
        assertEquals(tracks.size, repository.snapshot().tracks.size)
    }

    @Test fun transientNavigationFocusPausesAndReturnsToTheSameSong() {
        val track = repository.snapshot().tracks.first { it.fileName.endsWith(".flac", true) }
        ui { client.playTrack(track) }
        await("FLAC playback") { state().isPlaying }
        val manager = context.getSystemService(AudioManager::class.java)
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { }.build()
        try {
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, ui { manager.requestAudioFocus(request) })
            await("transient navigation focus") { !state().isPlaying }
            assertEquals(track.id, state().track?.id)
            ui { manager.abandonAudioFocusRequest(request) }
            await("focus return") { state().isPlaying }
            assertEquals(track.id, state().track?.id)
        } finally {
            ui { manager.abandonAudioFocusRequest(request) }
        }
    }

    @Test fun overlappingSourceRemovalPreservesPositionUsingAlternateAuthorization() {
        val parent = repository.snapshot().sources.first {
            android.provider.DocumentsContract.getTreeDocumentId(Uri.parse(it.treeUri)) == "primary:Music"
        }
        val childUri = TestFixtures.call(context, "grant", "primary:Music/子目录")!!.getString("treeUri")!!
        val child = repository.addSource(Uri.parse(childUri))
        await("overlapping child indexing") { repository.snapshot().sources.any { it.id == child && it.status == SourceStatus.READY } }
        val track = repository.snapshot().tracks.first { it.fileName.endsWith(".mp3", true) && it.durationMs > 10_000 }
        ui { client.playTrack(track) }
        await("overlapping source playback") { state().isPlaying }
        ui { client.seekTo(6_000) }
        await("position before removing source") { state().positionMs >= 6_000 }
        val position = state().positionMs
        repository.removeSource(parent.id)
        await("alternate authorization playback") {
            val current = state()
            val currentTrack = current.track
            currentTrack != null && currentTrack.id == track.id && currentTrack.available &&
                currentTrack.contentUri != track.contentUri && current.isPlaying && current.positionMs >= position
        }
        assertEquals(listOf(track.id), state().queue.map { it.id })
    }

    @Test fun taskRemovalDuringNavigationFocusKeepsPlaybackIntentButUserPauseStillStopsForeground() {
        val track = repository.snapshot().tracks.first { it.fileName.endsWith(".flac", true) }
        ui { client.playTrack(track) }
        await("playing before task removal") { state().isPlaying }
        val (service, connection) = bindPlaybackServiceInstance()
        val manager = context.getSystemService(AudioManager::class.java)
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { }.build()
        try {
            await("foreground before transient focus") { ui { service.isPlaybackOngoing } }
            assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, ui { manager.requestAudioFocus(request) })
            await("focus suppresses output but retains intent") {
                !state().isPlaying && ui { service.sessions.single().player.playWhenReady }
            }
            ui { service.onTaskRemoved(null) }
            assertTrue(ui { service.sessions.single().player.playWhenReady })
            ui { manager.abandonAudioFocusRequest(request) }
            await("same song resumes after task removal and navigation") { state().isPlaying && state().track?.id == track.id }
            ui { client.toggle() }
            await("explicit user pause") { !state().isPlaying }
            ui { service.onTaskRemoved(null) }
            await("paused task removal exits foreground") { ui { !service.isPlaybackOngoing } }
            assertFalse(ui { service.sessions.single().player.playWhenReady })
            assertEquals(track.id, repository.restoredQueue().trackIds.single())
        } finally {
            ui { manager.abandonAudioFocusRequest(request); context.unbindService(connection) }
        }
    }

    @Test fun testPackageCannotConnectAsUntrustedController() {
        val future = ui {
            MediaController.Builder(instrumentation.context,
                SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }
        try {
            val foreign = future.get(10, TimeUnit.SECONDS)
            ui { foreign.release() }
            throw AssertionError("Untrusted test package obtained a session connection")
        } catch (expected: java.util.concurrent.ExecutionException) {
            assertNotNull(expected.cause)
        } finally {
            ui { MediaController.releaseFuture(future) }
        }
    }

    @Test fun flymeWorkerCallbacksControlPlayerAndServiceRecreationStaysPaused() {
        val tracks = listOf("晚风.mp3", "微光.flac", "沿途.m4a").map { name ->
            repository.snapshot().tracks.single { it.fileName == name && !it.contentUri.contains("USB") }
        }
        ui { client.playTracks(tracks) }
        await("playing before OEM worker callback") { state().isPlaying && state().track?.id == tracks[0].id }
        val closedActivity = activity!!
        ui { activity?.finish(); activity = null }
        await("Activity closes before OEM worker controls background player") { ui { closedActivity.isDestroyed } }
        val (service, connection) = bindPlaybackServiceInstance()
        try {
            assertTrue(flymeCommand(service, FlymeMediaCommand.Kind.PAUSE))
            await("OEM callback pauses actual player") {
                !state().isPlaying && ui { !service.sessions.single().player.playWhenReady }
            }
            assertTrue(flymeCommand(service, FlymeMediaCommand.Kind.SEEK, positionMs = 6_500))
            await("OEM seek updates paused player and saved position") {
                kotlin.math.abs(state().positionMs - 6_500) < 500 &&
                    kotlin.math.abs(repository.restoredQueue().positionMs - 6_500) < 500
            }
            assertTrue(flymeCommand(service, FlymeMediaCommand.Kind.SOURCE_CHANGED, value = 1, mediaId = "other-media-source"))
            instrumentation.waitForIdleSync()
            assertFalse("source notifications cannot resume a user-paused player", ui { service.sessions.single().player.playWhenReady })
            assertEquals(tracks[0].id, state().track?.id)

            assertTrue(flymeCommand(service, FlymeMediaCommand.Kind.NEXT))
            await("OEM next selects following track without cancelling pause") {
                state().track?.id == tracks[1].id && !state().isPlaying &&
                    ui { !service.sessions.single().player.playWhenReady }
            }
            assertTrue(flymeCommand(service, FlymeMediaCommand.Kind.PLAY))
            await("explicit OEM PLAY resumes actual audio") { state().isPlaying && state().track?.id == tracks[1].id }
            assertTrue(flymeCommand(service, FlymeMediaCommand.Kind.PAUSE))
            await("OEM pause before service recreation") { !state().isPlaying }
            assertTrue(flymeCommand(service, FlymeMediaCommand.Kind.SEEK, positionMs = 8_000))
            await("OEM position saved before service recreation") {
                kotlin.math.abs(repository.restoredQueue().positionMs - 8_000) < 500
            }
        } finally {
            ui { context.unbindService(connection) }
        }

        val saved = repository.restoredQueue()
        ui { client.disconnect(); activity?.finish(); activity = null }
        instrumentation.waitForIdleSync()
        ui { context.stopService(Intent(context, PlaybackService::class.java)) }
        await("old service releases its sole session") {
            ui { PlaybackService::class.java.getDeclaredField("session").apply { isAccessible = true }.get(service) == null }
        }
        assertFalse("stale OEM callbacks cannot control a destroyed service", flymeCommand(service, FlymeMediaCommand.Kind.PLAY))
        ui { client.connect() }
        await("OEM-controlled saved queue restores paused") {
            state().connected && state().track?.id == tracks[1].id && state().queue.map { it.id } == saved.trackIds
        }
        assertFalse(state().isPlaying)
        assertTrue(kotlin.math.abs(state().positionMs - saved.positionMs) < 500)
        val (recreated, recreatedConnection) = bindPlaybackServiceInstance()
        try {
            assertTrue("service was recreated", recreated !== service)
            assertTrue(flymeCommand(recreated, FlymeMediaCommand.Kind.SOURCE_CHANGED, value = 0))
            instrumentation.waitForIdleSync()
            assertFalse("restored source notification must not start audio", ui { recreated.sessions.single().player.playWhenReady })
            assertEquals(saved.trackIds, repository.restoredQueue().trackIds)
            assertTrue(kotlin.math.abs(repository.restoredQueue().positionMs - saved.positionMs) < 500)
        } finally {
            ui { context.unbindService(recreatedConnection) }
        }
    }

    @Test fun flymeSelectingAlreadyPlayingSourceReclaimsAndResendsUnchangedMetadata() {
        val track = repository.snapshot().tracks.single { it.fileName == "晚风.mp3" && !it.contentUri.contains("USB") }
        ui { client.playTrack(track); client.setMode(PlayMode.REPEAT_ONE) }
        await("playing before OEM source reselection") {
            state().isPlaying && state().track?.id == track.id && state().mode == PlayMode.REPEAT_ONE
        }
        val (service, connection) = bindPlaybackServiceInstance()
        try {
            val (worker, endpoint) = attachFlymeEndpoint(service)
            assertTrue(endpoint.events.containsAll(listOf(5, 8, 6)))
            endpoint.assertOnlineSourceReporting()

            val position = state().positionMs
            repeat(2) {
                onBridgeWorker(worker) { endpoint.events.clear() }
                assertTrue(endpoint.command(8) { writeInt(FlymeMediaProtocol.SOURCE_ONLINE) })
                instrumentation.waitForIdleSync()
                onBridgeWorker(worker) { }
                assertEquals("each explicit selection must request focus, refresh source, then resend state",
                    listOf(5, 8, 6), endpoint.events.toList())
                assertTrue(state().isPlaying)
                assertEquals(track.id, state().track?.id)
            }
            assertTrue("source reselection preserves playback position", state().positionMs >= position)

            assertTrue(endpoint.command(2))
            await("paused before informational source change") { !state().isPlaying }
            instrumentation.waitForIdleSync()
            onBridgeWorker(worker) { endpoint.events.clear() }
            assertTrue(endpoint.command(17) { writeInt(FlymeMediaProtocol.SOURCE_ONLINE); writeString("other.player") })
            instrumentation.waitForIdleSync()
            onBridgeWorker(worker) { }
            assertFalse("source change notifications cannot reclaim media focus", endpoint.events.contains(5))
            assertFalse("source change notifications cannot resume paused audio", ui { service.sessions.single().player.playWhenReady })
            for (unsupportedSource in listOf(0, 1)) {
                assertFalse("only the advertised source can select this app",
                    endpoint.command(8) { writeInt(unsupportedSource) })
            }
            instrumentation.waitForIdleSync()
            onBridgeWorker(worker) { }
            assertFalse("unsupported source selection cannot reclaim focus", endpoint.events.contains(5))
            assertFalse("unsupported source selection cannot resume audio", ui { service.sessions.single().player.playWhenReady })
        } finally {
            ui { context.unbindService(connection) }
        }
    }

    @Test fun flymePlaybackCallbacksRejectOfflineUsbAndReconnectNeedsExplicitPlay() {
        val track = repository.snapshot().tracks.first { it.contentUri.contains("USB") && it.fileName.endsWith(".ogg", true) }
        ui { client.playTrack(track) }
        await("USB playing before OEM callback regression") { state().isPlaying && state().track?.id == track.id }
        val (service, connection) = bindPlaybackServiceInstance()
        try {
            val (worker, endpoint) = attachFlymeEndpoint(service)
            endpoint.assertOnlineSourceReporting()
            assertTrue(flymeCommand(service, FlymeMediaCommand.Kind.SEEK, positionMs = 5_000))
            await("OEM USB seek applied") { state().positionMs >= 5_000 }
            TestFixtures.call(context, "disconnect", "USB:Music")
            repository.refreshSourceAvailability()
            await("USB disconnect pauses actual player and updates OEM admission") {
                state().track?.available == false && !state().isPlaying &&
                    ui { !service.sessions.single().player.playWhenReady }
            }
            instrumentation.waitForIdleSync()
            val pausedPosition = state().positionMs
            assertFalse("OEM PLAY rejects unavailable source", flymeCommand(service, FlymeMediaCommand.Kind.PLAY))
            assertFalse("OEM REPLAY rejects unavailable source", flymeCommand(service, FlymeMediaCommand.Kind.REPLAY))
            assertFalse("the valid OEM source still rejects unavailable USB files",
                endpoint.command(8) { writeInt(FlymeMediaProtocol.SOURCE_ONLINE) })
            instrumentation.waitForIdleSync()
            assertFalse(ui { service.sessions.single().player.playWhenReady })
            assertEquals(listOf(track.id), repository.restoredQueue().trackIds)
            assertTrue(kotlin.math.abs(state().positionMs - pausedPosition) < 500)

            TestFixtures.call(context, "reconnect", "USB:Music")
            repository.refreshSourceAvailability()
            await("USB reconnect makes current track available") { state().track?.available == true }
            assertTrue(flymeCommand(service, FlymeMediaCommand.Kind.SOURCE_CHANGED, value = FlymeMediaProtocol.SOURCE_ONLINE))
            instrumentation.waitForIdleSync()
            assertFalse("USB reconnection and source notification keep user pause", ui { service.sessions.single().player.playWhenReady })
            assertTrue(endpoint.command(8) { writeInt(FlymeMediaProtocol.SOURCE_ONLINE) })
            await("explicit advertised source selection resumes USB at saved position") {
                state().isPlaying && state().track?.id == track.id && state().positionMs >= pausedPosition - 500
            }
            onBridgeWorker(worker) { }
            endpoint.assertOnlineSourceReporting()
        } finally {
            ui { context.unbindService(connection) }
        }
    }

    private fun attachFlymeEndpoint(service: PlaybackService): Pair<Handler, SourceSelectionEndpoint> {
        val bridge = ui {
            PlaybackService::class.java.getDeclaredField("flymeBridge").apply { isAccessible = true }
                .get(service) as FlymeMediaBridge
        }
        val protocol = FlymeMediaBridge::class.java.getDeclaredField("protocol").apply { isAccessible = true }
            .get(bridge) as FlymeMediaProtocol
        val worker = FlymeMediaBridge::class.java.getDeclaredField("worker").apply { isAccessible = true }
            .get(bridge) as Handler
        val endpoint = SourceSelectionEndpoint(context.packageName)
        // Retain the actual player, service callback and bridge worker. Only the OEM service is
        // replaced with a Binder endpoint; no test API or sample media is exported by production.
        onBridgeWorker(worker) { protocol.obtainAndRegister(endpoint); protocol.updateSources() }
        ui { bridge.update(protocol.snapshot, requestActiveSource = true) }
        onBridgeWorker(worker) { }
        return worker to endpoint
    }

    private class SourceSelectionEndpoint(private val ownPackage: String) : Binder() {
        private val token = Binder()
        private lateinit var client: IBinder
        private lateinit var playbackInfo: IBinder
        private var sources: IntArray? = null
        private var currentSource = -1
        val events = CopyOnWriteArrayList<Int>()
        init { attachInterface(null, FlymeMediaProtocol.MEDIA_DESCRIPTOR) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface(FlymeMediaProtocol.MEDIA_DESCRIPTOR)
            val out = reply!!
            if (code == 19) {
                assertEquals(ownPackage, data.readString())
                client = data.readStrongBinder()!!
                out.writeNoException(); out.writeStrongBinder(token)
            } else {
                assertEquals(token, data.readStrongBinder())
                when (code) {
                    4, 5 -> { out.writeNoException(); out.writeInt(1) }
                    6 -> { playbackInfo = data.readStrongBinder()!!; out.writeNoException(); out.writeInt(1) }
                    7 -> { sources = data.createIntArray(); out.writeNoException() }
                    30 -> { data.createIntArray(); out.writeNoException() }
                    8 -> { currentSource = data.readInt(); out.writeNoException() }
                    10 -> { data.readLong(); out.writeNoException() }
                    42 -> { out.writeNoException(); out.writeString(ownPackage) }
                    else -> return false
                }
            }
            assertEquals(0, data.dataAvail())
            if (code in listOf(5, 8, 6)) events.add(code)
            return true
        }

        fun assertOnlineSourceReporting() {
            assertArrayEquals("outbound source list", intArrayOf(6), sources)
            assertEquals("outbound current source", 6, currentSource)
            assertArrayEquals("client source-list query", intArrayOf(6),
                query(client, 11, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { createIntArray() })
            assertEquals("client current-source query", 6,
                query(client, 12, FlymeMediaProtocol.CLIENT_DESCRIPTOR) { readInt() })
            assertEquals("playback metadata source", 6,
                query(playbackInfo, 9, FlymeMediaProtocol.PLAYBACK_DESCRIPTOR) { readInt() })
        }

        fun command(code: Int, write: Parcel.() -> Unit = {}): Boolean =
            query(client, code, FlymeMediaProtocol.CLIENT_DESCRIPTOR, write) { readInt() != 0 }

        private fun <T> query(target: IBinder, code: Int, descriptor: String,
            write: Parcel.() -> Unit = {}, read: Parcel.() -> T): T {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(descriptor)
                data.write()
                assertTrue(target.transact(code, data, reply, 0))
                reply.readException()
                return reply.read()
            } finally { data.recycle(); reply.recycle() }
        }
    }

    private fun onBridgeWorker(worker: Handler, action: () -> Unit) {
        val done = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        assertTrue(worker.post {
            try { action() } catch (caught: Throwable) { failure.set(caught) } finally { done.countDown() }
        })
        assertTrue("OEM bridge worker responds", done.await(10, TimeUnit.SECONDS))
        failure.get()?.let { throw it }
    }

    private fun connectSystemController(): MediaController {
        val future = ui { MediaController.Builder(context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
        return future.get(10, TimeUnit.SECONDS).also { systemController = it }
    }

    private fun bindPlaybackServiceInstance(): Pair<PlaybackService, ServiceConnection> {
        val binder = AtomicReference<IBinder>()
        val connected = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { binder.set(service); connected.countDown() }
            override fun onServiceDisconnected(name: ComponentName) { }
        }
        assertTrue(ui { context.bindService(Intent(context, PlaybackService::class.java)
            .setAction(MediaSessionService.SERVICE_INTERFACE), connection, Context.BIND_AUTO_CREATE) })
        try {
            assertTrue(connected.await(10, TimeUnit.SECONDS))
            // Media3's same-process binder owns a weak service reference. Invoking the lifecycle
            // callback here avoids adding a test-only command or exported access path to production.
            val instance = ui {
                val reference = binder.get().javaClass.getDeclaredField("serviceReference").apply { isAccessible = true }
                    .get(binder.get()) as WeakReference<*>
                reference.get() as PlaybackService
            }
            return instance to connection
        } catch (failure: Throwable) {
            ui { context.unbindService(connection) }
            throw failure
        }
    }
    private fun flymeCommand(service: PlaybackService, kind: FlymeMediaCommand.Kind,
        value: Int = 0, positionMs: Long = 0, mediaId: String? = null): Boolean {
        assertFalse("OEM command entry is exercised from a worker, not the player looper", Looper.myLooper() == Looper.getMainLooper())
        // Exercise the production callback entry without exporting a test-only command or
        // replacing the real Media3 player. The entry must marshal this worker call to main.
        val method = PlaybackService::class.java.getDeclaredMethod("acceptFlymeCommand", FlymeMediaCommand::class.java)
            .apply { isAccessible = true }
        return method.invoke(service, FlymeMediaCommand(kind, value, positionMs, mediaId)) as Boolean
    }
    private fun state(): PlaybackState = ui { client.state }
    private fun playCount(trackId: Long): Long = repository.snapshot().tracks.single { it.id == trackId }.playCount
    private fun awaitStablePlayCount(trackId: Long, expected: Long) {
        await("track $trackId play count reaches $expected") { playCount(trackId) >= expected }
        assertStablePlayCount(trackId, expected)
    }
    private fun assertStablePlayCount(trackId: Long, expected: Long) {
        val deadline = SystemClock.uptimeMillis() + 600
        do {
            assertEquals("track $trackId play count remains stable", expected, playCount(trackId))
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
    }
    private fun <T> ui(action: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(action()) }
        return result.get()
    }
    private fun await(description: String, timeoutMs: Long = 30_000, check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (check()) return
            SystemClock.sleep(50)
        }
        throw AssertionError("Timed out waiting for $description; state=${if (::client.isInitialized) state() else repository.snapshot()}")
    }
}
