package com.mek.carmusic

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** File identities live independently from directory grants and user playlists. */
class MusicDatabase(context: Context, name: String = "music-library.db") : SQLiteOpenHelper(context, name, null, 6) {
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE sources (
            id INTEGER PRIMARY KEY AUTOINCREMENT, tree_uri TEXT NOT NULL UNIQUE, name TEXT NOT NULL,
            path TEXT NOT NULL, removable INTEGER NOT NULL, status TEXT NOT NULL, available INTEGER NOT NULL DEFAULT 1,
            progress INTEGER NOT NULL DEFAULT -1, detail TEXT NOT NULL DEFAULT '', scanned_at INTEGER NOT NULL DEFAULT 0,
            kind TEXT NOT NULL DEFAULT 'LOCAL', etag TEXT, last_modified TEXT)""")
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
        db.execSQL("CREATE INDEX source_tracks_track ON source_tracks(track_id)")
        db.execSQL("""CREATE TABLE playlists (
            id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, favorite INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE TABLE playlist_tracks (
            playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
            track_id INTEGER NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
            position INTEGER NOT NULL, PRIMARY KEY(playlist_id, track_id))""")
        db.execSQL("CREATE TABLE state (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        createTrackLyrics(db)
        createWebDavTables(db)
        db.execSQL("INSERT INTO playlists(name, favorite) VALUES('收藏', 1)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE sources ADD COLUMN available INTEGER NOT NULL DEFAULT 1")
            db.execSQL("UPDATE sources SET available = 0 WHERE status IN ('OFFLINE', 'PERMISSION_REQUIRED', 'SCANNING')")
        }
        if (oldVersion < 3) {
            // Older libraries have no reliable import timestamp or playback history.
            db.execSQL("ALTER TABLE tracks ADD COLUMN added_at INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE tracks ADD COLUMN play_count INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE sources ADD COLUMN kind TEXT NOT NULL DEFAULT 'LOCAL'")
            db.execSQL("ALTER TABLE sources ADD COLUMN etag TEXT")
            db.execSQL("ALTER TABLE sources ADD COLUMN last_modified TEXT")
        }
        if (oldVersion < 5) createTrackLyrics(db)
        if (oldVersion < 6) createWebDavTables(db)
    }

    private fun createWebDavTables(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS webdav_mounts (
            id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, base_url TEXT NOT NULL,
            destination_uri TEXT NOT NULL, destination_label TEXT NOT NULL, destination_source_id INTEGER,
            allow_cleartext INTEGER NOT NULL DEFAULT 0, cert_sha256 TEXT,
            status TEXT NOT NULL DEFAULT 'UNCHECKED', detail TEXT NOT NULL DEFAULT '',
            created_at INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS webdav_downloads (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            mount_id INTEGER NOT NULL REFERENCES webdav_mounts(id) ON DELETE CASCADE,
            remote_path TEXT NOT NULL, remote_url TEXT NOT NULL,
            target_dir TEXT NOT NULL DEFAULT '', file_name TEXT NOT NULL, overwrite INTEGER NOT NULL DEFAULT 0,
            state TEXT NOT NULL, bytes_done INTEGER NOT NULL DEFAULT 0, bytes_total INTEGER NOT NULL DEFAULT -1,
            etag TEXT, last_modified TEXT, error TEXT NOT NULL DEFAULT '',
            created_at INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS webdav_downloads_mount ON webdav_downloads(mount_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS webdav_downloads_state ON webdav_downloads(state)")
    }

    private fun createTrackLyrics(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS track_lyrics (
            identity TEXT PRIMARY KEY, provider TEXT NOT NULL, remote_id TEXT NOT NULL DEFAULT '',
            title TEXT NOT NULL DEFAULT '', artist TEXT NOT NULL DEFAULT '', album TEXT NOT NULL DEFAULT '',
            duration INTEGER NOT NULL DEFAULT 0, lrc TEXT NOT NULL,
            has_translation INTEGER NOT NULL DEFAULT 0, has_word_timing INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL DEFAULT 0, embedded_at INTEGER NOT NULL DEFAULT 0)""")
    }
}
