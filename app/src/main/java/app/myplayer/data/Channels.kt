// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/** One stream from a playlist. [list] is empty for the built-in ones. */
data class Channel(val name: String, val url: String, val logo: String, val category: String, val country: String, val note: String, val headers: Map<String, String>, val list: String) {
    fun media(): Media {
        val ext = url.substringBefore('?').substringAfterLast('.', "").lowercase()
        // Provider lists mix films in with the channels.
        val film = ext != "ts" && ext in Library.VIDEO_EXT
        return Media(Uri.parse(url), "", if (film) "$name.$ext" else name, 0, 0, System.currentTimeMillis(), false, customKey = url, live = !film, headers = headers)
    }
}

data class StreamList(val name: String, val url: String)

/** The channel library: free public channels from iptv-org, plus the user's own playlists. */
class Channels(private val context: Context, private val prefs: Prefs, private val scope: CoroutineScope) {
    val all = MutableStateFlow<List<Channel>?>(null)
    var loading by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null)
    private val dir = File(context.filesDir, "channels").apply { mkdirs() }

    val lists: List<StreamList> get() = JSONArray(prefs.streamLists).let { a -> (0 until a.length()).map { i -> a.getJSONObject(i).run { StreamList(getString("name"), getString("url")) } } }
    private fun store(l: List<StreamList>) { prefs.streamLists = JSONArray(l.map { JSONObject().put("name", it.name).put("url", it.url) }).toString() }

    val favorites: Set<String> get() = prefs.streamFavorites.lines().filter { it.isNotEmpty() }.toSet()
    fun toggleFavorite(url: String) { val f = favorites; prefs.streamFavorites = (if (url in f) f - url else f + url).joinToString("\n") }

    val links: List<String> get() = prefs.streamLinks.lines().filter { it.isNotEmpty() }
    fun rememberLink(url: String) { prefs.streamLinks = (listOf(url) + (links - url)).take(20).joinToString("\n") }
    fun forgetLink(url: String) { prefs.streamLinks = (links - url).joinToString("\n") }

    fun find(url: String) = all.value?.find { it.url == url }

    /** Shows what is saved at once, then downloads anything older than a day. */
    fun load(force: Boolean = false) {
        if (loading) return
        loading = true
        problem = null
        scope.launch {
            try {
                if (all.value == null || force) all.value = withContext(Dispatchers.IO) { readAll() }.takeIf { it.isNotEmpty() } ?: all.value
                val old = (listOf(StreamList("", PUBLIC)) + lists).filter { force || System.currentTimeMillis() - file(it.url).lastModified() > 86_400_000 }
                var fresh = false
                for (l in old) runCatching { withContext(Dispatchers.IO) { fetch(l.url) } }
                    .onSuccess { fresh = true }.onFailure { problem = if (l.name.isEmpty()) if (all.value.isNullOrEmpty()) "Couldn't load the channels. Check your internet connection." else "Couldn't update the channels. Showing the saved list." else "Couldn't update ${l.name}: ${it.message}" }
                if (fresh) all.value = withContext(Dispatchers.IO) { readAll() }
            } finally { if (all.value == null) all.value = emptyList(); loading = false }
        }
    }

    /** Downloads everything again and returns once it is done. */
    suspend fun reload() { load(true); while (loading) kotlinx.coroutines.delay(100) }

    /** Null when it worked. */
    suspend fun add(name: String, url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            fetch(url)
            val n = file(url).bufferedReader().use { parse(it, name).size }
            if (n == 0) { file(url).delete(); throw IOException("No channels found at this address.") }
        }.exceptionOrNull()?.let { return@withContext it.message ?: "Couldn't load this playlist." }
        val list = readAll(lists.filter { it.url != url && it.name != name } + StreamList(name, url))
        withContext(Dispatchers.Main) { store(lists.filter { it.url != url && it.name != name } + StreamList(name, url)); all.value = list }
        null
    }

    fun remove(l: StreamList) { file(l.url).delete(); store(lists - l); all.value = all.value?.filter { it.list != l.name } }

    private fun file(url: String) = File(dir, "${java.util.UUID.nameUUIDFromBytes(url.toByteArray())}.m3u")

    private fun readAll(own: List<StreamList> = lists): List<Channel> {
        val saved = file(PUBLIC)
        // A build may carry a starting list in its assets. Without one, the first download fills the library.
        val source = if (saved.exists()) saved.inputStream() else runCatching { context.assets.open("channels.m3u") }.getOrNull()
        val public = source?.bufferedReader()?.use { parse(it, "") }.orEmpty().filter(::isFree)
        return own.flatMap { l -> file(l.url).takeIf { it.exists() }?.bufferedReader()?.use { parse(it, l.name) }.orEmpty() } + public
    }

    private fun fetch(url: String) {
        val c = URL(url).openConnection() as HttpURLConnection
        val part = File(dir, "${file(url).name}.part")
        try {
            c.connectTimeout = 20_000; c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", "ZPlayer/1.0")
            val code = try { c.responseCode } catch (e: IOException) { throw IOException("Couldn't connect. Check the address and your internet connection.") }
            if (code == 401 || code == 403) throw IOException("The server refused the login.")
            if (code != 200) throw IOException("The server answered with error $code.")
            c.inputStream.use { i -> part.outputStream().use { o ->
                val b = ByteArray(65536); var total = 0L
                while (true) { val n = i.read(b); if (n < 0) break; total += n; if (total > 150_000_000) throw IOException("This playlist is too large."); o.write(b, 0, n) }
            } }
            if (!part.renameTo(file(url))) throw IOException("Couldn't save the playlist.")
        } finally { c.disconnect(); part.delete() }
    }

    companion object {
        const val PUBLIC = "https://iptv-org.github.io/iptv/index.m3u"

        /** The playlist address of an IPTV account (Xtream login). */
        fun login(server: String, user: String, password: String): String {
            fun e(s: String) = URLEncoder.encode(s.trim(), "UTF-8")
            val base = server.trim().let { if ("://" in it) it else "http://$it" }.trimEnd('/')
            return "$base/get.php?username=${e(user)}&password=${e(password)}&type=m3u_plus&output=m3u8"
        }

        private val attribute = Regex("""([\w-]+)="([^"]*)"""")
        private val quality = Regex("""\s*\((\d{3,4}[pi])\)""")
        private val marks = Regex("""\s*\[([^\]]+)]""")

        fun parse(r: BufferedReader, list: String): List<Channel> {
            val out = ArrayList<Channel>()
            var name: String? = null
            var at = emptyMap<String, String>()
            var group = ""
            val headers = HashMap<String, String>()
            for (raw in r.lineSequence()) {
                val l = raw.trim()
                when {
                    l.startsWith("#EXTINF") -> {
                        at = attribute.findAll(l).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                        name = l.substring(l.indexOf(',', l.lastIndexOf('"').coerceAtLeast(0)) + 1).trim()
                        group = at["group-title"].orEmpty()
                        headers.clear()
                    }
                    l.startsWith("#EXTGRP:") -> if (group.isEmpty()) group = l.substringAfter(':').trim()
                    l.startsWith("#EXTVLCOPT:http-user-agent=") -> headers["User-Agent"] = l.substringAfter('=')
                    l.startsWith("#EXTVLCOPT:http-referrer=") -> headers["Referer"] = l.substringAfter('=')
                    l.isEmpty() || l.startsWith("#") -> Unit
                    name != null -> {
                        // Kodi style: address|User-Agent=...&Referer=...
                        l.substringAfter('|', "").split('&').forEach { p -> val k = p.substringBefore('='); if (k.equals("user-agent", true) || k.equals("referer", true)) headers[if (k.equals("referer", true)) "Referer" else "User-Agent"] = runCatching { URLDecoder.decode(p.substringAfter('='), "UTF-8") }.getOrDefault("") }
                        val full = name!!
                        val clean = full.replace(quality, "").replace(marks, "").trim().ifEmpty { full.ifEmpty { "Channel" } }
                        val note = (quality.findAll(full).map { it.groupValues[1] } + marks.findAll(full).map { it.groupValues[1] }).joinToString(" · ")
                        if ("://" in l) out += Channel(clean, l.substringBefore('|'), at["tvg-logo"].orEmpty(), group.substringBefore(';').ifEmpty { "Other" }.replace("Undefined", "Other"), country(at), note, HashMap(headers), list)
                        name = null
                        if (out.size >= 100_000) return out
                    }
                }
            }
            return out
        }

        private fun country(at: Map<String, String>): String {
            val code = (at["tvg-country"]?.takeIf { it.length == 2 } ?: at["tvg-id"].orEmpty().substringBefore('@').substringAfterLast('.', "").takeIf { it.length == 2 } ?: return "").uppercase()
            return Locale("", if (code == "UK") "GB" else code).getDisplayCountry(Locale.ENGLISH).takeIf { it != code }.orEmpty()
        }

        private val bareAddress = Regex("""^\w+://\d+\.\d+\.\d+\.\d+""")
        private val someonesLogin = Regex("""(?i)([?&](username|password|user|pass|token)=)|/live/[^/]+/[^/]+/\d+(\.|$)|^\w+://[^/]+/[^/]+/[^/]+/\d+(\.ts|\.m3u8)?$|^\w+://[^/]*@""")
        private val payTv = Regex("""(?i)\b(HBO|Cinemax|Showtime|Starz|ESPN|beIN|Sky|DAZN|TNT|Canal ?\+|Fox Sports|SuperSport|Eurosport|Star (Sports|Movies|Channel|Life|Plus)|Sony|Zee|Willow|Viaplay|Polsat Sport|Eleven Sports|TyC|Win Sports|Goltv|Movistar|AXN|Warner|Disney|Cartoon Network|Cartoonito|Boomerang|Discovery|National Geographic|Nat Geo|Paramount|AMC|FX|Syfy|TCM|Nick\w*|Comedy Central|MTV|VH1|Animal Planet|TLC|Lifetime|History|Universal|Premier Sports|Setanta|Sport ?TV|Arena Sport|Ziggo|NBA TV|NFL|Astro|Hum|Tring)\b""")
        private val freeServices = Regex("""(?i)jmp2\.uk|pluto|amagi|samsung|plex|roku|tubi|wurl|xumo|rakuten|stirr|distro|akamai|frequency""")

        /** The public list also carries copies of pay channels and links that use someone's login. Those stay out. */
        fun isFree(c: Channel): Boolean {
            if (bareAddress.containsMatchIn(c.url) || someonesLogin.containsMatchIn(c.url) || c.category == "XXX") return false
            return !payTv.containsMatchIn(c.name) || freeServices.containsMatchIn(c.url.substringAfter("//").substringBefore('/'))
        }
    }
}

/** Channel logos, kept in memory and in the system's web cache. */
object Logos {
    private val cache = object : LruCache<String, Bitmap>(12 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount / 1024 }
    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())
    private val gate = Semaphore(4)

    fun cached(url: String): Bitmap? = cache.get(url)

    suspend fun load(context: Context, url: String): Bitmap? {
        if (!url.startsWith("http") || url in failed) return null
        cache.get(url)?.let { return it }
        return gate.withPermit { withContext(Dispatchers.IO) {
            if (android.net.http.HttpResponseCache.getInstalled() == null) runCatching { android.net.http.HttpResponseCache.install(File(context.cacheDir, "logos"), 40L shl 20) }
            val b = runCatching {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                c.setRequestProperty("User-Agent", "ZPlayer/1.0")
                val bytes = c.inputStream.use { s -> val o = java.io.ByteArrayOutputStream(); val buf = ByteArray(16384); while (true) { val n = s.read(buf); if (n < 0) break; o.write(buf, 0, n); if (o.size() > 3_000_000) error("Too large") }; o.toByteArray() }
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
                var by = 1
                while (size.outWidth / (by * 2) >= 120) by *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = by })
            }.getOrNull()
            if (b != null) cache.put(url, b) else failed += url
            b
        } }
    }
}
