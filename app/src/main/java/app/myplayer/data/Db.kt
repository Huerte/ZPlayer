// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow

data class Progress(val key: String, val uri: String, val title: String, val position: Long, val duration: Long, val time: Long, val audio: Boolean) {
    val finished get() = duration > 0 && position >= duration * 95 / 100
}
data class Bookmark(val id: Long, val position: Long, val label: String)
data class Playlist(val id: Long, val name: String, val count: Int)
data class TrashItem(val id: Long, val path: String, val original: String, val size: Long, val time: Long)

/** All persistent state except simple settings. Every write bumps [version] so screens can reload. */
class Db(context: Context, name: String? = "player.db") : SQLiteOpenHelper(context, name, null, 1) {
    val version = MutableStateFlow(0)
    @Volatile private var progressCache: Map<String, Progress>? = null
    @Volatile private var hiddenCache: Set<String>? = null
    private var cleanedAudio = false

    private fun changed() {
        progressCache = null
        hiddenCache = null
        version.value++
    }

    private fun dropLegacyAudioProgress() {
        if (cleanedAudio) return
        cleanedAudio = true
        runCatching { writableDatabase.execSQL("DELETE FROM progress WHERE audio=1") }
    }

    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE progress(key TEXT PRIMARY KEY, uri TEXT NOT NULL, title TEXT NOT NULL, position INTEGER NOT NULL, duration INTEGER NOT NULL, time INTEGER NOT NULL, audio INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE bookmark(id INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT NOT NULL, position INTEGER NOT NULL, label TEXT NOT NULL)")
        db.execSQL("CREATE INDEX bookmark_key ON bookmark(key)")
        db.execSQL("CREATE TABLE playlist(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE)")
        db.execSQL("CREATE TABLE playlist_item(id INTEGER PRIMARY KEY AUTOINCREMENT, playlist INTEGER NOT NULL, path TEXT NOT NULL, UNIQUE(playlist, path))")
        db.execSQL("CREATE TABLE hidden(path TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE trash(id INTEGER PRIMARY KEY AUTOINCREMENT, path TEXT NOT NULL, original TEXT NOT NULL, size INTEGER NOT NULL, time INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE subtitle(key TEXT PRIMARY KEY, uri TEXT NOT NULL, delay INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("INSERT INTO playlist(id, name) VALUES($FAVORITES, 'My Favorites')")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    private fun <T> query(sql: String, vararg args: Any, map: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c ->
            buildList { while (c.moveToNext()) add(map(c)) }
        }

    private fun exec(sql: String, vararg args: Any) { writableDatabase.execSQL(sql, args); changed() }

    // Progress and history
    private fun progress(c: Cursor) = Progress(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getLong(4), c.getLong(5), c.getInt(6) == 1)
    fun progress(key: String): Progress? { dropLegacyAudioProgress(); return cachedProgress()[key] }
    fun allProgress(): Map<String, Progress> = cachedProgress()
    fun cachedProgress(): Map<String, Progress> {
        dropLegacyAudioProgress()
        progressCache?.let { return it }
        return query("SELECT * FROM progress WHERE audio=0", map = ::progress).associateBy { it.key }.also { progressCache = it }
    }
    fun history(): List<Progress> {
        dropLegacyAudioProgress()
        return query("SELECT * FROM progress WHERE audio=0 ORDER BY time DESC LIMIT 500", map = ::progress)
    }
    fun saveProgress(p: Progress) {
        if (p.audio) return
        exec("REPLACE INTO progress VALUES(?,?,?,?,?,?,0)", p.key, p.uri, p.title, p.position, p.duration, p.time)
    }
    fun removeProgress(key: String) = exec("DELETE FROM progress WHERE key=?", key)
    fun removeProgressByUri(uri: String) = exec("DELETE FROM progress WHERE uri=?", uri)
    fun clearStreamHistory() = exec("DELETE FROM progress WHERE audio=0 AND (uri LIKE 'http://%' OR uri LIKE 'https://%')")
    fun clearHistory() = exec("DELETE FROM progress WHERE uri NOT LIKE 'vault%'")

    // Bookmarks
    fun bookmarks(key: String) = query("SELECT id, position, label FROM bookmark WHERE key=? ORDER BY position", key) { Bookmark(it.getLong(0), it.getLong(1), it.getString(2)) }
    fun addBookmark(key: String, position: Long, label: String) = exec("INSERT INTO bookmark(key, position, label) VALUES(?,?,?)", key, position, label)
    fun removeBookmark(id: Long) = exec("DELETE FROM bookmark WHERE id=?", id)

    // Playlists
    fun playlists() = query("SELECT p.id, p.name, COUNT(i.id) FROM playlist p LEFT JOIN playlist_item i ON i.playlist=p.id GROUP BY p.id ORDER BY p.id") { Playlist(it.getLong(0), it.getString(1), it.getInt(2)) }
    fun createPlaylist(name: String): Long {
        val id = writableDatabase.insertWithOnConflict("playlist", null, ContentValues().apply { put("name", name.trim()) }, SQLiteDatabase.CONFLICT_IGNORE)
        changed()
        return id
    }
    fun renamePlaylist(id: Long, name: String): Boolean {
        val n = writableDatabase.updateWithOnConflict("playlist", ContentValues().apply { put("name", name.trim()) }, "id=?", arrayOf("$id"), SQLiteDatabase.CONFLICT_IGNORE)
        changed()
        return n > 0
    }
    fun deletePlaylist(id: Long) {
        if (id == FAVORITES) return
        exec("DELETE FROM playlist_item WHERE playlist=?", id)
        exec("DELETE FROM playlist WHERE id=?", id)
    }
    fun playlistPaths(id: Long) = query("SELECT path FROM playlist_item WHERE playlist=? ORDER BY id", id) { it.getString(0) }
    fun addToPlaylist(id: Long, paths: List<String>) {
        writableDatabase.beginTransaction()
        try {
            paths.forEach { writableDatabase.execSQL("INSERT OR IGNORE INTO playlist_item(playlist, path) VALUES(?,?)", arrayOf<Any>(id, it)) }
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
        changed()
    }
    fun removeFromPlaylist(id: Long, paths: List<String>) = paths.forEach { exec("DELETE FROM playlist_item WHERE playlist=? AND path=?", id, it) }
    fun isFavorite(path: String) = path in playlistPaths(FAVORITES)

    // Hidden folders
    fun hidden(): Set<String> {
        hiddenCache?.let { return it }
        return query("SELECT path FROM hidden") { it.getString(0) }.toSet().also { hiddenCache = it }
    }
    fun setHidden(path: String, hide: Boolean) = if (hide) exec("INSERT OR IGNORE INTO hidden VALUES(?)", path) else exec("DELETE FROM hidden WHERE path=?", path)
    fun clearHidden() = exec("DELETE FROM hidden")

    // Trash
    fun trash() = query("SELECT * FROM trash ORDER BY time DESC") { TrashItem(it.getLong(0), it.getString(1), it.getString(2), it.getLong(3), it.getLong(4)) }
    fun addTrash(path: String, original: String, size: Long, time: Long) = exec("INSERT INTO trash(path, original, size, time) VALUES(?,?,?,?)", path, original, size, time)
    fun removeTrash(id: Long) = exec("DELETE FROM trash WHERE id=?", id)

    // External subtitle chosen for a video
    fun subtitle(key: String) = query("SELECT uri, delay FROM subtitle WHERE key=?", key) { it.getString(0) to it.getLong(1) }.firstOrNull()
    fun saveSubtitle(key: String, uri: String, delay: Long) = exec("REPLACE INTO subtitle VALUES(?,?,?)", key, uri, delay)

    /** Keeps playlists pointing at a file after this app renames or moves it. */
    fun pathChanged(old: String, new: String) {
        writableDatabase.execSQL("UPDATE OR REPLACE playlist_item SET path=? WHERE path=?", arrayOf<Any>(new, old))
        writableDatabase.execSQL("UPDATE progress SET uri=? WHERE uri=?", arrayOf<Any>("file://" + new, "file://" + old))
        changed()
    }

    companion object { const val FAVORITES = 1L }
}
