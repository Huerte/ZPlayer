// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class Progress(val key: String, val uri: String, val title: String, val position: Long, val duration: Long, val time: Long, val audio: Boolean) {
    val finished get() = duration > 0 && position >= duration * 95 / 100
}
data class Bookmark(val id: Long, val position: Long, val label: String)
data class Playlist(val id: Long, val name: String, val count: Int)
data class TrashItem(val id: Long, val path: String, val original: String, val size: Long, val time: Long)

/**
 * All persistent state except simple settings. Hot tables keep authoritative write-through snapshots in RAM and
 * persist asynchronously on [io] so playback ticks, channel switches and Compose recompositions never block on disk.
 */
class Db(context: Context, name: String? = "player.db") : SQLiteOpenHelper(context, name, null, 1) {
    val version = MutableStateFlow(0)
    private val lock = Any()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "zplayer-db").apply { isDaemon = true } }
    private data class SubEntry(val value: Pair<String, Long>?)

    @Volatile private var progressSnap: Map<String, Progress>? = null
    @Volatile private var historySnap: List<Progress>? = null
    @Volatile private var hiddenSnap: Set<String>? = null
    @Volatile private var favoritesSnap: Set<String>? = null
    @Volatile private var playlistsSnap: List<Playlist>? = null
    @Volatile private var trashSnap: List<TrashItem>? = null
    private val subCache = ConcurrentHashMap<String, SubEntry>()
    @Volatile private var cleanedAudio = false

    private fun bump() { version.value++ }

    private fun dropLegacyAudioProgress() {
        if (cleanedAudio) return
        cleanedAudio = true
        runCatching { writableDatabase.execSQL("DELETE FROM progress WHERE audio=1") }
    }

    /** Pre-populates in-memory snapshots on a background thread during startup. */
    fun warm() {
        cachedProgress()
        history()
        hidden()
        isFavorite("")
        playlists()
        trash()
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

    override fun close() {
        runCatching { io.submit {}.get(2, TimeUnit.SECONDS) }
        super.close()
    }

    private fun <T> query(sql: String, vararg args: Any, map: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c ->
            buildList { while (c.moveToNext()) add(map(c)) }
        }

    private fun writeAsync(sql: String, vararg args: Any) {
        val copy = arrayOf<Any>(*args)
        io.execute { runCatching { writableDatabase.execSQL(sql, copy) } }
    }

    // Progress and history
    private fun progress(c: Cursor) = Progress(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getLong(4), c.getLong(5), c.getInt(6) == 1)

    private fun ensureProgress(): Map<String, Progress> {
        progressSnap?.let { return it }
        return synchronized(lock) {
            progressSnap?.let { return@synchronized it }
            dropLegacyAudioProgress()
            query("SELECT * FROM progress WHERE audio=0", map = ::progress).associateBy { it.key }.also {
                progressSnap = it
                historySnap = null
            }
        }
    }

    fun progress(key: String): Progress? = ensureProgress()[key]
    fun allProgress(): Map<String, Progress> = ensureProgress()
    fun cachedProgress(): Map<String, Progress> = ensureProgress()

    fun history(): List<Progress> {
        historySnap?.let { return it }
        val all = ensureProgress().values
        return all.sortedByDescending { it.time }.take(500).also { historySnap = it }
    }

    fun saveProgress(p: Progress) {
        if (p.audio) return
        synchronized(lock) {
            val cur = ensureProgress()
            val prev = cur[p.key]
            // Skip redundant 5s ticks on live channels where position and duration stay 0.
            if (prev != null && prev.uri == p.uri && prev.title == p.title && prev.position == p.position && prev.duration == p.duration && abs(p.time - prev.time) < 30_000L) {
                return
            }
            val next = LinkedHashMap<String, Progress>(cur.size + 1)
            next.putAll(cur)
            next[p.key] = p
            progressSnap = next
            historySnap = null
            writeAsync("REPLACE INTO progress VALUES(?,?,?,?,?,?,0)", p.key, p.uri, p.title, p.position, p.duration, p.time)
        }
        bump()
    }

    fun removeProgress(key: String) {
        synchronized(lock) {
            val cur = ensureProgress()
            if (key in cur) {
                progressSnap = cur - key
                historySnap = null
            }
            writeAsync("DELETE FROM progress WHERE key=?", key)
        }
        bump()
    }

    fun removeProgressByUri(uri: String) {
        synchronized(lock) {
            progressSnap = ensureProgress().filterValues { it.uri != uri }
            historySnap = null
            writeAsync("DELETE FROM progress WHERE uri=?", uri)
        }
        bump()
    }

    fun clearStreamHistory() {
        synchronized(lock) {
            progressSnap = ensureProgress().filterValues { !it.uri.startsWith("http://") && !it.uri.startsWith("https://") }
            historySnap = null
            writeAsync("DELETE FROM progress WHERE audio=0 AND (uri LIKE 'http://%' OR uri LIKE 'https://%')")
        }
        bump()
    }

    fun clearHistory() {
        synchronized(lock) {
            progressSnap = ensureProgress().filterValues { it.uri.startsWith("vault") }
            historySnap = null
            writeAsync("DELETE FROM progress WHERE uri NOT LIKE 'vault%'")
        }
        bump()
    }

    // Bookmarks
    fun bookmarks(key: String) = query("SELECT id, position, label FROM bookmark WHERE key=? ORDER BY position", key) { Bookmark(it.getLong(0), it.getLong(1), it.getString(2)) }
    fun addBookmark(key: String, position: Long, label: String) { writableDatabase.execSQL("INSERT INTO bookmark(key, position, label) VALUES(?,?,?)", arrayOf<Any>(key, position, label)); bump() }
    fun removeBookmark(id: Long) { writableDatabase.execSQL("DELETE FROM bookmark WHERE id=?", arrayOf<Any>(id)); bump() }

    // Playlists
    fun playlists(): List<Playlist> {
        playlistsSnap?.let { return it }
        return query("SELECT p.id, p.name, COUNT(i.id) FROM playlist p LEFT JOIN playlist_item i ON i.playlist=p.id GROUP BY p.id ORDER BY p.id") {
            Playlist(it.getLong(0), it.getString(1), it.getInt(2))
        }.also { playlistsSnap = it }
    }

    fun createPlaylist(name: String): Long {
        val id = writableDatabase.insertWithOnConflict("playlist", null, ContentValues().apply { put("name", name.trim()) }, SQLiteDatabase.CONFLICT_IGNORE)
        playlistsSnap = null
        bump()
        return id
    }

    fun renamePlaylist(id: Long, name: String): Boolean {
        val n = writableDatabase.updateWithOnConflict("playlist", ContentValues().apply { put("name", name.trim()) }, "id=?", arrayOf("$id"), SQLiteDatabase.CONFLICT_IGNORE)
        playlistsSnap = null
        bump()
        return n > 0
    }

    fun deletePlaylist(id: Long) {
        if (id == FAVORITES) return
        writableDatabase.execSQL("DELETE FROM playlist_item WHERE playlist=?", arrayOf<Any>(id))
        writableDatabase.execSQL("DELETE FROM playlist WHERE id=?", arrayOf<Any>(id))
        playlistsSnap = null
        bump()
    }

    fun playlistPaths(id: Long) = query("SELECT path FROM playlist_item WHERE playlist=? ORDER BY id", id) { it.getString(0) }

    fun addToPlaylist(id: Long, paths: List<String>) {
        writableDatabase.beginTransaction()
        try {
            paths.forEach { writableDatabase.execSQL("INSERT OR IGNORE INTO playlist_item(playlist, path) VALUES(?,?)", arrayOf<Any>(id, it)) }
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
        playlistsSnap = null
        if (id == FAVORITES) favoritesSnap = null
        bump()
    }

    fun removeFromPlaylist(id: Long, paths: List<String>) {
        writableDatabase.beginTransaction()
        try {
            paths.forEach { writableDatabase.execSQL("DELETE FROM playlist_item WHERE playlist=? AND path=?", arrayOf<Any>(id, it)) }
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
        playlistsSnap = null
        if (id == FAVORITES) favoritesSnap = null
        bump()
    }

    fun isFavorite(path: String): Boolean {
        if (path.isEmpty()) {
            if (favoritesSnap == null) favoritesSnap = playlistPaths(FAVORITES).toSet()
            return false
        }
        val favs = favoritesSnap ?: playlistPaths(FAVORITES).toSet().also { favoritesSnap = it }
        return path in favs
    }

    // Hidden folders
    private fun ensureHidden(): Set<String> {
        hiddenSnap?.let { return it }
        return synchronized(lock) {
            hiddenSnap ?: query("SELECT path FROM hidden") { it.getString(0) }.toSet().also { hiddenSnap = it }
        }
    }

    fun hidden(): Set<String> = ensureHidden()

    fun setHidden(path: String, hide: Boolean) {
        synchronized(lock) {
            val cur = ensureHidden()
            hiddenSnap = if (hide) cur + path else cur - path
            if (hide) writeAsync("INSERT OR IGNORE INTO hidden VALUES(?)", path)
            else writeAsync("DELETE FROM hidden WHERE path=?", path)
        }
        bump()
    }

    fun clearHidden() {
        synchronized(lock) {
            hiddenSnap = emptySet()
            writeAsync("DELETE FROM hidden")
        }
        bump()
    }

    // Trash
    fun trash(): List<TrashItem> {
        trashSnap?.let { return it }
        return query("SELECT * FROM trash ORDER BY time DESC") {
            TrashItem(it.getLong(0), it.getString(1), it.getString(2), it.getLong(3), it.getLong(4))
        }.also { trashSnap = it }
    }

    fun addTrash(path: String, original: String, size: Long, time: Long) {
        writableDatabase.execSQL("INSERT INTO trash(path, original, size, time) VALUES(?,?,?,?)", arrayOf<Any>(path, original, size, time))
        trashSnap = null
        bump()
    }

    fun removeTrash(id: Long) {
        writableDatabase.execSQL("DELETE FROM trash WHERE id=?", arrayOf<Any>(id))
        trashSnap = null
        bump()
    }

    // External subtitle chosen for a video
    fun subtitle(key: String): Pair<String, Long>? =
        subCache.getOrPut(key) {
            SubEntry(query("SELECT uri, delay FROM subtitle WHERE key=?", key) { it.getString(0) to it.getLong(1) }.firstOrNull())
        }.value

    fun saveSubtitle(key: String, uri: String, delay: Long) {
        subCache[key] = SubEntry(uri to delay)
        writeAsync("REPLACE INTO subtitle VALUES(?,?,?)", key, uri, delay)
        bump()
    }

    /** Keeps playlists pointing at a file after this app renames or moves it. */
    fun pathChanged(old: String, new: String) {
        synchronized(lock) {
            val oldUri = "file://$old"
            val newUri = "file://$new"
            progressSnap = ensureProgress().mapValues { (_, v) -> if (v.uri == oldUri) v.copy(uri = newUri) else v }
            historySnap = null
            playlistsSnap = null
            favoritesSnap = null
            io.execute {
                runCatching {
                    writableDatabase.execSQL("UPDATE OR REPLACE playlist_item SET path=? WHERE path=?", arrayOf<Any>(new, old))
                    writableDatabase.execSQL("UPDATE progress SET uri=? WHERE uri=?", arrayOf<Any>(newUri, oldUri))
                }
            }
        }
        bump()
    }

    companion object { const val FAVORITES = 1L }
}
