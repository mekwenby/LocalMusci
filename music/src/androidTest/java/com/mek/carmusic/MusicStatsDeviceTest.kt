package com.mek.carmusic

import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MusicStatsDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as MusicApplication
    private val repository get() = app.repository

    private fun await(message: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end && !condition()) Thread.sleep(25)
        assertTrue(message, condition())
    }

    private fun fixture(method: String, arg: String? = null) = TestFixtures.call(app, method, arg)
    private fun tree(id: String) = Uri.parse(fixture("grant", id)!!.getString("treeUri")!!)
    private fun scanned(id: Long, count: Int) = await("source $id has $count songs and completed scanning") {
        repository.snapshot().sources.find { it.id == id }?.let {
            it.status == SourceStatus.READY && it.songCount == count && it.scannedAt > 0
        } == true
    }

    private fun databaseCount(id: Long): Long? = MusicDatabase(app).use { helper ->
        helper.readableDatabase.rawQuery("SELECT play_count FROM tracks WHERE id = ?", arrayOf(id.toString())).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }
    }

    /** A queue write behind recordPlay gives a deterministic barrier on the same writer. */
    private fun drainWrites() {
        val marker = System.nanoTime().coerceAtLeast(1)
        repository.saveQueue(SavedQueue(positionMs = marker))
        await("background writer reached its barrier") {
            MusicDatabase(app).use { helper ->
                helper.readableDatabase.rawQuery("SELECT value FROM state WHERE key = 'queue'", null).use {
                    it.moveToFirst() && org.json.JSONObject(it.getString(0)).optLong("position") == marker
                }
            }
        }
        instrumentation.waitForIdleSync()
    }

    @Before fun reset() {
        clearStatsFixtures()
        fixture("reset")
    }

    @After fun cleanup() = clearStatsFixtures()

    private fun clearStatsFixtures() {
        // A preceding service test may still have a player and queued persistence callbacks.
        instrumentation.runOnMainSync { app.stopService(Intent(app, PlaybackService::class.java)) }
        instrumentation.waitForIdleSync()
        repository.snapshot().sources.forEach { repository.removeSource(it.id) }
        repository.tracksForPlaylist(-1).forEach { repository.toggleFavorite(it.id) }
        repository.snapshot().playlists.forEach { repository.deletePlaylist(it.id) }
        drainWrites()
        // Other tests intentionally retain unlinked history; these fixtures need fresh imports.
        MusicDatabase(app).use { helper ->
            helper.writableDatabase.execSQL("""DELETE FROM tracks WHERE identity LIKE 'com.mek.carmusic.test.documents:%'
                AND NOT EXISTS (SELECT 1 FROM source_tracks WHERE track_id = tracks.id)""")
        }
        repository.saveQueue(SavedQueue())
        await("cleanup persists an empty queue without its writer barrier marker") {
            MusicDatabase(app).use { helper ->
                helper.readableDatabase.rawQuery("SELECT value FROM state WHERE key = 'queue'", null).use { cursor ->
                    if (!cursor.moveToFirst()) false else org.json.JSONObject(cursor.getString(0)).let { queue ->
                        queue.getJSONArray("ids").length() == 0 && queue.optInt("index") == 0 &&
                            queue.optLong("position") == 0L && queue.optString("mode") == PlayMode.SEQUENTIAL.name
                    }
                }
            }
        }
        instrumentation.waitForIdleSync()
    }

    @Test fun versionTwoUpgradePreservesAllExistingRowsAndLeavesHistoryUnknown() {
        val name = "music-stats-v2-upgrade-test.db"
        app.deleteDatabase(name)
        val path = app.getDatabasePath(name)
        path.parentFile!!.mkdirs()
        try {
            val before = linkedMapOf<String, Pair<List<String>, List<List<String?>>>>()
            SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
                db.execSQL("""CREATE TABLE sources (id INTEGER PRIMARY KEY AUTOINCREMENT, tree_uri TEXT NOT NULL UNIQUE,
                    name TEXT NOT NULL, path TEXT NOT NULL, removable INTEGER NOT NULL, status TEXT NOT NULL,
                    available INTEGER NOT NULL DEFAULT 1, progress INTEGER NOT NULL DEFAULT -1,
                    detail TEXT NOT NULL DEFAULT '', scanned_at INTEGER NOT NULL DEFAULT 0)""")
                db.execSQL("""CREATE TABLE tracks (id INTEGER PRIMARY KEY AUTOINCREMENT, identity TEXT NOT NULL UNIQUE,
                    title TEXT NOT NULL, artist TEXT NOT NULL, album TEXT NOT NULL, duration INTEGER NOT NULL DEFAULT 0,
                    file_name TEXT NOT NULL, mime TEXT NOT NULL DEFAULT '', cover_path TEXT,
                    size INTEGER NOT NULL DEFAULT -1, modified INTEGER NOT NULL DEFAULT 0)""")
                db.execSQL("""CREATE TABLE source_tracks (source_id INTEGER NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
                    track_id INTEGER NOT NULL REFERENCES tracks(id) ON DELETE CASCADE, uri TEXT NOT NULL,
                    lyrics_uri TEXT, active INTEGER NOT NULL DEFAULT 1, PRIMARY KEY(source_id, track_id))""")
                db.execSQL("CREATE INDEX source_tracks_track ON source_tracks(track_id)")
                db.execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, favorite INTEGER NOT NULL DEFAULT 0)")
                db.execSQL("""CREATE TABLE playlist_tracks (playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
                    track_id INTEGER NOT NULL REFERENCES tracks(id) ON DELETE CASCADE, position INTEGER NOT NULL,
                    PRIMARY KEY(playlist_id, track_id))""")
                db.execSQL("CREATE TABLE state (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
                db.execSQL("INSERT INTO sources VALUES(7, 'content://test/tree/USB', 'U盘', 'USB/Music', 1, 'OFFLINE', 0, -1, '未连接', 123456)")
                db.execSQL("INSERT INTO tracks VALUES(41, 'first', '晚风', '歌手甲', '专辑甲', 32000, '晚风.mp3', 'audio/mpeg', '/covers/first.jpg', 5000, 100)")
                db.execSQL("INSERT INTO tracks VALUES(42, 'second', '微光', '歌手乙', '专辑乙', 45000, '微光.flac', 'audio/flac', NULL, 7000, 200)")
                db.execSQL("INSERT INTO source_tracks VALUES(7, 41, 'content://test/first', 'content://test/first.lrc', 1)")
                db.execSQL("INSERT INTO source_tracks VALUES(7, 42, 'content://test/second', NULL, 0)")
                db.execSQL("INSERT INTO playlists VALUES(3, '收藏', 1)")
                db.execSQL("INSERT INTO playlists VALUES(8, '长途', 0)")
                db.execSQL("INSERT INTO playlist_tracks VALUES(3, 41, 0)")
                db.execSQL("INSERT INTO playlist_tracks VALUES(8, 42, 0)")
                db.execSQL("INSERT INTO playlist_tracks VALUES(8, 41, 1)")
                db.execSQL("INSERT INTO state VALUES('queue', ?)", arrayOf("""{"ids":[41,42],"index":1,"position":3210,"mode":"REPEAT_ONE"}"""))
                listOf("sources", "tracks", "source_tracks", "playlists", "playlist_tracks", "state", "sqlite_sequence").forEach { table ->
                    val columns = db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
                        buildList { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name"))) }
                    }
                    before[table] = columns to rows(db, table, columns)
                }
                db.version = 2
            }
            MusicDatabase(app, name).use { helper ->
                val db = helper.writableDatabase
                assertEquals(6, db.version)
                before.forEach { (table, old) -> assertEquals("$table rows survive migration exactly", old.second, rows(db, table, old.first)) }
                db.rawQuery("SELECT added_at, play_count FROM tracks ORDER BY id", null).use { cursor ->
                    var count = 0
                    while (cursor.moveToNext()) {
                        assertEquals("historical import time stays unknown", 0L, cursor.getLong(0))
                        assertEquals("no invented historical plays", 0L, cursor.getLong(1))
                        count++
                    }
                    assertEquals(2, count)
                }
                db.rawQuery("PRAGMA foreign_key_check", null).use { assertFalse("relationships survive upgrade", it.moveToFirst()) }
            }
        } finally { app.deleteDatabase(name) }
    }

    @Test fun freshDatabaseCreatesNonNullIntegerStatsWithZeroDefaults() {
        val name = "music-stats-fresh-test.db"
        app.deleteDatabase(name)
        try {
            MusicDatabase(app, name).use { helper ->
                val db = helper.writableDatabase
                assertEquals(6, db.version)
                val found = mutableSetOf<String>()
                db.rawQuery("PRAGMA table_info(tracks)", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val column = cursor.getString(cursor.getColumnIndexOrThrow("name"))
                        if (column == "added_at" || column == "play_count") {
                            found.add(column)
                            assertEquals("INTEGER", cursor.getString(cursor.getColumnIndexOrThrow("type")))
                            assertEquals(1, cursor.getInt(cursor.getColumnIndexOrThrow("notnull")))
                            assertEquals("0", cursor.getString(cursor.getColumnIndexOrThrow("dflt_value")))
                        }
                    }
                }
                assertEquals(setOf("added_at", "play_count"), found)
                db.execSQL("INSERT INTO tracks(identity, title, artist, album, file_name) VALUES('empty', '测试', '歌手', '专辑', 'test.mp3')")
                db.rawQuery("SELECT added_at, play_count FROM tracks", null).use {
                    assertTrue(it.moveToFirst()); assertEquals(0L, it.getLong(0)); assertEquals(0L, it.getLong(1))
                }
            }
        } finally { app.deleteDatabase(name) }
    }

    @Test fun recordPlayUpdatesImmutableSnapshotsAndPersistsConcurrentCalls() {
        val source = repository.addSource(tree("primary:Music")); scanned(source, 3)
        val before = repository.snapshot()
        val track = before.tracks.first()
        val playlist = repository.createPlaylist("次数验证")
        repository.addToPlaylist(playlist, listOf(track.id))
        val onMain = AtomicBoolean(true)
        val notifications = AtomicInteger()
        val listener: () -> Unit = {
            if (Looper.myLooper() != Looper.getMainLooper()) onMain.set(false)
            notifications.incrementAndGet()
        }
        repository.addListener(listener)
        val executor = Executors.newFixedThreadPool(4)
        try {
            val start = CountDownLatch(1)
            val futures = (0 until 4).map {
                executor.submit { start.await(); repeat(24) { repository.recordPlay(track.id) } }
            }
            start.countDown()
            futures.forEach { it.get(10, TimeUnit.SECONDS) }
            drainWrites()
            assertEquals(track.playCount + 96, repository.resolveTrack(track.id)!!.playCount)
            assertEquals(track.playCount + 96, repository.snapshot().tracks.single { it.id == track.id }.playCount)
            assertEquals(track.playCount + 96, repository.tracksForPlaylist(playlist).single().playCount)
            assertEquals(track.playCount + 96, databaseCount(track.id)!!)
            assertEquals("old snapshots are immutable", track.playCount, before.tracks.single { it.id == track.id }.playCount)
            assertNotSame(before, repository.snapshot())
            assertTrue("successful writes notify observers", notifications.get() >= 96)
            assertTrue("callbacks stay on the main thread", onMain.get())
        } finally { repository.removeListener(listener); executor.shutdownNow() }
    }

    @Test fun saturatedAndMissingPlayCountsNeverOverflowOrPublishChanges() {
        val source = repository.addSource(tree("primary:Music")); scanned(source, 3)
        val track = repository.snapshot().tracks.first()
        MusicDatabase(app).use { helper ->
            helper.writableDatabase.execSQL("UPDATE tracks SET play_count = ? WHERE id = ?", arrayOf(Long.MAX_VALUE - 1, track.id))
        }
        repository.recordPlay(track.id)
        drainWrites()
        assertEquals(Long.MAX_VALUE, repository.resolveTrack(track.id)!!.playCount)
        val before = repository.snapshot()
        val notifications = AtomicInteger()
        val listener: () -> Unit = { notifications.incrementAndGet() }
        repository.addListener(listener)
        try {
            repository.recordPlay(track.id)
            repository.recordPlay(Long.MIN_VALUE)
            drainWrites()
            assertEquals(Long.MAX_VALUE, databaseCount(track.id)!!)
            assertNull(databaseCount(Long.MIN_VALUE))
            assertSame("no-op writes preserve the snapshot", before, repository.snapshot())
            assertEquals("no-op writes do not notify observers", 0, notifications.get())
            MusicDatabase(app).use { helper ->
                helper.readableDatabase.rawQuery("SELECT typeof(play_count) FROM tracks WHERE id = ?", arrayOf(track.id.toString())).use {
                    assertTrue(it.moveToFirst()); assertEquals("integer", it.getString(0))
                }
            }
        } finally { repository.removeListener(listener) }
    }

    @Test fun rescansOverlapsAndMetadataRefreshPreserveImportTimesAndCounts() {
        val started = System.currentTimeMillis()
        val source = repository.addSource(tree("primary:Music")); scanned(source, 3)
        val initial = repository.snapshot().tracks.associate { it.id to it.addedAtMs }
        assertTrue("newly indexed tracks get real import timestamps", initial.values.all { it >= started })
        val track = repository.snapshot().tracks.single { it.fileName == "晚风.mp3" }
        repository.recordPlay(track.id); repository.recordPlay(track.id); drainWrites()
        repository.scanSource(source); scanned(source, 3)
        assertEquals(initial, repository.snapshot().tracks.associate { it.id to it.addedAtMs })
        val child = repository.addSource(tree("primary:Music/子目录")); scanned(child, 1)
        assertEquals(3, repository.snapshot().tracks.size)
        assertEquals(initial, repository.snapshot().tracks.associate { it.id to it.addedAtMs })
        val legacy = repository.snapshot().tracks.first { it.id != track.id }
        MusicDatabase(app).use { helper ->
            helper.writableDatabase.execSQL("UPDATE tracks SET size = -2 WHERE id = ?", arrayOf(track.id))
            helper.writableDatabase.execSQL("UPDATE tracks SET added_at = 0 WHERE id = ?", arrayOf(legacy.id))
        }
        repository.scanSource(source); scanned(source, 3)
        assertEquals("metadata reread keeps original import time", initial[track.id]!!, repository.resolveTrack(track.id)!!.addedAtMs)
        assertEquals("migrated unknown timestamps stay unknown", 0L, repository.resolveTrack(legacy.id)!!.addedAtMs)
        assertEquals(2L, repository.resolveTrack(track.id)!!.playCount)
        assertEquals(2L, databaseCount(track.id)!!)
        repository.removeSource(source)
        assertEquals(track.id, repository.snapshot().tracks.single().id)
        assertEquals(initial[track.id]!!, repository.snapshot().tracks.single().addedAtMs)
        assertEquals(2L, repository.snapshot().tracks.single().playCount)
    }

    private fun rows(db: SQLiteDatabase, table: String, columns: List<String>): List<List<String?>> =
        db.rawQuery("SELECT ${columns.joinToString(",")} FROM $table ORDER BY rowid", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add((0 until cursor.columnCount).map { if (cursor.isNull(it)) null else cursor.getString(it) })
            }
        }
}
