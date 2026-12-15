package com.mek.carmusic

import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MusicRepositoryDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MusicApplication
    private val repository get() = app.repository
    private fun call(method: String, arg: String? = null) = TestFixtures.call(app, method, arg)
    private fun tree(id: String): Uri = Uri.parse(call("grant", id)!!.getString("treeUri")!!)
    private fun await(message: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end && !condition()) Thread.sleep(50)
        assertTrue(message, condition())
    }
    private fun scanned(id: Long, count: Int) = await("source $id should contain $count scanned songs") {
        repository.snapshot().sources.find { it.id == id }?.let { it.status == SourceStatus.READY && it.songCount == count && it.scannedAt > 0 } == true
    }
    @Before fun reset() {
        repository.tracksForPlaylist(-1).forEach { repository.toggleFavorite(it.id) }
        repository.snapshot().sources.forEach { repository.removeSource(it.id) }
        repository.snapshot().playlists.forEach { playlist ->
            repository.tracksForPlaylist(playlist.id).forEach { repository.removeFromPlaylist(playlist.id, it.id) }
            repository.deletePlaylist(playlist.id)
        }
        repository.saveQueue(SavedQueue())
        call("reset")
    }
    @Test fun overlappingTreesKeepFileIdentityAndOtherSourceGrant() {
        val rootId = repository.addSource(tree("primary:Music")); scanned(rootId, 3)
        val childId = repository.addSource(tree("primary:Music/子目录")); scanned(childId, 1)
        assertEquals(3, repository.snapshot().tracks.size)
        val track = repository.snapshot().tracks.single { it.fileName == "晚风.mp3" }
        val playlist = repository.createPlaylist("长途")
        repository.addToPlaylist(playlist, listOf(track.id, track.id))
        assertEquals(1, repository.tracksForPlaylist(playlist).size)
        assertTrue(repository.toggleFavorite(track.id)); assertTrue(repository.isFavorite(track.id))
        val lyrics = repository.loadLyrics(track)
        assertTrue("same-directory LRC is synchronized", lyrics.synced)
        repository.removeSource(rootId)
        assertEquals(1, repository.snapshot().tracks.size)
        assertTrue(repository.resolveTrack(track.id)!!.available)
        assertTrue(repository.resolveTrack(track.id)!!.contentUri.contains("%E5%AD%90"))
        repository.removeSource(childId)
        assertFalse(repository.tracksForPlaylist(playlist).single().available)
        assertTrue(repository.isFavorite(track.id))
        assertEquals(0, repository.snapshot().tracks.size)
    }
    @Test fun incompleteEnumerationDoesNotReconcileExistingTracks() {
        val id = repository.addSource(tree("primary:Music")); scanned(id, 3)
        val original = repository.snapshot().tracks.map { it.id }.toSet()
        call("delete", "primary:Music/微光.flac")
        call("failEnumeration", "primary:Music/子目录")
        repository.scanSource(id)
        await("failed scan should be reported") { repository.snapshot().sources.single().status == SourceStatus.ERROR }
        assertEquals(original, repository.snapshot().tracks.map { it.id }.toSet())
        call("failEnumeration", null)
        repository.scanSource(id); scanned(id, 2)
        assertEquals(2, repository.snapshot().tracks.count { it.available })
        assertFalse(repository.snapshot().tracks.single { it.fileName == "微光.flac" }.available)
    }
    @Test fun offlineAndRevokedSourcesKeepPlaylistsThenReconnect() {
        val uri = tree("USB:Music")
        val source = repository.addSource(uri); scanned(source, 3)
        val track = repository.snapshot().tracks.first()
        val playlist = repository.createPlaylist("夜路")
        repository.addToPlaylist(playlist, listOf(track.id))
        repository.saveQueue(SavedQueue(listOf(track.id), 0, 4567, PlayMode.REPEAT_ONE))
        call("disconnect", "USB:Music"); repository.refreshSourceAvailability()
        await("disconnect marks unavailable") { repository.snapshot().sources.single().status == SourceStatus.OFFLINE }
        assertFalse(repository.tracksForPlaylist(playlist).single().available)
        assertEquals(3, repository.snapshot().tracks.size)
        call("reconnect", "USB:Music"); repository.refreshSourceAvailability(); scanned(source, 3)
        assertTrue(repository.tracksForPlaylist(playlist).single().available)
        assertEquals(4567L, repository.restoredQueue().positionMs)
        app.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        repository.refreshSourceAvailability()
        await("revocation distinguished from offline") { repository.snapshot().sources.single().status == SourceStatus.PERMISSION_REQUIRED }
        assertEquals(playlist, repository.snapshot().playlists.single { it.name == "夜路" }.id)
        repository.addSource(tree("USB:Music"), source); scanned(source, 3)
        assertTrue(repository.resolveTrack(track.id)!!.available)
    }
    @Test fun cancellationKeepsPreviouslyIndexedMusic() {
        val source = repository.addSource(tree("primary:Music")); scanned(source, 3)
        val original = repository.snapshot().tracks.map { it.id }.toSet()
        call("delete", "primary:Music/微光.flac")
        call("delayEnumeration", "primary:Music")
        repository.scanSource(source)
        await("provider enumeration should be in progress") { call("queryDelayActive")!!.getBoolean("active") }
        repository.cancelScan(source)
        call("delayEnumeration", null)
        await("cancelled worker should return") { !call("queryDelayActive")!!.getBoolean("active") }
        assertEquals(SourceStatus.READY, repository.snapshot().sources.single().status)
        assertEquals(original, repository.snapshot().tracks.map { it.id }.toSet())
        assertEquals(3, repository.snapshot().tracks.count { it.available })
    }
    @Test fun distinctFilesWithSameNameAndCorruptAudioDoNotBreakScan() {
        val first = repository.addSource(tree("primary:Music")); scanned(first, 3)
        val second = repository.addSource(tree("USB:Music")); scanned(second, 3)
        call("addDuplicate"); call("addBroken")
        repository.scanSource(second); scanned(second, 5)
        assertEquals(8, repository.snapshot().tracks.size)
        val sameName = repository.snapshot().tracks.filter { it.fileName == "晚风.mp3" }
        assertEquals(2, sameName.size)
        assertNotEquals(sameName[0].identity, sameName[1].identity)
        assertEquals("broken", repository.snapshot().tracks.single { it.fileName == "broken.mp3" }.title)
        repository.scanAll(); scanned(first, 3); scanned(second, 5)
        assertEquals(8, repository.snapshot().tracks.size)
    }
    @Test fun queuedScansNeverMakeDisconnectedOrRevokedTracksAvailable() {
        val primary = repository.addSource(tree("primary:Music")); scanned(primary, 3)
        val usbUri = tree("USB:Music")
        val usb = repository.addSource(usbUri); scanned(usb, 3)
        val usbTrackIds = repository.snapshot().tracks.filter { it.identity.contains("USB:Music") }.map { it.id }
        assertEquals(3, usbTrackIds.size)
        fun verifyQueuedScanRetainsUnavailable(expected: SourceStatus) {
            await("USB should be $expected before scan") { repository.snapshot().sources.single { it.id == usb }.status == expected }
            call("delayDocument", "primary:Music")
            try {
                repository.refreshSourceAvailability(); repository.refreshSourceAvailability()
                await("both scanner workers held in real provider reads") { call("queryDocumentDelayCount")!!.getInt("count") >= 2 }
                repository.scanAll()
                assertEquals(SourceStatus.SCANNING, repository.snapshot().sources.single { it.id == usb }.status)
                assertFalse(repository.snapshot().sources.single { it.id == usb }.available)
                assertEquals(1, repository.snapshot().sources.count { it.available })
                assertTrue("scan UI state must not restore playback access", usbTrackIds.all { repository.resolveTrack(it)?.available == false })
                repository.cancelScan(primary); repository.cancelScan(usb)
                assertTrue(usbTrackIds.all { repository.resolveTrack(it)?.available == false })
                assertEquals(expected, repository.snapshot().sources.single { it.id == usb }.status)
                assertFalse(repository.snapshot().sources.single { it.id == usb }.available)
            } finally {
                repository.cancelScan(primary); repository.cancelScan(usb)
                call("delayDocument", null)
                await("blocked provider reads return") { call("queryDocumentDelayCount")!!.getInt("count") == 0 }
            }
        }
        call("disconnect", "USB:Music"); repository.refreshSourceAvailability()
        verifyQueuedScanRetainsUnavailable(SourceStatus.OFFLINE)
        call("reconnect", "USB:Music"); repository.refreshSourceAvailability(); scanned(usb, 3)
        app.contentResolver.releasePersistableUriPermission(usbUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        repository.refreshSourceAvailability()
        verifyQueuedScanRetainsUnavailable(SourceStatus.PERMISSION_REQUIRED)
        assertEquals(6, repository.snapshot().tracks.size)
    }
    @Test fun reauthorizationRejectsAnotherFolderWithoutTouchingSourceOrGrant() {
        val originalUri = tree("primary:Music")
        val source = repository.addSource(originalUri); scanned(source, 3)
        val originalIds = repository.snapshot().tracks.map { it.id }.toSet()
        val differentFolder = tree("USB:Music")
        try {
            repository.addSource(differentFolder, source)
            fail("another folder must be added as a distinct source")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message!!.contains("原来的音乐文件夹"))
        }
        assertEquals(originalUri.toString(), repository.snapshot().sources.single().treeUri)
        assertEquals(originalIds, repository.snapshot().tracks.map { it.id }.toSet())
        assertTrue(repository.snapshot().tracks.all { it.available })
        assertTrue(app.contentResolver.persistedUriPermissions.any { it.uri == originalUri && it.isReadPermission })
        assertFalse(app.contentResolver.persistedUriPermissions.any { it.uri == differentFolder })
        repository.addSource(tree("primary:Music"), source); scanned(source, 3)
        assertEquals(originalIds, repository.snapshot().tracks.map { it.id }.toSet())
    }
    @Test fun schemaUpgradePreservesUnavailableSourceStates() {
        val name = "music-source-availability-upgrade-test.db"
        app.deleteDatabase(name)
        try {
            SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath(name), null).use { db ->
                db.execSQL("CREATE TABLE sources (id INTEGER PRIMARY KEY, tree_uri TEXT, status TEXT)")
                db.execSQL("CREATE TABLE tracks (id INTEGER PRIMARY KEY)")
                listOf("READY", "OFFLINE", "PERMISSION_REQUIRED", "ERROR", "SCANNING").forEachIndexed { index, status ->
                    db.execSQL("INSERT INTO sources(id, tree_uri, status) VALUES(?, ?, ?)", arrayOf(index + 1, "tree-$index", status))
                }
                db.version = 1
            }
            MusicDatabase(app, name).use { helper ->
                helper.readableDatabase.rawQuery("SELECT status, available FROM sources ORDER BY id", null).use { cursor ->
                    val values = mutableListOf<Pair<String, Int>>()
                    while (cursor.moveToNext()) values.add(cursor.getString(0) to cursor.getInt(1))
                    assertEquals(listOf("READY" to 1, "OFFLINE" to 0, "PERMISSION_REQUIRED" to 0, "ERROR" to 1, "SCANNING" to 0), values)
                }
                assertEquals(3, helper.readableDatabase.version)
            }
        } finally { app.deleteDatabase(name) }
    }
    @Test fun allFormatsIndexMetadataAndPlaylistQueuePersistence() {
        val first = repository.addSource(tree("primary:Music")); scanned(first, 3)
        val second = repository.addSource(tree("USB:Music")); scanned(second, 3)
        val tracks = repository.snapshot().tracks
        assertEquals(setOf("mp3", "flac", "m4a", "ogg", "wav", "aac"), tracks.map { it.fileName.substringAfterLast('.') }.toSet())
        assertTrue(tracks.filter { !it.fileName.endsWith(".aac") }.all { it.durationMs >= 15_000 })
        tracks.filter { it.fileName.substringAfterLast('.') in setOf("flac", "m4a", "ogg") }.forEach {
            val lyrics = repository.loadLyrics(it)
            assertTrue("embedded lyrics for ${it.fileName}", lyrics.synced || lyrics.plainText.isNotBlank())
        }
        assertTrue(tracks.filter { it.fileName.substringAfterLast('.') in setOf("mp3", "flac", "m4a") }.all { it.coverPath != null && it.artist != "未知歌手" })
        val playlist = repository.createPlaylist("出发")
        repository.addToPlaylist(playlist, tracks.map { it.id })
        repository.renamePlaylist(playlist, "归途")
        assertEquals(6, repository.tracksForPlaylist(playlist).size)
        repository.removeFromPlaylist(playlist, tracks.first().id)
        assertEquals(5, repository.snapshot().playlists.single { it.id == playlist }.count)
        repository.deletePlaylist(playlist)
        assertFalse(repository.snapshot().playlists.any { it.id == playlist })
        repository.saveQueue(SavedQueue(tracks.map { it.id }, 2, 7890, PlayMode.SHUFFLE))
        await("queue persisted off main thread") {
            MusicDatabase(app).readableDatabase.rawQuery("SELECT value FROM state WHERE key = 'queue'", null).use { it.moveToFirst() && it.getString(0).contains("7890") }
        }
        assertEquals(PlayMode.SHUFFLE, repository.restoredQueue().mode)
        assertEquals(2, repository.restoredQueue().index)
    }
}
