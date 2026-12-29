// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import app.myplayer.cast.CastMessage
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/** Behaves like a Chromecast: same protocol, really downloads the video and subtitles, and can misbehave on request. */
class FakeTv(keys: InputStream) {
    private val server: SSLServerSocket
    private val open = CopyOnWriteArrayList<SSLSocket>()
    val port get() = server.localPort

    @Volatile var session = 0
    @Volatile var running = false
    @Volatile var media = 0
    @Volatile var state = "IDLE"
    @Volatile var reason = ""
    @Volatile var rate = 1.0
    @Volatile var duration = 20.0
    private var at = 0.0
    private var since = System.nanoTime()
    var volume = 0.5
    val loads = CopyOnWriteArrayList<JSONObject>()
    val seen = CopyOnWriteArrayList<String>()
    @Volatile var pictures = 0
    @Volatile var content = ""
    @Volatile var active = listOf<Int>()
    @Volatile var words = ""
    @Volatile var style = JSONObject()
    @Volatile var bytes = 0L
    @Volatile var type = ""
    @Volatile var rejectLoads = false
    /** Stops fetching subtitles, like a player that lost interest. */
    @Volatile var ignoreSubtitles = false; set(v) { field = v; if (v) forget() }
    @Volatile var refuse = false

    init {
        val k = KeyStore.getInstance("PKCS12").apply { load(keys, "faketv".toCharArray()) }
        val f = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(k, "faketv".toCharArray()) }
        server = SSLContext.getInstance("TLS").apply { init(f.keyManagers, null, null) }.serverSocketFactory.createServerSocket(0, 20, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        Thread { while (!server.isClosed) { val s = runCatching { server.accept() as SSLSocket }.getOrNull() ?: break; if (refuse) { s.close(); continue }; open += s; Thread { runCatching { talk(s) }; open -= s; runCatching { s.close() } }.start() } }.start()
    }

    @Synchronized fun position() = if (state == "PLAYING") at + (System.nanoTime() - since) / 1e9 * rate else at
    @Synchronized private fun set(s: String, p: Double = position()) { at = p; since = System.nanoTime(); state = s }

    private fun talk(s: SSLSocket) {
        val d = DataInputStream(s.inputStream)
        while (true) { val m = CastMessage.parse(ByteArray(d.readInt()).also(d::readFully)); answer(s, m, JSONObject(m.body)) }
    }

    private fun send(s: SSLSocket, from: String, space: String, o: JSONObject) = synchronized(s) { val b = CastMessage(from, "*", space, o.toString()).bytes(); java.io.DataOutputStream(s.outputStream).run { writeInt(b.size); write(b); flush() } }
    private fun all(from: String, space: String, o: JSONObject) = open.forEach { runCatching { send(it, from, space, o) } }

    private fun receiver(id: Int) = JSONObject().put("type", "RECEIVER_STATUS").put("requestId", id).put("status", JSONObject().put("volume", JSONObject().put("level", volume).put("muted", false)).put("applications", JSONArray().apply { if (running) put(JSONObject().put("appId", "CC1AD845").put("sessionId", "s$session").put("transportId", "web-$session")) }))
    private fun media(id: Int) = JSONObject().put("type", "MEDIA_STATUS").put("requestId", id).put("status", JSONArray().apply {
        if (media != 0) put(JSONObject().put("mediaSessionId", media).put("playerState", state).put("currentTime", position()).put("playbackRate", rate).put("media", JSONObject().put("duration", duration).put("contentId", content)).apply { if (state == "IDLE") put("idleReason", reason) })
    })

    private fun answer(s: SSLSocket, m: CastMessage, o: JSONObject) {
        val id = o.optInt("requestId")
        val type = o.getString("type")
        if (type != "PING" && type != "PONG" && type != "GET_STATUS") seen += type
        val me = "web-$session"
        when (m.space.substringAfterLast('.')) {
            "heartbeat" -> if (type == "PING") send(s, m.target, m.space, JSONObject().put("type", "PONG"))
            "receiver" -> {
                when (type) { "LAUNCH" -> { session++; running = true; media = 0 }; "STOP" -> { running = false; media = 0; state = "IDLE" }; "SET_VOLUME" -> o.getJSONObject("volume").let { if (it.has("level")) volume = it.getDouble("level") } }
                send(s, "receiver-0", m.space, receiver(id))
            }
            "media" -> {
                when (type) {
                    "LOAD" -> {
                        // The picture shown while nothing plays
                        if (o.getJSONObject("media").getString("contentType").startsWith("image/")) { pictures++; media++; content = o.getJSONObject("media").getString("contentId"); set("PAUSED", 0.0); send(s, me, m.space, media(id)); return }
                        loads += o
                        if (rejectLoads) { send(s, me, m.space, JSONObject().put("type", "LOAD_FAILED").put("requestId", id)); return }
                        fetchAll(o)
                        media++; content = o.getJSONObject("media").getString("contentId")
                        set("BUFFERING", o.optDouble("currentTime", 0.0))
                        style = o.getJSONObject("media").optJSONObject("textTrackStyle") ?: JSONObject()
                        send(s, me, m.space, media(id))
                        val mine = media
                        Thread { runCatching { fetch(o.getJSONObject("media").getString("contentUrl")); inOrder.submit { use(ids(o)) }.get(); if (mine == media) { set(if (o.optBoolean("autoplay")) "PLAYING" else "PAUSED"); all(me, m.space, media(0)) } }.onFailure { state = "IDLE"; reason = "ERROR"; all(me, m.space, media(0)) } }.start()
                        return
                    }
                    "PLAY" -> set("PLAYING"); "PAUSE" -> set("PAUSED")
                    "SEEK" -> set(if (o.optString("resumeState") == "PLAYBACK_PAUSE") "PAUSED" else "PLAYING", o.getDouble("currentTime"))
                    "SET_PLAYBACK_RATE" -> { set(state); rate = o.getDouble("playbackRate") }
                    "STOP" -> { state = "IDLE"; reason = "CANCELLED"; media = 0 }
                    "EDIT_TRACKS_INFO" -> { o.optJSONObject("textTrackStyle")?.let { style = it }; if (o.has("activeTrackIds")) inOrder.execute { runCatching { use(ids(o)) } } }
                }
                send(s, me, m.space, media(id))
            }
        }
    }

    // Like the real player: every track is fetched once when the video loads, six at a time, and never again.
    private var fetching = java.util.concurrent.Executors.newFixedThreadPool(6)
    private val lines = CopyOnWriteArrayList<HttpURLConnection>()
    private var texts = mapOf<Int, java.util.concurrent.Future<String>>()
    private fun forget() { fetching.shutdownNow(); lines.forEach { c -> Thread { runCatching { c.disconnect() } }.start() }; lines.clear() }
    private fun fetchAll(o: JSONObject) {
        forget()
        if (ignoreSubtitles) return
        val pool = java.util.concurrent.Executors.newFixedThreadPool(6); fetching = pool
        val t = o.getJSONObject("media").optJSONArray("tracks") ?: return
        texts = (0 until t.length()).map { t.getJSONObject(it) }.associate { k -> k.getInt("trackId") to pool.submit(java.util.concurrent.Callable { val c = URL(k.getString("trackContentId")).openConnection() as HttpURLConnection; lines += c; c.inputStream.use { String(it.readBytes()) }.also { lines -= c } }) }
    }

    private fun ids(o: JSONObject) = o.optJSONArray("activeTrackIds")?.let { a -> (0 until a.length()).map { a.getInt(it) } }.orEmpty()
    private fun use(ids: List<Int>) {
        if (ignoreSubtitles) { active = ids; return }
        words = ids.joinToString { n -> texts.getValue(n).get(8, java.util.concurrent.TimeUnit.SECONDS) }
        active = ids
    }

    /** Reads the start and the end like a real player does, and a playlist's first part. */
    private fun fetch(url: String) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("Range", "bytes=0-")
        check(c.responseCode in 200..299) { "HTTP ${c.responseCode}" }
        check(c.getHeaderField("Access-Control-Allow-Origin") == "*")
        type = c.contentType
        val b = c.inputStream.use { it.readBytes() }
        bytes = b.size.toLong()
        if (String(b, 0, minOf(7, b.size)) == "#EXTM3U") { val part = String(b).lines().first { it.isNotBlank() && !it.startsWith("#") }; fetch(URL(URL(url), part).toString()) }
    }

    private val inOrder = java.util.concurrent.Executors.newSingleThreadExecutor()

    // Trouble
    fun cut() = open.forEach { runCatching { it.close() } }
    fun remote(s: String) { set(s); all("web-$session", MEDIA, media(0)) }
    fun finish() { set("IDLE", duration); reason = "FINISHED"; all("web-$session", MEDIA, media(0)); }
    fun otherVideo() { media++; content = "http://elsewhere/x.mp4"; set("PLAYING", 0.0); all("web-$session", MEDIA, media(0)) }
    fun closeApp() { running = false; media = 0; all("receiver-0", RECEIVER, receiver(0)) }
    fun takeOver() { session++; media = 0; all("receiver-0", RECEIVER, receiver(0)) }
    fun close() { server.close(); cut() }

    private companion object { const val MEDIA = "urn:x-cast:com.google.cast.media"; const val RECEIVER = "urn:x-cast:com.google.cast.receiver" }
}
