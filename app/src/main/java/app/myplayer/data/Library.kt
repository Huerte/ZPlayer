// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import kotlinx.coroutines.flow.first
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

data class Media(
    val uri: Uri,
    val path: String,
    val name: String,
    val size: Long,
    val duration: Long,
    val date: Long,
    val audio: Boolean,
    val width: Int = 0,
    val height: Int = 0,
    val artist: String = "",
    val album: String = "",
    /** Overrides the size-based key, for streams and private files. */
    val customKey: String? = null,
    /** A TV channel: no length, no resuming. */
    val live: Boolean = false,
    /** Sent with every request of a stream, when its server asks for them. */
    val headers: Map<String, String> = emptyMap(),
) {
    /** The byte size identifies a video well enough and survives renames and moves. */
    val key get() = customKey ?: if (size > 0) "s$size" else uri.toString()
    val folder: String get() = path.substringBeforeLast('/', "")
    val title get() = if (live) name else name.substringBeforeLast('.')
    /** What people read in the lists. Songs lose the leftovers of download sites: "Bitiw(128k).mp3" becomes "Bitiw". */
    val label get() = if (audio) tidy(title) else name

    companion object {
        fun tidy(s: String) = s.replace('_', ' ').replace(Regex("""[\p{So}\p{Cs}\x{1F000}-\x{1FAFF}\x{FE0F}]"""), " ").replace(Regex("""\s*\(\d{1,3}k?\)\s*$"""), "").replace(Regex("""(?i)\b(\w+n) t\b"""), "$1't").replace(Regex("""\s+"""), " ").trim(' ', '-').ifEmpty { s }
    }
}

data class Folder(val path: String, val items: List<Media>) {
    val name get() = if (path == Environment.getExternalStorageDirectory().path) "Internal storage" else path.substringAfterLast('/')
    val size get() = items.sumOf { it.size }
}

class Library(private val context: Context, private val prefs: Prefs, scope: CoroutineScope) {
    val videos = MutableStateFlow<List<Media>?>(null)
    val music = MutableStateFlow<List<Media>?>(null)
    val subBadges = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    /** How often the lists were read. */
    val loads = MutableStateFlow(0)
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private data class SortCache(val source: List<Media>, val sort: Int, val desc: Boolean, val out: List<Media>)
    @Volatile private var videoSortCache: SortCache? = null
    @Volatile private var musicSortCache: SortCache? = null

    init {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { refresh() }
        }
        runCatching { context.contentResolver.registerContentObserver(MediaStore.Files.getContentUri("external"), true, observer) }
        scope.launch(Dispatchers.IO) {
            for (r in requests) {
                val all = runCatching { load() }.getOrDefault(emptyList())
                val vids = all.filter { !it.audio }
                val mus = all.filter { it.audio }
                subBadges.value = scanSubBadges(vids)
                sorted(vids)
                sorted(mus)
                videos.value = vids
                music.value = mus
                loads.value++
                runCatching { findMissed(all) }
                delay(1500) // many files changing at once cause one reload, not hundreds
            }
        }
    }

    private fun scanSubBadges(vids: List<Media>): Map<String, List<String>> {
        val byFolder = vids.map { it.folder }.distinct().associateWith { d ->
            runCatching { File(d).list().orEmpty().filter { it.substringAfterLast('.').lowercase() in SUB_EXT } }.getOrDefault(emptyList())
        }
        return vids.associate { m ->
            m.path to byFolder[m.folder].orEmpty().filter { it.startsWith(m.title, true) }.map { it.substringAfterLast('.').uppercase() }.distinct().take(3)
        }
    }

    private val asked = HashSet<String>()
    private val forgotten = HashSet<String>()

    /** Android's own index can miss files that were copied over. Those are handed to it, and the list reloads by itself. */
    private fun findMissed(known: List<Media>) {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) return
        val have = known.mapTo(HashSet()) { it.path }
        val missed = Environment.getExternalStorageDirectory().walkTopDown().maxDepth(8)
            .onEnter { (prefs.showHidden && it.name != FileOps.TRASH && it.name != Vault.DIR || !it.name.startsWith(".")) && it.name != "Android" && (prefs.showNoMedia || !File(it, ".nomedia").exists()) }
            .filter { it.extension.lowercase() in VIDEO_EXT && it.path !in have && it.path !in asked && it.length() > 0 && !(it.extension == "ts" && it.length() < 500_000) }
            .map { it.path }.take(500).toList()
        asked += missed
        if (missed.isNotEmpty()) MediaScannerConnection.scanFile(context, missed.toTypedArray(), null, null)
    }

    fun refresh() { requests.trySend(Unit) }

    /** Refreshes and returns once the new list is there. */
    suspend fun reload() { val n = loads.value; refresh(); kotlinx.coroutines.withTimeoutOrNull(10_000) { loads.first { it > n } } }

    fun find(path: String) = videos.value?.find { it.path == path } ?: music.value?.find { it.path == path }

    @Suppress("DEPRECATION")
    private fun load(): List<Media> {
        val f = MediaStore.Files.FileColumns.MEDIA_TYPE
        val cols = arrayListOf("_id", "_data", "_size", "date_modified", f, "duration", "width", "height", "artist", "album")
        if (Build.VERSION.SDK_INT < 30) cols.removeAll(listOf("duration", "artist", "album"))
        val where = "$f IN (2,3) OR " + VIDEO_EXT.joinToString(" OR ") { "_data LIKE '%.$it'" }
        val out = ArrayList<Media>()
        // Files another app deleted stay in Android's index for a while.
        val sure = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
        val gone = ArrayList<String>()
        val noMedia = HashMap<String, Boolean>()
        // Before Android 11 the durations live only in the per-type tables.
        val durations = if (Build.VERSION.SDK_INT < 30) legacyDetails() else emptyMap()
        context.contentResolver.query(MediaStore.Files.getContentUri("external"), cols.toTypedArray(), where, null, null)?.use { c ->
            fun i(n: String) = c.getColumnIndex(n)
            val (id, data, size, date, type) = listOf("_id", "_data", "_size", "date_modified", f).map(::i)
            val dur = i("duration"); val w = i("width"); val h = i("height"); val art = i("artist"); val alb = i("album")
            while (c.moveToNext()) {
                val path = c.getString(data) ?: continue
                // Android leaves the size of files in hidden folders empty.
                val bytes = c.getLong(size).takeIf { it > 0 } ?: if (sure) File(path).length() else 0
                if (bytes <= 0 || "/${FileOps.TRASH}/" in path || "/${Vault.DIR}/" in path) continue
                if (sure && !File(path).exists()) { gone += path; continue }
                val t = c.getInt(type)
                val ext = path.substringAfterLast('.', "").lowercase()
                if (t != 2 && t != 3) {
                    if (ext == "ts" && bytes < 500_000) continue // TypeScript source, not video
                    if ("/." in path) { if (!prefs.showHidden) continue }
                    else if (!prefs.showNoMedia && inNoMedia(path.substringBeforeLast('/'), noMedia)) continue
                }
                val old = durations[c.getLong(id)]
                val length = if (dur >= 0) c.getLong(dur) else old?.first ?: 0
                val audio = t == 2
                if (audio) {
                    // Android files anything with a sound-like ending under audio, even theme files.
                    if (!isSong(path, length, bytes, prefs.hideVoiceNotes) || length in 1 until prefs.minMusicSeconds * 1000L) continue
                }
                val base = when (t) {
                    2 -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    3 -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    else -> MediaStore.Files.getContentUri("external")
                }
                fun known(s: String?) = s?.takeIf { it != "<unknown>" } ?: ""
                out += Media(
                    ContentUris.withAppendedId(base, c.getLong(id)), path, path.substringAfterLast('/'), bytes, length,
                    c.getLong(date) * 1000, audio, c.getInt(w), c.getInt(h),
                    known(if (art >= 0) c.getString(art) else old?.second), known(if (alb >= 0) c.getString(alb) else old?.third),
                )
            }
        }
        val tell = gone.filter { forgotten.add(it) }
        if (tell.isNotEmpty()) MediaScannerConnection.scanFile(context, tell.toTypedArray(), null, null) // makes Android drop them too
        return out
    }

    private fun legacyDetails(): Map<Long, Triple<Long, String?, String?>> = buildMap {
        for (u in listOf(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI))
            context.contentResolver.query(u, arrayOf("_id", "duration", "artist", "album"), null, null, null)?.use { c ->
                while (c.moveToNext()) put(c.getLong(0), Triple(c.getLong(1), c.getString(2), c.getString(3)))
            }
    }

    private fun inNoMedia(dir: String, cache: HashMap<String, Boolean>): Boolean {
        if (dir.length < 5) return false
        return cache.getOrPut(dir) { File(dir, ".nomedia").exists() || inNoMedia(dir.substringBeforeLast('/', ""), cache) }
    }

    fun sorted(list: List<Media>): List<Media> {
        if (list.isEmpty()) return list
        val s = prefs.sort
        val d = prefs.sortDesc
        val audio = list[0].audio
        val hit = (if (audio) musicSortCache else videoSortCache)?.takeIf { it.source === list && it.sort == s && it.desc == d }
        if (hit != null) return hit.out
        val by: Comparator<Media> = when (s) {
            0 -> Comparator { a, b -> natural(a.name, b.name) }
            2 -> compareBy { it.size }
            3 -> compareBy { it.duration }
            else -> compareBy { it.date }
        }
        val res = list.sortedWith(if (d) by.reversed() else by)
        val entry = SortCache(list, s, d, res)
        if (audio) musicSortCache = entry else videoSortCache = entry
        return res
    }

    companion object {
        private val SUB_EXT = setOf("srt", "vtt", "ass", "ssa", "smi", "sub")
        val VIDEO_EXT = listOf("mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "ts", "m2ts", "mts", "3gp", "3g2", "mpg", "mpeg", "m4v", "f4v", "vob", "rm", "rmvb", "asf", "divx", "ogv", "mxf", "dv", "wtv", "amv")

        val AUDIO_EXT = setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "wma", "ape", "alac", "aif", "aiff", "mka", "m4b", "mp2", "ac3", "dsf", "wv")
        private val NOT_SONGS = Regex("""/(ringtones?|notifications?|alarms?|ui|sounds?|recordings?|(my |sound |voice |call |phone |audio )?record(er|ings?)?s?|callrecord\w*|voice[ _-]?(notes?|memos?|messages?)?|whatsapp (voice notes|audio)|telegram audio|messenger)/""")

        /** Ringtones, recordings, voice messages and files that only look like sound don't belong in Music. */
        fun isSong(path: String, length: Long, size: Long, hideRecordings: Boolean): Boolean {
            val p = path.lowercase()
            if (p.substringAfterLast('.', "") !in AUDIO_EXT) return false
            // Without a length it is either broken or a format Android can't measure; real songs are never tiny.
            if (length <= 0 && size < 500_000) return false
            return !hideRecordings || !NOT_SONGS.containsMatchIn(p)
        }

        fun folders(list: List<Media>) = list.groupBy { it.folder }.map { Folder(it.key, it.value) }

        /** Orders "Episode 2" before "Episode 10" without allocating substrings. */
        fun natural(a: String, b: String): Int {
            var i = 0
            var j = 0
            val la = a.length
            val lb = b.length
            while (i < la && j < lb) {
                val ca = a[i]
                val cb = b[j]
                if (ca.isDigit() && cb.isDigit()) {
                    var iEnd = i
                    while (iEnd < la && a[iEnd].isDigit()) iEnd++
                    var jEnd = j
                    while (jEnd < lb && b[jEnd].isDigit()) jEnd++
                    var iStart = i
                    while (iStart < iEnd && a[iStart] == '0') iStart++
                    var jStart = j
                    while (jStart < jEnd && b[jStart] == '0') jStart++
                    val lenDiff = (iEnd - iStart) - (jEnd - jStart)
                    if (lenDiff != 0) return lenDiff
                    while (iStart < iEnd) {
                        val d = a[iStart] - b[jStart]
                        if (d != 0) return d
                        iStart++
                        jStart++
                    }
                    i = iEnd
                    j = jEnd
                } else {
                    val d = ca.lowercaseChar() - cb.lowercaseChar()
                    if (d != 0) return d
                    i++
                    j++
                }
            }
            return (la - i) - (lb - j)
        }
    }
}

/**
 * Thumbnails, kept in memory and on storage so a list shows them at once. At most two are made at a time
 * to keep scrolling smooth. Those of the private folder are never written out.
 */
object Thumbs {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount / 1024 }
    private val failed = HashSet<String>()
    private val gate = Semaphore(2)

    fun cached(m: Media): Bitmap? = cache.get(m.key)

    private fun folder(context: Context) = File(context.cacheDir, "thumbs")
    private fun name(key: String) = Integer.toHexString(key.hashCode()) + "-" + key.length + ".jpg"
    private fun file(context: Context, m: Media) = if (m.uri.scheme == "content" || m.uri.scheme == "file") File(folder(context), name(m.key)) else null
    private fun broken(m: Media) = synchronized(failed) { m.key in failed }

    suspend fun load(context: Context, m: Media, vault: Vault? = null): Bitmap? {
        cache.get(m.key)?.let { return it }
        if (broken(m)) return null
        return withContext(Dispatchers.IO) {
            val f = file(context, m)
            // A stored one is read straight away in RGB_565 (half the RAM), without waiting behind those still being made.
            f?.takeIf { it.exists() }?.let { decodeSmall(it.path) }?.also { cache.put(m.key, it) }
                ?: gate.withPermit { cache.get(m.key) ?: make(context, m, vault, f)?.also { cache.put(m.key, it) } }
        }
    }

    private fun decodeSmall(path: String): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeFile(path, opts)
    }.getOrNull()

    private fun make(context: Context, m: Media, vault: Vault?, keep: File?): Bitmap? {
        val b = runCatching {
            when {
                m.uri.scheme == "vault" -> vault?.thumbnail(m)
                Build.VERSION.SDK_INT >= 29 && m.uri.scheme == "content" -> context.contentResolver.loadThumbnail(m.uri, Size(320, 200), null)
                m.audio -> null
                else -> @Suppress("DEPRECATION") ThumbnailUtils.createVideoThumbnail(m.path, MediaStore.Images.Thumbnails.MINI_KIND)
            }
        }.getOrNull()
        if (b == null) synchronized(failed) { failed += m.key }
        else if (keep != null) runCatching {
            keep.parentFile!!.mkdirs()
            val part = File.createTempFile("new", null, keep.parentFile)
            part.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            if (!part.renameTo(keep)) part.delete()
        }
        return b
    }

    /** Makes the missing ones ahead of time, newest first. It waits while [busy], so it never disturbs a video or scrolling. */
    suspend fun warm(context: Context, videos: List<Media>, busy: () -> Boolean) {
        val ordered = withContext(Dispatchers.Default) { videos.sortedByDescending { it.date } }
        for (m in ordered) {
            val f = file(context, m) ?: continue
            while (busy()) delay(3000)
            val made = withContext(Dispatchers.IO) { if (!f.exists() && !broken(m)) gate.withPermit { make(context, m, null, f) != null } else false }
            if (made) delay(40) // keeps eMMC/CPU responsive on low-end devices
        }
    }

    /** Throws away the stored ones of files that are gone. */
    fun prune(context: Context, all: List<Media>) {
        val keep = all.mapTo(HashSet()) { name(it.key) }
        folder(context).listFiles()?.forEach { if (it.name !in keep) it.delete() }
    }

    fun drop(context: Context, m: Media) { cache.remove(m.key); File(folder(context), name(m.key)).delete() }
}
