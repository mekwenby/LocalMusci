package com.mek.carmusic

import android.app.Activity
import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController as PlatformMediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState as PlatformPlaybackState
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.KeyEvent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController as Media3Controller
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Android platform media integration, independent of Activity view callbacks or private commands. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class MediaIntegrationDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val repository get() = (context.applicationContext as MusicApplication).repository
    private lateinit var client: PlaybackClient
    private var activity: Activity? = null
    private var platform: PlatformMediaController? = null

    @Before fun prepareOwnedEmulatorFixtures() {
        ui { context.stopService(Intent(context, PlaybackService::class.java)) }
        SystemClock.sleep(300)
        repository.snapshot().sources.forEach { repository.removeSource(it.id) }
        repository.saveQueue(SavedQueue())
        TestFixtures.call(context, "reset")
        listOf("primary:Music", "USB:Music").forEach { documentId ->
            val tree = TestFixtures.call(context, "grant", documentId)!!.getString("treeUri")!!
            repository.addSource(Uri.parse(tree))
        }
        await("real audio fixture indexing") {
            val library = repository.snapshot()
            library.sources.size == 2 && library.sources.all { it.status == SourceStatus.READY } && library.tracks.size == 6
        }
        // Starting playback from an Activity follows Android 15+ foreground audio-focus rules.
        activity = instrumentation.startActivitySync(Intent(Intent.ACTION_MAIN).apply {
            component = ComponentName(context.packageName, "${context.packageName}.MainActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        client = ui { PlaybackClient(context) }
    }

    @After fun stopOnlyMusicPlayback() {
        runCatching { platform?.transportControls?.pause() }
        platform?.let { controller ->
            await("platform playback paused before service cleanup", 10_000) {
                controller.playbackState?.state.let { it == null || it == PlatformPlaybackState.STATE_PAUSED || it == PlatformPlaybackState.STATE_NONE || it == PlatformPlaybackState.STATE_STOPPED || it == PlatformPlaybackState.STATE_ERROR }
            }
        }
        ui {
            if (::client.isInitialized) client.disconnect()
            activity?.finish(); activity = null
        }
        instrumentation.waitForIdleSync()
        // Media3 starts the foreground service and posts its foreground notification on main.
        // Serializing stop with those calls prevents instrumentation from tearing it down in between.
        ui { context.stopService(Intent(context, PlaybackService::class.java)) }
        instrumentation.waitForIdleSync()
        platform = null
        TestFixtures.call(context, "reconnect", "USB:Music")
        repository.refreshSourceAvailability()
    }

    @Test fun platformMetadataProgressAndTokenMediaKeysWorkWithoutActivity() {
        val queue = listOf("晚风.mp3", "微光.flac", "沿途.m4a").map(::track)
        playQueue(queue, 1)
        val selected = queue[1]
        awaitMetadata(selected, artwork = true)
        val controller = controller()
        val commonActions = PlatformPlaybackState.ACTION_SKIP_TO_NEXT or PlatformPlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlatformPlaybackState.ACTION_SEEK_TO
        val requiredActions = commonActions or PlatformPlaybackState.ACTION_PAUSE
        val available = platformState().actions
        assertEquals("playing car media advertises pause and queue/progress controls", requiredActions, available and requiredActions)
        assertNotNull("system media card has an Activity launch target", controller.sessionActivity)

        val closedActivity = activity!!
        ui { client.disconnect(); activity?.finish(); activity = null }
        await("Activity is destroyed while media service continues") { ui { closedActivity.isDestroyed } }
        assertPlaying()
        assertEquals("only one player session for the app", 1,
            activeMusicSessions().size)

        controller.transportControls.pause()
        await("platform pause while Activity is closed") { platformState().state == PlatformPlaybackState.STATE_PAUSED }
        val pausedActions = commonActions or PlatformPlaybackState.ACTION_PLAY
        assertEquals("paused car media advertises play and queue/progress controls", pausedActions, platformState().actions and pausedActions)
        controller.transportControls.seekTo(7_000)
        await("platform seek updates actual paused position") { abs(platformState().position - 7_000) < 500 }
        val paused = platformState().position
        SystemClock.sleep(350)
        assertTrue("paused progress stays fixed", abs(platformState().position - paused) < 100)

        controller.transportControls.play()
        await("platform play resumes in background") { platformState().state == PlatformPlaybackState.STATE_PLAYING }
        val playing = platformState()
        assertTrue("playing progress has positive speed", playing.playbackSpeed > 0f)
        assertTrue("progress has a monotonic timestamp", playing.lastPositionUpdateTime in 1..SystemClock.elapsedRealtime())
        SystemClock.sleep(900)
        val estimatedBeforePause = playing.position + ((SystemClock.elapsedRealtime() - playing.lastPositionUpdateTime) * playing.playbackSpeed).toLong()
        controller.transportControls.pause()
        await("platform pause publishes advanced progress") {
            val state = platformState()
            state.state == PlatformPlaybackState.STATE_PAUSED && state.position >= paused + 500
        }
        assertTrue("cluster progress extrapolation matches actual player", abs(platformState().position - estimatedBeforePause) < 1_000)

        dispatchKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        awaitMetadata(queue[2], artwork = true)
        assertEquals("next preserves explicit pause", PlatformPlaybackState.STATE_PAUSED, platformState().state)
        dispatchKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        awaitMetadata(queue[1], artwork = true)
        assertEquals(PlatformPlaybackState.STATE_PAUSED, platformState().state)
        dispatchKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        await("token media-key PLAY starts background audio") { platformState().state == PlatformPlaybackState.STATE_PLAYING }
        dispatchKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        await("token media-key toggle pauses") { platformState().state == PlatformPlaybackState.STATE_PAUSED }
        dispatchKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        await("token media-key toggle resumes") { platformState().state == PlatformPlaybackState.STATE_PLAYING }
        dispatchKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        await("token media-key PAUSE stops background audio") { platformState().state == PlatformPlaybackState.STATE_PAUSED }
        assertEquals(queue.map { it.id }, repository.restoredQueue().trackIds)
        assertEquals(1, repository.restoredQueue().index)
    }

    @Test fun systemGlobalMediaKeysRouteToBackgroundMusicSession() {
        val queue = listOf("晚风.mp3", "微光.flac", "沿途.m4a").map(::track)
        playQueue(queue, 1)
        awaitMetadata(queue[1], artwork = true)
        assertEquals("one active target session before global media routing", 1, activeMusicSessions().size)

        val closedActivity = activity!!
        ui { client.disconnect(); activity?.finish(); activity = null }
        await("Activity destroyed before global media-key routing") { ui { closedActivity.isDestroyed } }
        await("background session is playing before global key routing") { platformState().state == PlatformPlaybackState.STATE_PLAYING }

        // These requests go through AudioManager's global session selection, without passing
        // this test's known token. This verifies Android routing; physical Flyme controls still
        // require a vehicle test of the OEM media-source registration and key callbacks.
        dispatchGlobalKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        awaitMetadata(queue[2], artwork = true)
        await("global NEXT prepares and plays the following track") { platformState().state == PlatformPlaybackState.STATE_PLAYING }
        dispatchGlobalKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        awaitMetadata(queue[1], artwork = true)
        await("global PREVIOUS prepares and plays the preceding track") { platformState().state == PlatformPlaybackState.STATE_PLAYING }

        dispatchGlobalKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        await("global toggle pauses background audio") { platformState().state == PlatformPlaybackState.STATE_PAUSED }
        dispatchGlobalKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        await("global PLAY resumes background audio") { platformState().state == PlatformPlaybackState.STATE_PLAYING }
        dispatchGlobalKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        await("global PAUSE pauses background audio") { platformState().state == PlatformPlaybackState.STATE_PAUSED }
        assertEquals("global controls retain the private queue", queue.map { it.id }, repository.restoredQueue().trackIds)
        assertEquals(1, repository.restoredQueue().index)
        assertTrue("global media controls do not reopen an Activity", ui { closedActivity.isDestroyed && activity == null })
    }

    @Test fun artworkCanBeReadByExternalProcessButCannotExposeOrModifyOtherFiles() {
        val mp3 = track("晚风.mp3")
        playQueue(listOf(mp3), 0)
        awaitMetadata(mp3, artwork = true)
        val artworkUri = Uri.parse("content://${context.packageName}.artwork/${mp3.id}")
        // Instrumentation runs as the target UID. A separate `content` shell process proves
        // exported artwork access for an actual external consumer, such as a car media card.
        val encoded = shellBytes("content read --uri $artworkUri")
        assertTrue("external media consumer receives encoded artwork", encoded.isNotEmpty())
        val bitmap = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)
        assertNotNull("external artwork is a decodable bitmap", bitmap)
        bitmap!!.recycle()
        assertTrue(shellBytes("content gettype --uri $artworkUri").toString(Charsets.UTF_8).contains("image/jpeg"))
        context.contentResolver.query(artworkUri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)!!.use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertTrue(cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)).isNotBlank())
            assertTrue(cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE)) > 0)
        }
        listOf("w", "rw").forEach { mode -> expectRejected("artwork mode $mode") { context.contentResolver.openFileDescriptor(artworkUri, mode)?.close() } }
        expectRejected("artwork insert") { context.contentResolver.insert(artworkUri, ContentValues().apply { put("title", "forbidden") }) }
        expectRejected("artwork update") { context.contentResolver.update(artworkUri, ContentValues(), null, null) }
        expectRejected("artwork delete") { context.contentResolver.delete(artworkUri, null, null) }
        listOf("../${mp3.id}", "${mp3.id}/extra", "%2E%2E%2F${mp3.id}", "-1", Long.MAX_VALUE.toString()).forEach { path ->
            val invalid = Uri.parse("content://${context.packageName}.artwork/$path")
            expectRejected("invalid artwork path $path") { context.contentResolver.openInputStream(invalid)?.close() }
        }

        // No shell identity is retained: a foreign app cannot use private queue commands.
        val future = ui { Media3Controller.Builder(instrumentation.context,
            SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
        try {
            val foreign = future.get(10, TimeUnit.SECONDS)
            ui { foreign.release() }
            fail("untrusted test package obtained a private Media3 connection")
        } catch (expected: ExecutionException) {
            assertNotNull(expected.cause)
        } finally {
            ui { Media3Controller.releaseFuture(future) }
        }
    }

    @Test fun backgroundMediaKeysKeepDisconnectedUsbPausedAndRetainCachedArtwork() {
        TestFixtures.call(context, "addDuplicate")
        val usbSource = repository.snapshot().sources.single { it.path.contains("USB") || it.treeUri.contains("USB") }
        repository.scanSource(usbSource.id)
        await("MP3 with embedded cover indexed from USB") {
            repository.snapshot().tracks.any { it.fileName == "晚风.mp3" && it.contentUri.contains("USB") && it.available && it.coverPath != null }
        }
        val usbTrack = repository.snapshot().tracks.single { it.fileName == "晚风.mp3" && it.contentUri.contains("USB") }
        val queue = listOf(usbTrack, track("微光.flac"))
        playQueue(queue, 0)
        awaitMetadata(usbTrack, artwork = true)
        controller().transportControls.seekTo(5_000)
        await("USB platform position before disconnect") { platformState().position >= 4_800 }
        ui { client.disconnect(); activity?.finish(); activity = null }
        TestFixtures.call(context, "disconnect", "USB:Music")
        repository.refreshSourceAvailability()
        await("disconnect pauses actual system session") {
            repository.resolveTrack(usbTrack.id)?.available == false && platformState().state == PlatformPlaybackState.STATE_PAUSED
        }
        val disconnectedPosition = platformState().position
        dispatchKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        SystemClock.sleep(450)
        assertEquals("hardware PLAY cannot start unavailable USB media", PlatformPlaybackState.STATE_PAUSED, platformState().state)
        assertTrue(abs(platformState().position - disconnectedPosition) < 150)
        assertEquals(queue.map { it.id }, repository.restoredQueue().trackIds)
        assertNotNull("cluster retains its cached cover while USB is disconnected", platformArtwork())
        val cached = shellBytes("content read --uri content://${context.packageName}.artwork/${usbTrack.id}")
        val decoded = BitmapFactory.decodeByteArray(cached, 0, cached.size)
        assertNotNull("external consumer can still read cached USB cover", decoded)
        decoded!!.recycle()

        TestFixtures.call(context, "reconnect", "USB:Music")
        repository.refreshSourceAvailability()
        await("USB availability recovers") { repository.resolveTrack(usbTrack.id)?.available == true }
        SystemClock.sleep(350)
        assertEquals("USB reconnect waits for a user playback command", PlatformPlaybackState.STATE_PAUSED, platformState().state)
        dispatchKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        await("explicit hardware PLAY resumes same USB song and progress") {
            platformState().state == PlatformPlaybackState.STATE_PLAYING && platformState().position >= disconnectedPosition - 150 &&
                controller().metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) == usbTrack.title
        }
    }

    @Test fun systemMediaPlayColdStartsSavedQueueWithoutOpeningActivity() {
        val queue = listOf(track("晚风.mp3"), track("微光.flac"))
        playQueue(queue, 1)
        awaitMetadata(queue[1], artwork = true)
        controller().transportControls.pause()
        await("pause before cold media-key setup") { platformState().state == PlatformPlaybackState.STATE_PAUSED }
        controller().transportControls.seekTo(6_500)
        await("save paused position before service shutdown") {
            abs(platformState().position - 6_500) < 500 && abs(repository.restoredQueue().positionMs - 6_500) < 500
        }
        assertTrue("global media-key test is isolated to the owned emulator's music session",
            activeSessions().all { it.packageName == context.packageName })
        val closedActivity = activity!!
        ui { client.disconnect(); activity?.finish(); activity = null }
        await("Activity destroyed before cold media-key test") { ui { closedActivity.isDestroyed } }
        instrumentation.waitForIdleSync()
        ui { context.stopService(Intent(context, PlaybackService::class.java)) }
        instrumentation.waitForIdleSync()
        platform = null
        await("service shutdown removes its active platform session") { activeMusicSessions().isEmpty() }
        val saved = repository.restoredQueue()
        assertEquals(queue.map { it.id }, saved.trackIds)
        assertEquals(1, saved.index)
        assertTrue(abs(saved.positionMs - 6_500) < 500)
        assertTrue("no other app can receive this system media-key test", activeSessions().isEmpty())

        val audioManager = context.getSystemService(AudioManager::class.java)
        val requestedAt = SystemClock.elapsedRealtime()
        val keyTime = SystemClock.uptimeMillis()
        // This is the same system routing path used when no active session exists and Android
        // delivers a steering-wheel PLAY to the last registered media-button receiver.
        ui {
            audioManager.dispatchMediaKeyEvent(KeyEvent(keyTime, keyTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
            audioManager.dispatchMediaKeyEvent(KeyEvent(keyTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
        }
        // Do not adopt shell permission while the cold service is obtaining audio focus.
        // The normal five-second progress save proves playback has actually advanced first.
        await("explicit system PLAY cold starts and advances the saved queue", 15_000) {
            val restored = repository.restoredQueue()
            restored.trackIds == saved.trackIds && restored.index == saved.index && restored.positionMs >= saved.positionMs + 500
        }
        await("cold media receiver publishes a new platform session") {
            platform = activeMusicSessions().firstOrNull()
            platform != null
        }
        awaitMetadata(queue[1], artwork = true)
        assertPlaying()
        assertTrue("receiver resumes without an Activity", ui { closedActivity.isDestroyed && activity == null })
        val state = platformState()
        val actual = state.position + ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
        val expected = saved.positionMs + SystemClock.elapsedRealtime() - requestedAt
        assertTrue("cold resume keeps saved playback position", abs(actual - expected) < 1_500)
        assertEquals(saved.mode, repository.restoredQueue().mode)
    }

    private fun track(fileName: String) = repository.snapshot().tracks.single { it.fileName == fileName && !it.contentUri.contains("USB") }
    private fun playQueue(tracks: List<Track>, index: Int) {
        ui { client.playTracks(tracks, index) }
        await("real player starts selected queue item") { ui { client.state.isPlaying && client.state.track?.id == tracks[index].id } }
        await("Android platform exposes the app media session") {
            platform = activeMusicSessions().firstOrNull()
            platform != null
        }
    }
    private fun activeMusicSessions(): List<PlatformMediaController> = activeSessions().filter { it.packageName == context.packageName }
    private fun activeSessions(): List<PlatformMediaController> {
        // The permission is needed only to enumerate sessions. Retaining shell identity while
        // the app requests audio focus changes attribution and triggers Android 16 hardening.
        instrumentation.uiAutomation.adoptShellPermissionIdentity("android.permission.MEDIA_CONTENT_CONTROL")
        try {
            return context.getSystemService(MediaSessionManager::class.java).getActiveSessions(null)
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }
    private fun controller(): PlatformMediaController = platform ?: throw AssertionError("No platform music session")
    private fun platformState(): PlatformPlaybackState = controller().playbackState ?: throw AssertionError("No platform playback state")
    private fun platformArtwork(): Bitmap? {
        val metadata = platform?.metadata ?: return null
        return listOf(MediaMetadata.METADATA_KEY_ART, MediaMetadata.METADATA_KEY_ALBUM_ART, MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            .firstNotNullOfOrNull { metadata.getBitmap(it) }
    }
    private fun awaitMetadata(track: Track, artwork: Boolean) {
        await("platform title, artist, album, duration${if (artwork) " and bitmap" else ""}: ${track.fileName}") {
            val metadata = controller().metadata
            metadata != null && metadata.getString(MediaMetadata.METADATA_KEY_TITLE) == track.title &&
                metadata.getString(MediaMetadata.METADATA_KEY_ARTIST) == track.artist &&
                metadata.getString(MediaMetadata.METADATA_KEY_ALBUM) == track.album &&
                metadata.getLong(MediaMetadata.METADATA_KEY_DURATION) > 30_000 &&
                (!artwork || platformArtwork()?.let { it.width > 0 && it.height > 0 } == true)
        }
    }
    private fun assertPlaying() = assertEquals(PlatformPlaybackState.STATE_PLAYING, platformState().state)
    private fun dispatchKey(keyCode: Int) {
        val time = SystemClock.uptimeMillis()
        assertTrue("targeted Android media key $keyCode is accepted",
            controller().dispatchMediaButtonEvent(KeyEvent(time, time, KeyEvent.ACTION_DOWN, keyCode, 0)))
        controller().dispatchMediaButtonEvent(KeyEvent(time, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0))
    }
    private fun dispatchGlobalKey(keyCode: Int) {
        val sessions = activeSessions()
        assertTrue("global key routing must be isolated to the owned emulator's music session",
            sessions.isNotEmpty() && sessions.all { it.packageName == context.packageName })
        val audioManager = context.getSystemService(AudioManager::class.java)
        val downTime = SystemClock.uptimeMillis()
        ui {
            audioManager.dispatchMediaKeyEvent(KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0))
            audioManager.dispatchMediaKeyEvent(KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode, 0))
        }
    }
    private fun shellBytes(command: String): ByteArray = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    private fun expectRejected(description: String, action: () -> Unit) {
        try { action() } catch (_: SecurityException) { return }
        catch (_: UnsupportedOperationException) { return }
        catch (_: IllegalArgumentException) { return }
        catch (_: java.io.FileNotFoundException) { return }
        fail("$description was accepted")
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
        val metadata = platform?.metadata
        val clientState = if (::client.isInitialized) ui { client.state } else null
        throw AssertionError("Timed out waiting for $description; clientState=$clientState, platformState=${platform?.playbackState}, title=${metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)}, duration=${metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)}, bitmap=${platformArtwork() != null}, queue=${repository.restoredQueue()}")
    }
}
