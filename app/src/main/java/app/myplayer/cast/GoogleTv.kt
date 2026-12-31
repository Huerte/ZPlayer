// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.cast

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** One message of the Cast protocol: six protobuf fields behind a four byte length. */
class CastMessage(val source: String, val target: String, val space: String, val body: String) {
    fun bytes(): ByteArray {
        val o = ByteArrayOutputStream()
        fun num(v: Int) { var n = v; while (n > 127) { o.write(n and 127 or 128); n = n ushr 7 }; o.write(n) }
        fun text(field: Int, s: String) { val b = s.toByteArray(); o.write(field shl 3 or 2); num(b.size); o.write(b) }
        o.write(8); o.write(0)
        text(2, source); text(3, target); text(4, space)
        o.write(40); o.write(0)
        text(6, body)
        return o.toByteArray()
    }

    companion object {
        fun parse(b: ByteArray): CastMessage {
            var i = 0
            val s = Array(7) { "" }
            fun num(): Int { var r = 0; var shift = 0; while (true) { if (i >= b.size || shift > 28) throw IOException("Bad message"); val c = b[i++].toInt(); r = r or (c and 127 shl shift); if (c >= 0) return r; shift += 7 } }
            while (i < b.size) {
                val tag = num()
                when (tag and 7) {
                    0 -> num()
                    2 -> { val n = num(); if (n < 0 || n > b.size - i) throw IOException("Bad message"); if (tag shr 3 in 2..6) s[tag shr 3] = String(b, i, n); i += n }
                    else -> throw IOException("Bad message")
                }
            }
            return CastMessage(s[2], s[3], s[4], s[6])
        }
    }
}

/**
 * A Chromecast, Google TV or Android TV, driven directly over the Cast protocol.
 *
 * The TV is told about [SLOTS] subtitle tracks when a video loads, all served by the phone. Each change of subtitle,
 * timing or language fills a free slot and switches to it, so the video itself never has to load again.
 *
 * The player on the TV fetches all of them once, right when the video loads, and never asks again. So the phone lets
 * the requests for empty slots wait and answers them when there is something to show.
 */
class GoogleTv(
    override val name: String, private val host: String, private val port: Int, private val shelf: Shelf,
    /** Picks the network a new socket should use. */
    private val route: (Socket) -> Unit = {},
    /** How long a lost connection is repaired before giving up. */
    private val patience: Long = 180_000,
) : Tv {
    /** Where subtitle slots are published. Implemented by the phone's server. */
    interface Shelf {
        fun put(item: Int, slot: Int, vtt: String)
        fun fetched(item: Int, slot: Int): Boolean
        /** The video loads anew, so every slot is empty again. */
        fun fresh(item: Int)
        /** A slot the TV will still show when it's filled now, or null when none is left. */
        fun next(item: Int, slots: Int): Int?
        /** What the TV shows while nothing plays. */
        fun picture(host: String): String? = null
    }

    // Everything below is only touched on this thread.
    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "cast").apply { isDaemon = true } }
    private lateinit var events: TvEvents
    private var closed = false

    // Connection
    private var socket: Socket? = null
    private var round = 0           // counts connections, so messages of an old one are ignored
    private var request = 0
    private var heard = 0L
    private var downSince = 0L
    private var tries = 0
    private var session: String? = null // the running player on the TV, kept across reconnects
    private var transport: String? = null
    private var launching = false
    private var rejoining = false   // reconnected, and waiting to hear what the TV is doing
    private var me = ""             // the phone's address as the TV sees it
    private val waiting = LinkedHashMap<String, () -> Unit>() // commands given while disconnected, newest of each kind

    // The video
    private var item: TvItem? = null
    private var loadedFrom = ""     // the phone address the TV was given
    private var loadedUrl = ""
    private val sent = HashSet<String>() // every video address given to this TV, to tell our videos from others
    private var media = 0           // the TV's id of the running video, 0 when there is none
    private var haltedMedia = 0     // last mediaSessionId stopped or replaced by us, so its CANCELLED notice is ignored
    private var loadRequest = -1
    private var ignoreBefore = 0    // answers older than the last command would show its opposite
    private var ignoreSince = 0L
    private var position = 0.0
    private var positionAt = 0L
    private var length = 0L
    private var speed = 1f
    private var wantPlay = true
    private var phase = TvPhase.LOADING

    // Subtitles
    private var slot = 0
    private var active: TvSubs? = null
    private var given: TvSubs? = null // what the current slot holds, which can lag behind [active] while the TV loads
    private var check: ScheduledFuture<*>? = null
    private class Held(val s: TvSubs, val slot: Int)
    private val held = ArrayList<Held>() // what the TV already has, so going back to it costs no new slot
    private var pictured = false

    private fun now() = System.nanoTime() / 1_000_000
    private fun run(f: () -> Unit) { runCatching { io.execute { guard(f) } } }
    private fun later(ms: Long, f: () -> Unit) = runCatching { io.schedule({ guard(f) }, ms, TimeUnit.MILLISECONDS) }.getOrNull()
    private fun guard(f: () -> Unit) { if (!closed) try { f() } catch (e: IOException) { drop() } catch (e: Exception) { e.printStackTrace() } }

    override fun start(events: TvEvents) {
        this.events = events
        run { downSince = now(); connect() }
        beat()
    }

    /** Keeps the connection awake and notices when it silently died. */
    private fun beat() {
        later(4000) {
            try {
                if (socket != null) {
                    if (now() - heard > 12_000) throw IOException("Silent")
                    send("receiver-0", HEART, JSONObject().put("type", "PING"))
                    if (media != 0) command("GET_STATUS")
                }
            } finally { beat() }
        }
    }

    private fun connect() {
        if (socket != null) return
        tries++
        val plain = Socket()
        val s = try {
            runCatching { route(plain) }
            plain.connect(InetSocketAddress(host, port), 5000)
            plain.tcpNoDelay = true
            plain.soTimeout = 5000 // for the handshake only
            (TLS.socketFactory.createSocket(plain, host, port, true) as SSLSocket).apply { startHandshake() }
        } catch (e: Exception) { runCatching { plain.close() }; retry(); return }
        plain.soTimeout = 0
        socket = s
        me = plain.localAddress.hostAddress.orEmpty()
        heard = now()
        transport = null
        launching = false
        pictured = false
        val mine = ++round
        Thread({
            try {
                val d = DataInputStream(s.getInputStream().buffered())
                while (true) {
                    val n = d.readInt()
                    if (n < 0 || n > 1_000_000) throw IOException("Bad length")
                    val m = CastMessage.parse(ByteArray(n).also(d::readFully))
                    run { if (mine == round) { heard = now(); handle(m) } }
                }
            } catch (e: Exception) { run { if (mine == round) drop() } }
        }, "cast-reader").apply { isDaemon = true }.start()
        send("receiver-0", LINK, JSONObject().put("type", "CONNECT"))
        ask("receiver-0", RECEIVER, JSONObject().put("type", "GET_STATUS"))
    }

    /** The socket is gone. The TV usually keeps playing from its buffer, so this only starts repairing. */
    private fun drop() {
        val s = socket ?: return
        position = spot() / 1000.0; positionAt = now()
        round++
        socket = null
        transport = null
        rejoining = false
        // Closing a dead TLS socket can block for a while.
        Thread { runCatching { s.close() } }.apply { isDaemon = true }.start()
        downSince = now()
        tries = 0
        events.interrupted()
        retry()
    }

    private fun retry() {
        if (session == null && tries >= 3) return end("Couldn't connect to $name. Check that the TV is on and uses the same Wi-Fi.")
        if (now() - downSince > patience) return end("The connection to $name was lost.")
        later((tries * 1000L).coerceIn(500, 5000)) { connect() }
    }

    private fun end(reason: String) { if (closed) return; shut(); events.lost(reason) }
    private fun shut() { closed = true; round++; val s = socket; socket = null; Thread { runCatching { s?.close() } }.apply { isDaemon = true }.start(); io.shutdownNow() }

    private fun send(to: String, space: String, o: JSONObject) {
        val s = socket ?: throw IOException("Not connected")
        val b = CastMessage("sender-zplayer", to, space, o.toString()).bytes()
        val out = s.getOutputStream()
        out.write(byteArrayOf((b.size ushr 24).toByte(), (b.size ushr 16).toByte(), (b.size ushr 8).toByte(), b.size.toByte()) + b)
        out.flush()
    }

    private fun ask(to: String, space: String, o: JSONObject): Int { send(to, space, o.put("requestId", ++request)); return request }

    /** Runs now, or as soon as the TV is back and has the video. */
    private fun ready(kind: String, f: () -> Unit) { if (transport != null && !rejoining && loadRequest < 0) f() else { waiting.remove(kind); waiting[kind] = f } }
    private fun flush() { val w = waiting.values.toList(); waiting.clear(); w.forEach { it() } }
    private fun command(type: String, more: JSONObject.() -> Unit = {}): Int { val t = transport; return if (t == null || media == 0) 0 else ask(t, MEDIA, JSONObject().put("type", type).put("mediaSessionId", media).apply(more)) }
    private fun act(type: String, more: JSONObject.() -> Unit = {}) { val n = command(type, more); if (n > 0) { ignoreBefore = n; ignoreSince = now() } }

    // Messages from the TV

    private fun handle(m: CastMessage) {
        val o = runCatching { JSONObject(m.body) }.getOrNull() ?: return
        when (o.optString("type")) {
            "PING" -> send(m.source, HEART, JSONObject().put("type", "PONG"))
            "RECEIVER_STATUS" -> receiver(o.optJSONObject("status") ?: return)
            "LAUNCH_ERROR" -> end("$name refused to start casting.")
            // The player on the TV closed. Its status says whether something replaced it.
            "CLOSE" -> if (m.source == transport) { transport = null; ask("receiver-0", RECEIVER, JSONObject().put("type", "GET_STATUS")) }
            "MEDIA_STATUS" -> mediaStatus(o)
            "LOAD_FAILED", "INVALID_REQUEST" -> if (loadRequest >= 0 && o.optInt("requestId") == loadRequest) failed()
        }
    }

    private fun failed() { loadRequest = -1; media = 0; phase = TvPhase.FAILED; waiting.clear(); events.state(phase, spot(), 0); rest() }

    /** With nothing to play, the app's own picture replaces the empty screen of the TV's player. */
    private fun rest() {
        later(700) {
            val t = transport
            if (t == null || rejoining || media != 0 || loadRequest >= 0 || pictured || "load" in waiting) return@later
            val url = shelf.picture(me) ?: return@later
            pictured = true
            sent += url
            ask(t, MEDIA, JSONObject().put("type", "LOAD").put("autoplay", true).put("media", JSONObject().put("contentId", url).put("contentUrl", url).put("contentType", "image/jpeg").put("streamType", "NONE").put("metadata", JSONObject().put("metadataType", 0))))
        }
    }

    private fun receiver(s: JSONObject) {
        s.optJSONObject("volume")?.let {
            if (it.has("level")) events.volume(it.optDouble("level").toFloat())
            if (it.has("muted")) events.muted(it.optBoolean("muted"))
        }
        val apps = s.optJSONArray("applications") ?: JSONArray()
        val app = (0 until apps.length()).map { apps.getJSONObject(it) }.firstOrNull { it.optString("appId") == APP }
        when {
            app == null && session != null -> end("Casting was stopped on $name.")
            app == null -> if (!launching) { launching = true; ask("receiver-0", RECEIVER, JSONObject().put("type", "LAUNCH").put("appId", APP)); val mine = round; later(20_000) { if (mine == round && session == null) end("$name didn't answer. Restart the TV and try again.") } }
            session != null && app.optString("sessionId") != session -> end("Another device took over $name.")
            transport == null -> {
                val back = session != null
                session = app.optString("sessionId")
                val t = app.optString("transportId")
                transport = t
                send(t, LINK, JSONObject().put("type", "CONNECT"))
                if (back && item != null) { rejoining = true; loadRequest = -1; ask(t, MEDIA, JSONObject().put("type", "GET_STATUS")) } else { events.connected(false); flush(); rest() }
            }
        }
    }

    private fun mediaStatus(o: JSONObject) {
        val s = o.optJSONArray("status")?.optJSONObject(0)
        val answers = o.optInt("requestId")
        val state = s?.optString("playerState").orEmpty()
        if (rejoining) {
            rejoining = false
            // The TV gave up, never got the video, or knows an address the phone no longer has.
            if (s == null || state == "IDLE" || media == 0 || loadedFrom != me) { media = 0; events.connected(false); flush(); rest(); return }
            media = s.optInt("mediaSessionId")
            take(s, state)
            events.connected(true)
            flush()
            events.state(phase, spot(), length)
            return
        }
        if (s == null) {
            // Finished sessions vanish from the list.
            if (media != 0 && loadRequest < 0 && answers > ignoreBefore) { media = 0; phase = if (nearEnd()) TvPhase.ENDED else TvPhase.FAILED; events.state(phase, spot(), length); rest() }
            return
        }
        val id = s.optInt("mediaSessionId")
        val url = s.optJSONObject("media")?.optString("contentId").orEmpty()
        if (loadRequest >= 0) {
            // Until the new video answers, statuses still describe the one it replaces.
            if (answers != loadRequest && (id <= media || state == "IDLE" || url != loadedUrl)) return
            loadRequest = -1
            media = id
            take(s, state)
            if (state != "IDLE") flush()
            events.state(phase, spot(), length)
            return
        }
        if (media == 0) return
        if (id != media) {
            if (state != "IDLE" && id > media && url.isNotEmpty() && url !in sent) end("Another device started a video on $name.")
            if (id < media || url != loadedUrl) return
            media = id
        }
        if (ignoreBefore > 0) { if (answers >= ignoreBefore || now() - ignoreSince > 4000) ignoreBefore = 0 else if (state != "IDLE") return }
        if (state == "IDLE") when (s.optString("idleReason")) {
            "FINISHED" -> { media = 0; phase = TvPhase.ENDED }
            "CANCELLED" -> {
                if (id == haltedMedia || loadRequest >= 0) return
                return end("Casting was stopped on $name.")
            }
            "INTERRUPTED" -> return
            else -> { media = 0; phase = TvPhase.FAILED }
        } else take(s, state)
        events.state(phase, spot(), length)
        if (media == 0) rest()
    }

    private fun take(s: JSONObject, state: String) {
        s.optJSONObject("media")?.optDouble("duration")?.takeIf { !it.isNaN() && it > 0 }?.let { length = (it * 1000).toLong() }
        if (s.has("currentTime") && state != "IDLE") { position = s.optDouble("currentTime"); positionAt = now() }
        phase = when (state) { "PLAYING" -> TvPhase.PLAYING; "PAUSED" -> TvPhase.PAUSED; "IDLE" -> if (s.optString("idleReason") == "ERROR") TvPhase.FAILED else TvPhase.LOADING; else -> TvPhase.LOADING }
        if (phase == TvPhase.FAILED) media = 0
        if (phase == TvPhase.PLAYING) wantPlay = true else if (phase == TvPhase.PAUSED) wantPlay = false
    }

    private fun nearEnd() = length > 0 && spot() > length - 8000
    private fun spot() = (position * 1000 + if (phase == TvPhase.PLAYING && socket != null) (now() - positionAt) * speed else 0f).toLong().coerceAtLeast(0)

    // Commands

    override fun load(item: TvItem, atMs: Long, play: Boolean, subs: TvSubs?) = run {
        this.item = item
        active = subs
        waiting.clear()
        if (transport != null && !rejoining) loadNow(atMs, play) else waiting["load"] = { loadNow(atMs, play) }
    }

    private fun loadNow(atMs: Long, play: Boolean) {
        val i = item ?: return
        check?.cancel(false)
        pictured = false
        held.clear()
        slot = 0; length = 0; position = atMs / 1000.0; positionAt = now(); wantPlay = play; phase = TvPhase.LOADING; ignoreBefore = 0
        if (media != 0) haltedMedia = media
        loadedFrom = me
        val subs = active.takeIf { !i.live }
        given = subs
        shelf.fresh(i.id)
        if (subs != null) { slot = 1; shelf.put(i.id, slot, vtt(subs)); held += Held(subs, slot) }
        val url = i.url(me)
        loadedUrl = url
        sent += url
        val meta = JSONObject().put("metadataType", 0).put("title", i.title).put("subtitle", "ZPlayer · by Huerte")
        i.posterUrl?.invoke(me)?.let { img ->
            meta.put("images", JSONArray().put(JSONObject().put("url", img).put("width", 480).put("height", 480)))
        }
        val m = JSONObject().put("contentId", url).put("contentUrl", url).put("contentType", i.mime).put("streamType", if (i.live) "LIVE" else "BUFFERED")
            .put("metadata", meta)
            .put("textTrackStyle", look(subs?.style))
            .put("tracks", JSONArray().apply { if (!i.live) for (n in 1..SLOTS) put(JSONObject().put("trackId", n).put("type", "TEXT").put("subtype", "SUBTITLES").put("trackContentId", i.subtitleUrl(me, n)).put("trackContentType", "text/vtt").put("name", "Subtitle").put("language", "en")) })
        loadRequest = ask(transport ?: throw IOException("Not connected"), MEDIA, JSONObject().put("type", "LOAD").put("media", m).put("autoplay", play).put("activeTrackIds", JSONArray().apply { if (subs != null) put(slot) }).apply { if (atMs > 0 && !i.live) put("currentTime", atMs / 1000.0) })
        if (speed != 1f) waiting["rate"] = { sendRate() }
        val mine = loadRequest
        later(45_000) { if (loadRequest == mine) failed() }
        events.state(TvPhase.LOADING, atMs, 0)
    }

    override fun play() = run { wantPlay = true; ready("play") { act("PLAY") } }
    override fun pause() = run { wantPlay = false; ready("play") { act("PAUSE") } }
    override fun seek(ms: Long, play: Boolean) = run { ready("seek") { position = ms / 1000.0; positionAt = now(); act("SEEK") { put("currentTime", ms / 1000.0).put("resumeState", if (play) "PLAYBACK_START" else "PLAYBACK_PAUSE") } } }
    override fun rate(r: Float) = run { position = spot() / 1000.0; positionAt = now(); speed = r.coerceIn(0.5f, 2f); ready("rate") { sendRate() } }
    private fun sendRate() { command("SET_PLAYBACK_RATE") { put("playbackRate", speed.toDouble()) } }
    override fun volume(level: Float) = run { if (socket != null) ask("receiver-0", RECEIVER, JSONObject().put("type", "SET_VOLUME").put("volume", JSONObject().put("level", level.coerceIn(0f, 1f).toDouble()))) }
    override fun mute(on: Boolean) = run { if (socket != null) ask("receiver-0", RECEIVER, JSONObject().put("type", "SET_VOLUME").put("volume", JSONObject().put("muted", on))) }
    override fun halt() = run { check?.cancel(false); item = null; waiting.clear(); loadRequest = -1; if (media != 0) haltedMedia = media; command("STOP"); media = 0; rest() }

    override fun subtitles(s: TvSubs?) = run {
        active = s
        if (item != null) ready("subtitles") { showSubtitles() }
    }

    private fun showSubtitles() {
        val i = item ?: return
        if (media == 0 || i.live) return // the next load brings them along
        val s = active
        if (s == null) { command("EDIT_TRACKS_INFO") { put("activeTrackIds", JSONArray()) }; return }
        // A change of looks alone needs no new text. The height is part of the text.
        fun same(a: TvSubs) = a.lines === s.lines && a.delayMs == s.delayMs && a.style.linePct == s.style.linePct && (s.style.linePct < 0 || a.style.lineHeight == s.style.lineHeight)
        val now = given
        if (slot > 0 && now != null && same(now)) { command("EDIT_TRACKS_INFO") { put("activeTrackIds", JSONArray().put(slot)).put("textTrackStyle", look(s.style)) }; return }
        held.firstOrNull { same(it.s) && shelf.fetched(i.id, it.slot) }?.let {
            check?.cancel(false)
            slot = it.slot; given = s
            command("EDIT_TRACKS_INFO") { put("activeTrackIds", JSONArray().put(slot)).put("textTrackStyle", look(s.style)) }
            return
        }
        val mine = shelf.next(i.id, SLOTS) ?: return loadNow(spot(), wantPlay)
        slot = mine
        given = s
        shelf.put(i.id, mine, vtt(s))
        held += Held(s, mine)
        command("EDIT_TRACKS_INFO") { put("activeTrackIds", JSONArray().put(mine)).put("textTrackStyle", look(s.style)) }
        // A TV that doesn't pick up the new slot would show nothing, so as a last resort the video continues with it from the same spot.
        check?.cancel(false)
        check = later(6000) { if (item === i && slot == mine && active === s && media != 0 && transport != null && !shelf.fetched(i.id, mine)) loadNow(spot(), wantPlay) }
    }

    override fun close() {
        runCatching { io.execute { if (!closed) { runCatching { session?.let { ask("receiver-0", RECEIVER, JSONObject().put("type", "STOP").put("sessionId", it)) } }; shut() } } }
    }

    private fun look(s: TvStyle?): JSONObject {
        fun hex(argb: Int, alpha: Float) = String.format(Locale.US, "#%06X%02X", argb and 0xFFFFFF, (alpha * 255).toInt())
        val t = s ?: TvStyle(1f, -1, 1f, false, false, false)
        return JSONObject().put("foregroundColor", hex(t.color, 1f)).put("backgroundColor", hex(0, t.backAlpha)).put("edgeType", if (t.outline) "OUTLINE" else if (t.shadow) "DROP_SHADOW" else "NONE").put("edgeColor", "#000000FF")
            .put("fontScale", t.scale.toDouble()).put("fontStyle", if (t.bold) "BOLD" else "NORMAL").put("fontGenericFamily", "SANS_SERIF")
    }

    companion object {
        const val SLOTS = 100
        private const val APP = "CC1AD845" // the media player every Cast device ships with
        private const val LINK = "urn:x-cast:com.google.cast.tp.connection"
        private const val HEART = "urn:x-cast:com.google.cast.tp.heartbeat"
        private const val RECEIVER = "urn:x-cast:com.google.cast.receiver"
        private const val MEDIA = "urn:x-cast:com.google.cast.media"

        /** Cast devices sign their own certificates, so there is nothing to check them against. Only used for this connection. */
        private val TLS: SSLContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(@Suppress("CustomX509TrustManager") object : X509TrustManager {
                override fun checkClientTrusted(c: Array<X509Certificate>?, a: String?) = Unit
                override fun checkServerTrusted(c: Array<X509Certificate>?, a: String?) = Unit
                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }), SecureRandom())
        }
    }
}
