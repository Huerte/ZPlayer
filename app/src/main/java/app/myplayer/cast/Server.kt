// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.cast

import android.content.Context
import android.system.Os
import android.util.Base64
import app.myplayer.data.Media
import app.myplayer.data.Vault
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/**
 * Hands the video and its subtitles to the TV over Wi-Fi. Every address contains a random key that changes with each
 * casting session, so other devices on the network can't browse the phone.
 */
class Server(private val context: Context, private val vault: Vault) : GoogleTv.Shelf, Closeable {
    private val key = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val socket = ServerSocket(0, 50)
    private val port get() = socket.localPort
    /** Subtitles have their own door: a browser opens only six connections to each, and waiting ones must not block the video. */
    private val subtitles = ServerSocket(0, 50)
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "cast-server").apply { isDaemon = true } }
    private val open = ConcurrentHashMap.newKeySet<Socket>()
    private class Shared(val media: Media, val mime: String, val relay: LiveRelay?) {
        val lock = Object()
        // Guarded by [lock]. A waiting request is known by its own token, as a slot can be asked for again after a reload.
        val slots = HashMap<Int, ByteArray>(); val taken = HashSet<Int>(); val asked = HashSet<Int>(); val waiting = HashMap<Int, Any>()
        var round = 0
        /** Players for whole files fetch every subtitle once at the start. Others fetch them when chosen. */
        val holds = "mpegurl" !in mime && "dash" !in mime
        /** An address inside the channel that relative ones are added to, for DASH. */
        val folder = media.uri.toString().substringBefore('?').substringBeforeLast('/') + "/"
        val file get() = media.uri.toString().removePrefix(folder)
        fun clear() = synchronized(lock) { round++; slots.clear(); taken.clear(); asked.clear(); waiting.clear(); lock.notifyAll() }
    }
    private val shared = ConcurrentHashMap<Int, Shared>()
    private var last = 0
    private val art = Art(context)

    init { listOf(socket, subtitles).forEach { door -> pool.execute { while (!door.isClosed) { val s = try { door.accept() } catch (e: IOException) { break }; open += s; pool.execute { try { serve(s) } catch (_: Exception) { } finally { open -= s; runCatching { s.close() } } } } } } }

    /** [offAir] is called when a channel turns out to be dead. */
    fun share(
        m: Media,
        live: Boolean,
        bufferSeconds: Double = 15.0,
        onQualities: (TvItem, List<Quality>, Int, Boolean) -> Unit = { _, _, _, _ -> },
        onSignal: (TvItem, Boolean) -> Unit = { _, _ -> },
        offAir: (TvItem) -> Unit = {},
    ): TvItem {
        val id = ++last
        val web = m.uri.scheme == "http" || m.uri.scheme == "https"
        val mime = mime(m, live)
        lateinit var item: TvItem
        val relay = if (live && web) LiveRelay(
            m.uri.toString(),
            { url, list ->
                val (c, from) = connect(m, url, null, 8_000, 14_000)
                var whole = false
                try {
                    if (c.responseCode >= 400) throw IOException("${c.responseCode}")
                    val b = body(c)
                    // A plain stream never ends, so it must not be read here.
                    if (list && !isList(b)) throw LiveRelay.NotAList()
                    LiveRelay.Answer(from, b.readBytes(), c.contentType.orEmpty()).also { whole = true }
                } finally { if (!whole) c.disconnect() }
            },
            { offAir(item) },
            { weak -> onSignal(item, weak) },
            bufferSeconds,
            { list, active, fallback -> onQualities(item, list, active, fallback) },
        ) else null
        val toRetire = shared.values.toList()
        toRetire.forEach { it.clear() }
        if (toRetire.isNotEmpty()) retirePool.execute { toRetire.forEach { runCatching { it.relay?.close() } } }
        val dash = web && "dash" in mime
        val share = Shared(m, mime, relay)
        shared[id] = share
        // The TV may still read the previous video while the next one loads.
        shared.keys.filter { it < id - 1 }.forEach { shared.remove(it) }
        item = TvItem(id, mime, if (m.uri.scheme == "vault") "Private video" else m.title, live,
            { h -> if (dash) "http://${bracket(h)}:$port/$key/$id/dir/${share.file}" else if (web) proxied(h, id, m.uri.toString(), forceHls = mime == "application/x-mpegurl") else "http://${bracket(h)}:$port/$key/$id/video" },
            { h, slot -> "http://${bracket(h)}:${subtitles.localPort}/$key/$id/sub/$slot.vtt" },
            { h -> "http://${bracket(h)}:$port/$key/logo.png" })
        return item
    }

    private fun bracket(h: String) = if (':' in h) "[${h.substringBefore('%')}]" else h
    private fun proxied(host: String, id: Int, url: String, forceHls: Boolean = false) = "http://${bracket(host)}:$port${proxyPath(id, url, if (forceHls) ".m3u8" else "")}"
    private fun proxyPath(id: Int, url: String, ending: String = ""): String {
        val clean = url.substringBefore('?').substringBefore('#').lowercase()
        val ext = listOf(".m3u8", ".ts", ".m4s", ".mp4", ".aac", ".mp3", ".m4a", ".vtt", ".mpd", ".key").firstOrNull { clean.endsWith(it) }
            ?: ending
        return "/$key/$id/web/" + Base64.encodeToString(url.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) + ext
    }

    fun setRelayQuality(pinnedIndex: Int) {
        shared[last]?.relay?.setQuality(pinnedIndex)
    }

    override fun picture(host: String) = "http://${bracket(host)}:$port/$key/splash.jpg"
    override fun put(item: Int, slot: Int, vtt: String) { shared[item]?.run { synchronized(lock) { taken -= slot; slots[slot] = vtt.toByteArray(); lock.notifyAll() } } }
    override fun fetched(item: Int, slot: Int) = shared[item]?.run { synchronized(lock) { slot in taken } } == true
    override fun fresh(item: Int) { shared[item]?.clear() }
    override fun next(item: Int, slots: Int): Int? = shared[item]?.run { synchronized(lock) {
        val free = (1..slots).filter { it !in this.slots }
        if (!holds) free.firstOrNull() else free.firstOrNull { it in waiting } ?: free.firstOrNull { it !in asked }
    } }

    /** The text of a slot. Until there is one, the TV is left waiting for the answer, so it arrives the moment it's chosen. */
    private fun text(share: Shared, slot: Int, s: Socket, input: BufferedInputStream): ByteArray? {
        val mine = Any()
        val round = synchronized(share.lock) { share.asked += slot; share.slots[slot]?.let { return it }; if (!share.holds) return EMPTY; share.waiting[slot] = mine; share.round }
        try {
            while (true) {
                synchronized(share.lock) { if (share.round != round) return null; share.slots[slot]?.let { return it }; share.lock.wait(1000); if (share.round != round) return null; share.slots[slot]?.let { return it } }
                // Nothing is expected here, so an end of the stream means the TV hung up.
                s.soTimeout = 1; input.mark(1)
                val gone = try { (input.read() < 0).also { if (!it) input.reset() } } catch (e: java.net.SocketTimeoutException) { false }
                if (gone) return null
            }
        } finally { runCatching { s.soTimeout = 60_000 }; synchronized(share.lock) { if (share.waiting[slot] === mine) share.waiting.remove(slot) } }
    }

    override fun close() {
        val toRetire = shared.values.toList()
        shared.clear()
        toRetire.forEach { it.clear() }
        val sockets = open.toList()
        open.clear()
        retirePool.execute {
            runCatching { socket.close() }
            runCatching { subtitles.close() }
            toRetire.forEach { runCatching { it.relay?.close() } }
            sockets.forEach { s -> runCatching { s.close() } }
            pool.shutdownNow()
        }
    }

    // Requests

    private fun serve(s: Socket) {
        s.soTimeout = 60_000
        s.tcpNoDelay = true
        val input = BufferedInputStream(s.getInputStream())
        val out = s.getOutputStream()
        while (true) {
            val first = line(input) ?: return
            if (first.isEmpty()) continue
            val headers = HashMap<String, String>()
            while (true) { val l = line(input) ?: return; if (l.isEmpty()) break; if (headers.size > 100) return; headers[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':', "").trim() }
            val (method, target) = first.split(' ').let { it[0] to it.getOrElse(1) { "/" } }
            val head = method == "HEAD"
            val parts = target.substringBefore('?').trim('/').split('/')
            val share = if (parts.size >= 3 && parts[0] == key) shared[parts[1].toIntOrNull()] else null
            when {
                method == "OPTIONS" -> reply(out, 204, null, 0)
                parts.size == 2 && parts[0] == key && parts[1] in listOf("splash.jpg", "logo.png") && (method == "GET" || head) -> {
                    val img = if (parts[1] == "logo.png") art.logo else art.splash
                    reply(out, 200, if (parts[1] == "logo.png") "image/png" else "image/jpeg", img.size.toLong())
                    if (!head) out.write(img)
                }
                share == null || (method != "GET" && !head) -> reply(out, 404, null, 0)
                parts[2] == "sub" -> {
                    val slot = parts.getOrNull(3)?.substringBefore('.')?.toIntOrNull() ?: 0
                    val body = if (head) EMPTY else text(share, slot, s, input) ?: return
                    reply(out, 200, "text/vtt; charset=utf-8", body.size.toLong())
                    if (!head) { out.write(body); out.flush(); if (body !== EMPTY) synchronized(share.lock) { if (share.slots[slot] === body) share.taken += slot } }
                }
                parts[2] == "video" -> if (!file(share, headers["range"], head, out)) return
                parts[2] == "web" && parts.size == 4 -> if (!web(share, parts[1].toInt(), parts[3].substringBefore('.'), headers["range"], head, out)) return
                parts[2] == "dir" && parts.size >= 4 -> if (!pass(share, share.folder + first.split(' ')[1].substringAfter("/dir/"), headers["range"], head, out) { it }) return
                else -> reply(out, 404, null, 0)
            }
            out.flush()
            if (headers["connection"]?.lowercase() == "close") return
        }
    }

    private fun line(i: InputStream): String? {
        val b = StringBuilder()
        while (true) { val c = i.read(); if (c < 0) return null; if (c == 10) return b.toString().trimEnd('\r'); b.append(c.toChar()); if (b.length > 16_000) return null }
    }

    private fun reply(out: OutputStream, code: Int, type: String?, length: Long, more: String = "") {
        val word = when (code) { 200 -> "OK"; 204 -> "No Content"; 206 -> "Partial Content"; 416 -> "Range Not Satisfiable"; 404 -> "Not Found"; else -> "Error" }
        out.write(("HTTP/1.1 $code $word\r\n" + (if (type != null) "Content-Type: $type\r\n" else "") + (if (length >= 0) "Content-Length: $length\r\n" else "Connection: close\r\n") +
            // The player on the TV is a web page, and only reads answers that allow it.
            "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: *\r\nAccess-Control-Allow-Methods: GET, HEAD, OPTIONS\r\nAccess-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\nCache-Control: no-store\r\n$more\r\n").toByteArray())
    }

    /** Sends the asked-for part of a file. False means the connection can't be used again. */
    private fun file(share: Shared, range: String?, head: Boolean, out: OutputStream): Boolean {
        val source = try { source(share.media) } catch (e: Exception) { reply(out, 404, null, 0); return true }
        source.use { f ->
            val size = f.size
            var from = 0L
            var to = size - 1
            val r = range?.substringAfter("bytes=", "")?.substringBefore(',')?.trim().orEmpty()
            if (r.isNotEmpty()) {
                val a = r.substringBefore('-').toLongOrNull()
                val b = r.substringAfter('-', "").toLongOrNull()
                if (a == null && b != null) from = (size - b).coerceAtLeast(0) else { from = a ?: 0; if (b != null) to = minOf(b, size - 1) }
                if (from >= size || to < from) { reply(out, 416, null, 0, "Content-Range: bytes */$size\r\n"); return true }
            }
            reply(out, if (r.isEmpty()) 200 else 206, share.mime, to - from + 1, "Accept-Ranges: bytes\r\n" + if (r.isEmpty()) "" else "Content-Range: bytes $from-$to/$size\r\n")
            if (head) return true
            val buf = ByteArray(256 * 1024)
            var pos = from
            while (pos <= to) {
                val n = f.read(pos, buf, minOf(buf.size.toLong(), to - pos + 1).toInt())
                if (n <= 0) return false
                out.write(buf, 0, n)
                pos += n
            }
        }
        return true
    }

    private interface Source : Closeable { val size: Long; fun read(at: Long, b: ByteArray, n: Int): Int }

    private fun source(m: Media): Source = when {
        m.uri.scheme == "vault" -> vault.open(m.uri).let { r -> object : Source { override val size = r.size; override fun read(at: Long, b: ByteArray, n: Int) = r.read(at, b, 0, n); override fun close() = r.close() } }
        m.path.isNotEmpty() && File(m.path).canRead() -> RandomAccessFile(m.path, "r").let { r -> object : Source { override val size = r.length(); override fun read(at: Long, b: ByteArray, n: Int): Int { r.seek(at); return r.read(b, 0, n) }; override fun close() = r.close() } }
        else -> (context.contentResolver.openFileDescriptor(m.uri, "r") ?: throw IOException("Gone")).let { d -> object : Source { override val size = d.statSize; override fun read(at: Long, b: ByteArray, n: Int) = Os.pread(d.fileDescriptor, b, 0, n, at); override fun close() = d.close() } }
    }

    /**
     * Passes a web stream through the phone. Channels often need special headers or don't allow web players,
     * so the TV couldn't open most of them itself.
     */
    private fun web(share: Shared, id: Int, code: String, range: String?, head: Boolean, out: OutputStream): Boolean {
        val address = runCatching { String(Base64.decode(code, Base64.URL_SAFE)) }.getOrDefault("")
        if (!address.startsWith("http://") && !address.startsWith("https://")) { reply(out, 404, null, 0); return true }
        val relay = share.relay
        relay?.part(address)?.let { b ->
            if (range == null || range.trim() == "bytes=0-") { reply(out, 200, mediaMime(b.type, address, b.ending), b.bytes.size.toLong()); if (!head) out.write(b.bytes); return true }
        }
        relay?.list(address) { u, ending -> proxyPath(id, u, ending) }?.let { playlist(it, head, out); return true }
        return pass(share, address, range, head, out) { proxyPath(id, it) }
    }

    private fun playlist(text: String, head: Boolean, out: OutputStream) { val b = text.toByteArray(); reply(out, 200, "application/vnd.apple.mpegurl", b.size.toLong()); if (!head) out.write(b) }

    /** Passes on what is at [address] while it arrives. Addresses inside playlists are changed with [via]. */
    private fun pass(share: Shared, address: String, range: String?, head: Boolean, out: OutputStream, via: (String) -> String): Boolean {
        val (c, url) = try { connect(share.media, address, range) } catch (e: IOException) { reply(out, 502, null, 0); return true }
        var whole = false // read to the end, so the connection can serve the next request
        try {
            val status = c.responseCode
            if (status >= 400) { reply(out, status, null, 0); return true }
            val gz = "gzip".equals(c.contentEncoding, true)
            val body = body(c)
            if (isList(body)) {
                val text = body.readBytes().decodeToString().trimStart('\uFEFF')
                whole = true
                playlist(rewrite(text) { via(URL(url, it).toString()) }, head, out)
                return true
            }
            val length = if (gz) -1L else c.contentLengthLong
            val mimeType = mediaMime(c.contentType.orEmpty(), url.toString())
            reply(out, if (status == 206) 206 else 200, mimeType, length, "Accept-Ranges: bytes\r\n" + (if (!gz) c.getHeaderField("Content-Range")?.let { "Content-Range: $it\r\n" }.orEmpty() else ""))
            if (!head) {
                val buf = ByteArray(32768)
                while (true) {
                    val n = body.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (share.media.live) out.flush()
                }
                whole = true
            }
            return length >= 0
        } finally { if (!whole) c.disconnect() }
    }

    /** Opens a web address with the channel's own headers and follows redirects. */
    private fun connect(m: Media, address: String, range: String?, patience: Int = 12_000, silence: Int = 25_000): Pair<HttpURLConnection, URL> {
        var url = URL(address)
        var hops = 0
        val hasUa = m.headers.keys.any { it.equals("User-Agent", true) }
        while (true) {
            val c = url.openConnection() as HttpURLConnection
            c.connectTimeout = patience; c.readTimeout = silence
            c.instanceFollowRedirects = false // it wouldn't follow from http to https
            c.setRequestProperty("Accept-Encoding", "identity")
            if (!hasUa) c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
            m.headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (range != null) c.setRequestProperty("Range", range)
            val status = c.responseCode
            val to = c.getHeaderField("Location")
            if (status !in 300..399 || to == null || ++hops > 8) return c to url
            c.disconnect()
            url = URL(url, to)
            if (url.protocol != "http" && url.protocol != "https") throw IOException("Bad address")
        }
    }

    private fun body(c: HttpURLConnection) = BufferedInputStream(if ("gzip".equals(c.contentEncoding, true)) GZIPInputStream(c.inputStream) else c.inputStream, 65536)
    private fun isList(b: BufferedInputStream): Boolean {
        b.mark(32)
        val start = ByteArray(24).let { a -> var n = 0; while (n < 24) { val k = b.read(a, n, 24 - n); if (k < 0) break; n += k }; String(a, 0, n) }
        b.reset()
        return start.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("#EXTM3U", ignoreCase = true)
    }

    companion object {
        private val EMPTY = "WEBVTT\n\n".toByteArray()
        private val URI_PART = Regex("URI=\"([^\"]+)\"")
        private val retirePool = Executors.newCachedThreadPool { r -> Thread(r, "cast-retire").apply { isDaemon = true } }

        fun mediaMime(rawType: String, address: String, ending: String = ""): String {
            val clean = rawType.substringBefore(';').trim().lowercase()
            if (clean.isNotEmpty() && clean != "application/octet-stream" && clean != "binary/octet-stream") return rawType
            val path = ending.ifEmpty { address.substringBefore('?').substringBefore('#').lowercase() }
            return when {
                path.endsWith(".m3u8") -> "application/vnd.apple.mpegurl"
                path.endsWith(".m4s") || path.endsWith(".mp4") -> "video/mp4"
                path.endsWith(".aac") -> "audio/aac"
                path.endsWith(".m4a") -> "audio/mp4"
                path.endsWith(".mp3") -> "audio/mpeg"
                path.endsWith(".vtt") -> "text/vtt; charset=utf-8"
                path.endsWith(".mpd") -> "application/dash+xml"
                else -> "video/mp2t"
            }
        }

        /** Points every address inside an HLS playlist through [via]. */
        fun rewrite(text: String, via: (String) -> String) = text.lineSequence().joinToString("\n") { l ->
            when {
                l.isBlank() -> l
                l.startsWith("#") -> URI_PART.replace(l) { m -> if (m.groupValues[1].startsWith("data:")) m.value else "URI=\"${runCatching { via(m.groupValues[1]) }.getOrDefault(m.groupValues[1])}\"" }
                else -> runCatching { via(l.trim()) }.getOrDefault(l)
            }
        }

        fun mime(m: Media, live: Boolean): String {
            val name = (if (m.path.isNotEmpty()) m.path else m.name.ifEmpty { m.uri.path.orEmpty() }).substringBefore('?').lowercase()
            val link = m.uri.toString().lowercase()
            if (m.uri.scheme?.startsWith("http") == true) {
                if (".mpd" in link) return "application/dash+xml"
                if (".m3u8" in link || live || !Regex("""\.(mp4|m4v|mkv|webm|mov|mp3|m4a|aac|flac|ogg|wav)(\?|$)""").containsMatchIn(link)) return "application/x-mpegurl"
            }
            return when (name.substringAfterLast('.', "")) {
                "mkv" -> "video/x-matroska"; "webm" -> "video/webm"; "ts", "m2ts", "mts" -> "video/mp2t"
                "mp3" -> "audio/mpeg"; "m4a", "aac" -> "audio/mp4"; "flac" -> "audio/flac"; "ogg", "opus", "oga" -> "audio/ogg"; "wav" -> "audio/wav"
                "avi" -> "video/x-msvideo"; "wmv" -> "video/x-ms-wmv"; "flv" -> "video/x-flv"
                else -> if (m.audio) "audio/mpeg" else "video/mp4"
            }
        }
    }
}
