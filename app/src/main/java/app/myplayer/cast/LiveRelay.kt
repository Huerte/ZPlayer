// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.cast

import java.net.URL
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** One media playlist of an HLS stream. */
class HlsList(val first: Long, val target: Int, val version: Int, val independent: Boolean, val ended: Boolean, val ranges: Boolean, val parts: List<Part>) {
    /** [key] and [map] are whole tags with full addresses. [tags] are the other lines that belong to this part. */
    class Part(val number: Long, val url: String, val seconds: Double, val tags: List<String>, val fresh: Boolean, val key: String?, val map: String?)

    companion object {
        private val URI_PART = Regex("URI=\"([^\"]+)\"")
        private val KEPT = listOf("#EXTINF", "#EXT-X-PROGRAM-DATE-TIME", "#EXT-X-BITRATE")

        fun parse(text: String, at: URL): HlsList {
            fun full(tag: String) = URI_PART.replace(tag) { m -> "URI=\"${if (m.groupValues[1].startsWith("data:")) m.groupValues[1] else URL(at, m.groupValues[1])}\"" }
            var number = 0L; var first = 0L; var target = 6; var version = 3; var independent = false; var ended = false; var ranges = false
            var key: String? = null; var map: String? = null; var fresh = false; var seconds = 0.0
            var tags = ArrayList<String>()
            val parts = ArrayList<Part>()
            for (raw in text.lineSequence()) {
                val l = raw.trim()
                when {
                    l.isEmpty() -> Unit
                    !l.startsWith("#") -> { parts += Part(number, URL(at, l).toString(), seconds, tags, fresh, key, map); number++; tags = ArrayList(); fresh = false }
                    l.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> { number = l.substringAfter(':').trim().toLongOrNull() ?: 0; first = number }
                    l.startsWith("#EXT-X-TARGETDURATION:") -> target = l.substringAfter(':').trim().toDoubleOrNull()?.let { Math.ceil(it).toInt() } ?: 6
                    l.startsWith("#EXT-X-VERSION:") -> version = l.substringAfter(':').trim().toIntOrNull() ?: 3
                    l == "#EXT-X-INDEPENDENT-SEGMENTS" -> independent = true
                    l == "#EXT-X-ENDLIST" -> ended = true
                    l == "#EXT-X-DISCONTINUITY" -> fresh = true
                    l.startsWith("#EXT-X-BYTERANGE") -> ranges = true
                    // Without its own IV, a part is unlocked with its number, so that number is written down here.
                    l.startsWith("#EXT-X-KEY:") -> key = if ("METHOD=NONE" in l) null else full(l)
                    l.startsWith("#EXT-X-MAP:") -> { if ("BYTERANGE" in l) ranges = true; map = full(l) }
                    KEPT.any { l.startsWith(it) } -> { if (l.startsWith("#EXTINF")) seconds = l.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0; tags += l }
                }
            }
            return HlsList(first, target, version, independent, ended, ranges, parts)
        }

        fun isMaster(text: String) = "#EXT-X-STREAM-INF" in text

        /** Leaves out qualities above [limit] bits per second. The smallest one always stays. */
        fun within(master: String, limit: Long): String {
            val lines = master.lines()
            fun need(l: String) = Regex("[:,]BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0
            val least = lines.filter { it.startsWith("#EXT-X-STREAM-INF") }.minOfOrNull(::need) ?: return master
            val out = ArrayList<String>()
            var skip = false
            for (l in lines) when {
                l.startsWith("#EXT-X-STREAM-INF") -> { skip = need(l) > maxOf(limit, least); if (!skip) out += l }
                skip && !l.startsWith("#") -> { if (l.isNotBlank()) skip = false }
                else -> out += l
            }
            return out.joinToString("\n")
        }
    }
}

/**
 * Steadies a live channel for the TV. Many channels only list their last few seconds, and a TV that falls behind that
 * short window keeps jumping forward. So the phone downloads every part as soon as it appears, shows the TV only parts
 * it already has, and keeps the older ones listed much longer than the channel does.
 */
class LiveRelay(private val get: (String) -> Answer) {
    /** [from] is where the answer came from, after redirects. */
    class Answer(val from: URL, val bytes: ByteArray, val type: String = "")

    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "cast-live").apply { isDaemon = true } }
    private val feeds = ConcurrentHashMap<String, Feed>()
    private val ready = ConcurrentHashMap<String, Answer>()
    @Volatile private var over = false
    /** Measured download speed in bits per second, 0 when unknown. */
    @Volatile var speed = 0L; private set

    fun part(url: String): Answer? = ready[url]

    /** The playlist as the TV should see it, or null when [address] isn't followed. */
    fun list(address: String, via: (String) -> String): String? = feeds[address]?.run { touched = now(); if (failing) null else show(via) }

    /** Starts following a playlist. Returns null when it isn't one this can help with. */
    fun follow(address: String, at: URL, text: String, via: (String) -> String): String? {
        val l = runCatching { HlsList.parse(text, at) }.getOrNull() ?: return null
        if (over || l.ended || l.ranges || l.parts.isEmpty()) return null
        val f = feeds.computeIfAbsent(address) { Feed(address).also { it.take(l); it.start() } }
        f.touched = now()
        f.await()
        return f.show(via)
    }

    /** Fetches a middle quality for a moment, to learn what the connection can carry. */
    fun measure(master: String, at: URL) {
        if (speed > 0) return
        val urls = master.lines().let { all -> all.indices.filter { all[it].startsWith("#EXT-X-STREAM-INF") }.mapNotNull { i -> all.drop(i + 1).firstOrNull { l -> l.isNotBlank() && !l.startsWith("#") } } }
        if (urls.size < 2) return
        runCatching {
            val list = get(URL(at, urls[urls.size / 2].trim()).toString())
            HlsList.parse(list.bytes.decodeToString(), list.from).parts.lastOrNull()?.let { timed(it.url) }
        }
    }

    fun close() { over = true; pool.shutdownNow(); feeds.values.forEach { it.wake() }; feeds.clear(); ready.clear() }

    private fun now() = System.nanoTime() / 1_000_000
    private var running = 0
    private fun timed(url: String): Answer {
        val beside = synchronized(this) { ++running }
        val from = now()
        try {
            val answer = get(url)
            val b = answer.bytes
            // Parts downloaded side by side share the connection.
            if (b.size > 30_000) { val s = b.size * 8000L / (now() - from).coerceAtLeast(1) * beside; speed = if (speed == 0L) s else (speed * 3 + s) / 4 }
            return answer
        } finally { synchronized(this) { running-- } }
    }

    private inner class Feed(private val address: String) {
        private inner class Held(val part: HlsList.Part, val after: Boolean) { var number = 0L; var done = false; var bytes = 0; var fresh = after }
        private val lock = Object()
        private val coming = ArrayDeque<Held>()  // downloading, in order
        private val shown = ArrayDeque<Held>()   // what the TV sees
        private var last = -1L                   // the channel's number of the newest part taken
        private var next = 0L                    // our own numbering, which never jumps back
        private var breaks = 0L                  // interruptions that already left the list
        private var gap = false
        private var target = 6; private var version = 3; private var independent = false
        @Volatile var touched = now()
        @Volatile var failing = false
        private var errors = 0

        fun wake() = synchronized(lock) { lock.notifyAll() }

        fun take(l: HlsList) = synchronized(lock) {
            target = maxOf(target.takeIf { last >= 0 } ?: 1, l.target); version = maxOf(version, l.version); independent = l.independent
            val end = l.first + l.parts.size - 1
            val restarted = last >= 0 && end < last - 3
            val news = when {
                last < 0 -> { next = l.first; var s = 0.0; l.parts.takeLastWhile { p -> (s < AT_START).also { s += p.seconds } } }
                restarted -> l.parts
                else -> l.parts.filter { it.number > last }
            }
            if (news.isEmpty()) return@synchronized
            // Parts that came and went between two looks leave a hole the TV must know about.
            val hole = last >= 0 && (restarted || news[0].number > last + 1)
            last = end
            news.forEachIndexed { i, p -> val h = Held(p, p.fresh || (i == 0 && hole)); coming += h; runCatching { pool.execute { fetch(h) } } }
        }

        private fun fetch(h: Held) {
            var b: Answer? = null
            for (t in 0..2) { if (over) return; b = try { timed(h.part.url) } catch (e: Exception) { null }; if (b != null) break; runCatching { Thread.sleep(300L * (t + 1)) } }
            synchronized(lock) {
                if (b != null && b.bytes.isNotEmpty()) { ready[h.part.url] = b; h.bytes = b.bytes.size }
                h.done = true
                while (coming.isNotEmpty() && coming.first().done) {
                    val d = coming.removeFirst()
                    if (d.bytes == 0) { gap = true; continue }
                    d.fresh = d.after || gap; gap = false
                    d.number = next++
                    shown += d
                }
                while (shown.size > 6 && (shown.sumOf { it.part.seconds } > WINDOW || shown.sumOf { it.bytes.toLong() } > MEMORY)) shown.removeFirst().let { if (it.fresh) breaks++; ready.remove(it.part.url) }
                lock.notifyAll()
            }
        }

        /** The TV starts smoothly when some seconds are already here. */
        fun await() = synchronized(lock) {
            val until = now() + 12_000
            while (!over && now() < until && coming.isNotEmpty() && shown.sumOf { it.part.seconds } < maxOf(9.0, target * 3.0)) lock.wait(200)
        }

        fun start() = Thread({
            while (!over && now() - touched < 25_000) {
                runCatching { Thread.sleep((target * 500L).coerceIn(1000, 4000)) }
                try { val a = get(address); take(HlsList.parse(a.bytes.decodeToString(), a.from)); errors = 0; failing = false } catch (e: Exception) { if (++errors > 8) failing = true }
            }
            feeds.remove(address)
            synchronized(lock) { shown.forEach { ready.remove(it.part.url) }; shown.clear(); coming.clear() }
        }, "cast-live-list").apply { isDaemon = true }.start()

        fun show(via: (String) -> String): String? = synchronized(lock) {
            if (shown.isEmpty()) return null
            val b = StringBuilder("#EXTM3U\n#EXT-X-VERSION:${maxOf(version, 6)}\n")
            if (independent) b.append("#EXT-X-INDEPENDENT-SEGMENTS\n")
            b.append("#EXT-X-TARGETDURATION:$target\n#EXT-X-MEDIA-SEQUENCE:${shown.first().number}\n#EXT-X-DISCONTINUITY-SEQUENCE:$breaks\n")
            b.append(String.format(Locale.US, "#EXT-X-SERVER-CONTROL:HOLD-BACK=%.1f\n", maxOf(target * 3.0, 12.0)))
            var key: String? = null; var map: String? = null
            for (h in shown) {
                val p = h.part
                if (h.fresh) b.append("#EXT-X-DISCONTINUITY\n")
                val k = p.key?.let { if ("IV=" in it || "METHOD=AES-128" !in it) it else it + String.format(Locale.US, ",IV=0x%032x", p.number) }
                if (k != key) { b.append(if (k == null) "#EXT-X-KEY:METHOD=NONE" else Server.rewrite(k, via)).append('\n'); key = k }
                if (p.map != null && p.map != map) { b.append(Server.rewrite(p.map, via)).append('\n'); map = p.map }
                p.tags.forEach { b.append(it).append('\n') }
                b.append(via(p.url)).append('\n')
            }
            b.toString()
        }
    }

    private companion object {
        const val AT_START = 30.0 // seconds fetched when a channel starts
        const val WINDOW = 90.0
        val MEMORY = minOf(48_000_000L, Runtime.getRuntime().maxMemory() / 5)
    }
}
