package com.mek.carmusic

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.system.Os
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Real file:// sources under the app sandbox; no SAF provider or production test controls. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class LocalFileSourceDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val repository get() = (context.applicationContext as MusicApplication).repository
    private val base get() = File(context.filesDir, "local-file-source-fixtures")
    private val music get() = File(base, "音乐")
    private val child get() = File(music, "子目录")
    private val usb get() = File(base, "模拟U盘/音乐")
    private var activity: Activity? = null
    private var client: PlaybackClient? = null

    @Before fun createOriginalAudioFiles() {
        ui { context.stopService(Intent(context, PlaybackService::class.java)) }
        instrumentation.waitForIdleSync()
        repository.snapshot().sources.forEach { repository.removeSource(it.id) }
        repository.snapshot().playlists.forEach { repository.deletePlaylist(it.id) }
        repository.tracksForPlaylist(-1L).forEach { if (repository.isFavorite(it.id)) repository.toggleFavorite(it.id) }
        repository.saveQueue(SavedQueue())
        restoreDirectoryPermissions()
        removeOwnedLoop()
        if (base.exists()) assertTrue(base.deleteRecursively())
        assertTrue(child.mkdirs())
        assertTrue(usb.mkdirs())
        listOf("晚风.mp3", "晚风.lrc").forEach { copyFixture(it, File(child, it)) }
        listOf("微光.flac", "沿途.m4a").forEach { copyFixture(it, File(music, it)) }
        listOf("雨后.ogg", "慢慢.wav", "慢慢.lrc", "夜航.aac").forEach { copyFixture(it, File(usb, it)) }
    }

    @After fun stopPlaybackAndRemoveOnlyOwnedFixtures() {
        client?.let { active ->
            ui { if (active.state.isPlaying) active.toggle() }
            await("file fixture playback paused before cleanup", 10_000) { ui { !active.state.isPlaying } }
        }
        ui { client?.disconnect(); client = null; activity?.finish(); activity = null }
        instrumentation.waitForIdleSync()
        ui { context.stopService(Intent(context, PlaybackService::class.java)) }
        instrumentation.waitForIdleSync()
        repository.snapshot().sources.forEach { repository.removeSource(it.id) }
        restoreDirectoryPermissions()
        removeOwnedLoop()
        if (base.exists()) assertTrue("only the owned fixture directory is removed", base.deleteRecursively())
    }

    @Test fun recursiveFileSourcesDeduplicateOverlapAndKeepAlternateAssociation() {
        val parent = repository.addFileSource(music)
        scanned(parent, 3)
        val original = repository.snapshot().tracks.associateBy { it.fileName }
        val mp3 = original.getValue("晚风.mp3")
        assertEquals("file:${File(child, "晚风.mp3").canonicalPath}", mp3.identity)
        assertEquals(File(child, "晚风.mp3").canonicalPath, Uri.parse(mp3.contentUri).path)
        assertNotNull(mp3.lyricsUri)
        assertEquals("file", Uri.parse(mp3.lyricsUri).scheme)
        assertEquals("林屿", mp3.artist)
        assertEquals("城市夜航", mp3.album)
        assertTrue(mp3.durationMs >= 39_000)
        val cover = BitmapFactory.decodeFile(mp3.coverPath)
        assertNotNull("MP3 cover is cached from a native file", cover)
        cover!!.recycle()
        val localLrc = repository.loadLyrics(mp3)
        assertTrue(localLrc.synced)
        assertEquals("把今天轻轻唱给你听", localLrc.lines[localLrc.currentIndex(6_000)].text)
        assertTrue("same-name file LRC wins over the short embedded SYLT", localLrc.lines.size > 2)
        assertTrue(repository.loadLyrics(original.getValue("微光.flac")).synced)
        assertTrue(repository.loadLyrics(original.getValue("沿途.m4a")).plainText.contains("沿途的风轻轻吹过"))

        val overlapping = repository.addFileSource(child)
        scanned(overlapping, 1)
        assertEquals(3, repository.snapshot().tracks.size)
        assertEquals(original.mapValues { it.value.id }, repository.snapshot().tracks.associate { it.fileName to it.id })
        repository.scanSource(parent); scanned(parent, 3)
        repository.scanSource(overlapping); scanned(overlapping, 1)
        assertEquals(3, repository.snapshot().tracks.size)
        val removable = repository.addFileSource(usb)
        scanned(removable, 3)
        assertEquals(setOf("mp3", "flac", "m4a", "ogg", "wav", "aac"), repository.snapshot().tracks.map { it.fileName.substringAfterLast('.') }.toSet())
        val wav = repository.snapshot().tracks.single { it.fileName == "慢慢.wav" }
        assertTrue("GB18030 LRC is decoded through file URI", repository.loadLyrics(wav).synced)
        val playlist = repository.createPlaylist("文件目录驾驶歌单")
        repository.addToPlaylist(playlist, listOf(mp3.id, mp3.id))
        assertEquals(1, repository.tracksForPlaylist(playlist).size)
        repository.removeSource(parent)
        assertEquals(4, repository.snapshot().tracks.size)
        assertTrue(repository.resolveTrack(mp3.id)!!.available)
        assertEquals(mp3.id, repository.tracksForPlaylist(playlist).single().id)
        repository.removeSource(overlapping)
        assertEquals(3, repository.snapshot().tracks.size)
        assertFalse("playlist remembers a song after its last source is removed", repository.tracksForPlaylist(playlist).single().available)
    }

    @Test fun nativeFileUriPlaysRealAudioAndEmbeddedMp3LyricsWithoutSaf() {
        assertTrue(File(child, "晚风.lrc").delete())
        val source = repository.addFileSource(music)
        scanned(source, 3)
        val track = repository.snapshot().tracks.single { it.fileName == "晚风.mp3" }
        assertNull(track.lyricsUri)
        val embedded = repository.loadLyrics(track)
        assertTrue("MP3 embedded synchronized lyrics work for file URI", embedded.synced)
        assertEquals("把今天轻轻唱给你听", embedded.lines[embedded.currentIndex(6_000)].text)
        activity = instrumentation.startActivitySync(Intent(Intent.ACTION_MAIN).apply {
            component = ComponentName(context.packageName, "${context.packageName}.MainActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        val active = ui { PlaybackClient(context) }.also { client = it }
        ui { active.playTrack(track) }
        await("file:// MP3 is decoded and playing") { ui { active.state.isPlaying && active.state.track?.id == track.id && active.state.durationMs >= 39_000 } }
        ui { active.seekTo(6_000) }
        await("file audio seek follows its embedded lyrics") {
            ui { active.state.isPlaying && active.state.positionMs >= 6_000 && embedded.currentIndex(active.state.positionMs) == embedded.currentIndex(6_000) }
        }
        ui { active.toggle() }
        await("native-file playback can pause") { ui { !active.state.isPlaying } }
        assertEquals(track.id, ui { active.state.track?.id })
        assertTrue(repository.restoredQueue().positionMs >= 6_000)
    }

    @Test fun unreadableChildAndCanceledNativeScanKeepExistingIndex() {
        val source = repository.addFileSource(music)
        scanned(source, 3)
        val before = repository.snapshot().tracks.map { it.id }.toSet()
        assertTrue(File(music, "微光.flac").delete())
        try {
            Os.chmod(child.absolutePath, 0)
            assertFalse("the real nested directory cannot be listed", child.canRead())
            repository.scanSource(source)
            await("incomplete local directory enumeration is reported") { repository.snapshot().sources.single().status == SourceStatus.ERROR }
            assertEquals(before, repository.snapshot().tracks.map { it.id }.toSet())
            assertEquals(3, repository.snapshot().sources.single().songCount)
        } finally { Os.chmod(child.absolutePath, 0x1C0) }
        copyFixture("微光.flac", File(music, "微光.flac"))
        repository.scanSource(source); scanned(source, 3)
        assertEquals(before, repository.snapshot().tracks.map { it.id }.toSet())

        assertTrue(File(music, "微光.flac").delete())
        repeat(512) { assertTrue(File(music, "扫描目录-${it.toString().padStart(4, '0')}").mkdir()) }
        repository.scanSource(source)
        repository.cancelScan(source)
        await("cancelled native scan returns to its previous ready state") {
            repository.snapshot().sources.single().let { it.status == SourceStatus.READY && it.detail.contains("已取消") }
        }
        SystemClock.sleep(300)
        assertEquals(before, repository.snapshot().tracks.map { it.id }.toSet())
        assertTrue(repository.snapshot().tracks.all { it.available })
        copyFixture("微光.flac", File(music, "微光.flac"))
        repository.scanSource(source); scanned(source, 3)
        assertEquals(before, repository.snapshot().tracks.map { it.id }.toSet())
    }

    @Test fun missingNativeDirectoryReconnectRetainsIdsPlaylistQueueAndCover() {
        val source = repository.addFileSource(music)
        scanned(source, 3)
        val tracks = repository.snapshot().tracks
        val mp3 = tracks.single { it.fileName == "晚风.mp3" }
        val playlist = repository.createPlaylist("U盘路径恢复")
        repository.addToPlaylist(playlist, listOf(mp3.id))
        val queue = SavedQueue(tracks.map { it.id }, tracks.indexOf(mp3), 4_555, PlayMode.REPEAT_ONE)
        repository.saveQueue(queue)
        val detached = File(base, "音乐-已断开")
        assertTrue(music.renameTo(detached))
        try {
            repository.refreshSourceAvailability()
            await("missing chosen native directory is offline") { repository.snapshot().sources.single().status == SourceStatus.OFFLINE }
            assertEquals(tracks.map { it.id }.toSet(), repository.snapshot().tracks.map { it.id }.toSet())
            assertTrue(repository.snapshot().tracks.none { it.available })
            assertFalse(repository.tracksForPlaylist(playlist).single().available)
            assertTrue("cached album cover survives missing source", File(mp3.coverPath!!).isFile)
            assertEquals(queue, repository.restoredQueue())
        } finally { assertTrue(detached.renameTo(music)) }
        repository.refreshSourceAvailability()
        scanned(source, 3)
        assertEquals(tracks.map { it.id }.toSet(), repository.snapshot().tracks.map { it.id }.toSet())
        assertTrue(repository.snapshot().tracks.all { it.available })
        assertEquals(mp3.id, repository.tracksForPlaylist(playlist).single().id)
        assertTrue(repository.tracksForPlaylist(playlist).single().available)
        assertEquals(queue, repository.restoredQueue())
        assertEquals(mp3.coverPath, repository.resolveTrack(mp3.id)!!.coverPath)
    }

    @Test fun canonicalSourceAliasesDeduplicateAndInvalidReplacementCannotAlterLibrary() {
        val source = repository.addFileSource(music)
        scanned(source, 3)
        val before = repository.snapshot()
        val alias = File(child, "..")
        assertEquals(source, repository.addFileSource(alias))
        assertEquals(1, repository.snapshot().sources.size)
        expectInvalidSource { repository.addFileSource(File(base, "不存在的文件夹")) }
        expectInvalidSource { repository.addFileSource(File(child, "晚风.mp3")) }
        expectInvalidSource { repository.addFileSource(usb, source) }
        expectInvalidSource { repository.addFileSource(music, Long.MAX_VALUE) }
        assertEquals(before.sources.single().treeUri, repository.snapshot().sources.single().treeUri)
        assertEquals(before.tracks.map { it.id }.toSet(), repository.snapshot().tracks.map { it.id }.toSet())
        assertTrue(repository.snapshot().tracks.all { it.available })
        assertEquals(source, repository.addFileSource(music, source))
        scanned(source, 3)
    }

    @Test fun distinctFilesBrokenAudioAndSymlinkLoopDoNotDuplicateOrHangNativeScan() {
        val copies = File(music, "另一张专辑").apply { assertTrue(mkdir()) }
        copyFixture("晚风.mp3", File(copies, "晚风.mp3"))
        copyFixture("broken.mp3", File(music, "broken.mp3"))
        val loop = File(child, "循环链接")
        Os.symlink(music.canonicalPath, loop.absolutePath)
        try {
            val source = repository.addFileSource(music)
            scanned(source, 5)
            assertEquals(5, repository.snapshot().tracks.size)
            val sameName = repository.snapshot().tracks.filter { it.fileName == "晚风.mp3" }
            assertEquals(2, sameName.size)
            assertNotEquals(sameName[0].identity, sameName[1].identity)
            assertEquals("broken", repository.snapshot().tracks.single { it.fileName == "broken.mp3" }.title)
            val ids = repository.snapshot().tracks.map { it.id }.toSet()
            repository.scanSource(source); scanned(source, 5)
            assertEquals(ids, repository.snapshot().tracks.map { it.id }.toSet())
        } finally { assertTrue(loop.delete()) }
    }

    private fun copyFixture(name: String, destination: File) {
        instrumentation.context.assets.open("music-fixtures/$name").use { input -> destination.outputStream().use { output -> input.copyTo(output) } }
    }
    private fun removeOwnedLoop() {
        File(child, "循环链接").delete()
        File(base, "音乐-已断开/子目录/循环链接").delete()
    }
    private fun restoreDirectoryPermissions() {
        listOf(base, music, child, File(base, "音乐-已断开"), File(base, "音乐-已断开/子目录")).filter { it.exists() }.forEach { runCatching { Os.chmod(it.absolutePath, 0x1C0) } }
    }
    private fun scanned(id: Long, count: Int) = await("native source $id indexes $count songs") {
        repository.snapshot().sources.find { it.id == id }?.let { it.status == SourceStatus.READY && it.songCount == count && it.scannedAt > 0 } == true
    }
    private fun expectInvalidSource(action: () -> Unit) {
        try { action() } catch (_: IllegalArgumentException) { return }
        fail("invalid native source or mismatched replacement was accepted")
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
        throw AssertionError("Timed out waiting for $description; sources=${repository.snapshot().sources}, tracks=${repository.snapshot().tracks.map { "${it.id}:${it.fileName}:${it.available}" }}, player=${client?.let { active -> ui { active.state } }}")
    }
}
