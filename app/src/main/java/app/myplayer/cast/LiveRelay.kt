// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.cast

import java.io.IOException
import java.net.URL
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One media playlist of an HLS stream. */
class HlsList(val first: Long, val target: Int, val version: Int, val independent: Boolean, val ended: Boolean, val ranges: Boolean, val parts: List<Part>) {
    /** [key] and [map] are whole tags with full addresses. [tags] are the other lines that belong to this part. */
    class Part(val number: Long, val url: String, val seconds: Double, val tags: List<String>, val fresh: Boolean, val key: String?, val map: String?)

    /** Whether [LiveRelay] can take this one over part by part. */
    val steady get() = !ended && !ranges && parts.isNotEmpty() && parts.none { it.map != null || it.key?.contains("METHOD=AES-128") == false }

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
        fun hasSeparateAudio(text: String) = Regex("""#EXT-X-MEDIA:[^\n]*TYPE=AUDIO[^\n]*URI=""", RegexOption.IGNORE_CASE).containsMatchIn(text)

        private val GROUPS = Regex(""",(?:AUDIO|VIDEO|SUBTITLES|CLOSED-CAPTIONS)=(?:"[^"]*"|[^,"]*)""")
        private val STANDARD_HEIGHTS = setOf(144, 240, 270, 288, 360, 400, 406, 432, 480, 504, 540, 576, 720, 900, 1080, 1440, 2160)
        private val RES_TAG_HINT = Regex("""(?i)\b(144|240|270|288|360|400|406|432|480|504|540|576|720|900|1080|1440|2160)p\b""")
        private val RES_URL_HINT = Regex("""(?i)(?:^|[/_.-])(144|240|270|288|360|400|406|432|480|504|540|576|720|900|1080|1440|2160)p?(?:[/_.-]|$)""")

        private fun inferHeight(tag: String, url: String): Int {
            Regex("RESOLUTION=\\d+x(\\d+)").find(tag)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
            Regex("""NAME="([^"]+)"""").find(tag)?.groupValues?.get(1)?.let { name ->
                RES_TAG_HINT.find(name)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in STANDARD_HEIGHTS }?.let { return it }
            }
            val cleanPath = url.substringBefore('?').substringBefore('#')
            RES_URL_HINT.findAll(cleanPath).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in STANDARD_HEIGHTS }?.let { return it }
            return 0
        }

        /** The qualities of a channel the TV can switch between, smallest first. */
        fun qualities(master: String, at: URL): List<Quality> {
            val lines = master.lines().map { it.trim() }
            class Found(val tag: String, val url: String) {
                val bits = Regex("[:,]BANDWIDTH=(\\d+)").find(tag)?.groupValues?.get(1)?.toLongOrNull() ?: 0
                val height = inferHeight(tag, url)
                val fps = Regex("FRAME-RATE=([\\d.]+)").find(tag)?.groupValues?.get(1)?.toDoubleOrNull()?.let { Math.round(it).toInt() } ?: 0
                val codec = Regex("(avc|hvc|hev|vp0|av0)").find(tag.substringAfter("CODECS=", ""))?.value?.replace("hev", "hvc")
            }
            var all = lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") }.mapNotNull { i -> lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }?.let { Found(lines[i], URL(at, it).toString()) } }
            // Sound alone isn't a quality of a picture, and few TVs gain from more than Full HD over Wi-Fi.
            if (all.any { it.height > 0 }) all = all.filter { it.height > 0 }
            if (all.any { it.height in 1..1088 }) all = all.filter { it.height <= 1088 }
            if (all.any { it.codec == "avc" }) all = all.filter { it.codec == "avc" }
            return all.sortedBy { it.bits }.distinctBy { it.url }.map { Quality(it.url, it.bits, GROUPS.replace(it.tag, ""), it.height, it.fps) }
        }
    }
}

/** One quality of a channel. [tag] describes it to the TV. */
class Quality(val url: String, val bits: Long, val tag: String, val height: Int = 0, val fps: Int = 0)

/**
 * Steadies a live channel for the TV. Many channels only list their last few seconds, and a TV that falls behind that
 * short window keeps jumping forward. So the phone downloads every part as soon as it appears, shows the TV only parts
 * it already has, and keeps the older ones listed much longer than the channel does.
 *
 * The TV only ever sees one quality. It can't choose by itself, as everything the phone already has arrives at the speed
 * of the Wi-Fi, however slow the internet is. The phone knows both, so it picks the quality and changes it on the way.
 */
class LiveRelay(
    private val address: String,
    private val get: (url: String, list: Boolean) -> Answer,
    private val down: () -> Unit = {},
    private val onSignal: (weak: Boolean) -> Unit = {},
    bufferSeconds: Double = 15.0,
    private val onQualities: (qualities: List<Quality>, activeIndex: Int, autoFallback: Boolean) -> Unit = { _, _, _ -> },
) {
    private val goalSec = bufferSeconds.coerceIn(4.0, 60.0)
    private val startSec = (goalSec + 4.0).coerceAtLeast(8.0)
    private val windowSec = maxOf(75.0, goalSec * 2.5)
    @Volatile private var pinnedLevel = -1
    /** [from] is where the answer came from, after redirects. */
    class Answer(val from: URL, val bytes: ByteArray, val type: String = "") {
        /** Players tell the kind of a part by the end of its address, or else ask for it one more time. */
        val ending by lazy { fun at(i: Int) = bytes.getOrElse(i) { 0 }.toInt() and 255
            when {
                at(0) == 0x47 -> ".ts"
                at(0) == 'I'.code && at(1) == 'D'.code && at(2) == '3'.code || at(0) == 0xFF && at(1) and 0xF6 == 0xF0 -> ".aac"
                String(bytes, minOf(4, bytes.size), minOf(4, maxOf(0, bytes.size - 4)), Charsets.ISO_8859_1) in listOf("ftyp", "styp", "moof", "sidx") -> ".mp4"
                else -> ""
            } }
    }
    /** What was asked for isn't a playlist, like a plain stream or a DASH channel. */
    class NotAList : IOException("Not a playlist")

    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "cast-live").apply { isDaemon = true } }
    private val ready = ConcurrentHashMap<String, Answer>()
    @Volatile private var over = false
    @Volatile private var feed: Feed? = null
    /** Measured download speed in bits per second, 0 when unknown. */
    @Volatile var speed = 0L; private set

    // The answer to the first request: a playlist, or null when the channel goes to the TV as it is.
    private val opened = CountDownLatch(1)
    @Volatile private var head: ((via: (String, String) -> String) -> String)? = null

    init { Thread({ try { open() } catch (_: InterruptedException) { } finally { opened.countDown() } }, "cast-live-open").apply { isDaemon = true }.start() }

    fun part(url: String): Answer? = ready[url]

    /** The playlist as the TV should see it, or null when [url] isn't followed. */
    fun list(url: String, via: (String, String) -> String): String? {
        if (url == address) { opened.await(20, TimeUnit.SECONDS); head?.let { h -> return feed.let { f -> if (f == null || f.url != address) h(via) else { f.await(); f.show(via) } } } }
        return feed?.takeIf { it.url == url }?.run { touched = now(); await(); show(via) }
    }

    /** A dead channel is told apart from a slow one here, so nobody has to watch a TV that loads forever. */
    private fun open() {
        val until = now() + 18_000
        var tries = 0
        while (!over) {
            try { if (begin()) return } catch (e: NotAList) { return } catch (e: IOException) { }
            if (++tries >= 3 || now() > until) { if (!over) { failing = true; down() }; return }
            Thread.sleep(600)
        }
    }

    private fun begin(): Boolean {
        val a = get(address, true)
        val text = a.bytes.decodeToString().trimStart('\uFEFF')
        val master = HlsList.isMaster(text)
        fun asItIs(): Boolean {
            head = { via -> Server.rewrite(text) { via(URL(a.from, it).toString(), if (master) ".m3u8" else "") } }
            return true
        }
        if (!master) {
            val l = HlsList.parse(text, a.from)
            if (l.parts.isEmpty() && !l.ended) throw IOException("Empty")
            if (!l.steady) return true // passed on as it is, and read anew each time
            follow(address, listOf(Quality(address, 0, "")), 0, l); head = { "" }
            return true
        }
        val all = HlsList.qualities(text, a.from)
        // Separate sound has its own playlist, and the two must stay in step.
        if (HlsList.hasSeparateAudio(text) || all.isEmpty()) return asItIs()
        // Every channel starts on Auto, picking a safe initial tier for the measured bandwidth and climbing if faster.
        val fits = if (known > 0) minOf(known * 2 / 3, FIRST) else FIRST
        val start = all.indexOfLast { it.bits <= fits }.coerceAtLeast(0)
        // When one quality is broken, its neighbours may still work.
        for (i in all.indices.sortedBy { kotlin.math.abs(it - start) }) {
            val q = all[i]
            val l = try { get(q.url, true).let { HlsList.parse(it.bytes.decodeToString(), it.from) } } catch (e: IOException) { continue }
            if (l.parts.isEmpty() && !l.ended) continue
            if (!l.steady) return asItIs()
            follow(q.url, all, i, l)
            onQualities(all, i, false)
            head = { via -> "#EXTM3U\n#EXT-X-VERSION:3\n${q.tag}\n${via(q.url, ".m3u8")}\n" }
            return true
        }
        return false
    }

    private fun follow(url: String, all: List<Quality>, at: Int, l: HlsList) { feed = Feed(url, all, at).also { it.take(l); it.start() } }

    /** Pins a specific quality index (>= 0) or restores automatic bandwidth adaptation (-1). */
    fun setQuality(pinnedIndex: Int) {
        pinnedLevel = pinnedIndex
        feed?.wake()
    }

    fun close() { over = true; pool.shutdownNow(); feed?.wake(); feed = null; ready.clear() }

    @Volatile private var failing = false
    private fun now() = System.nanoTime() / 1_000_000
    private var running = 0
    private fun timed(url: String): Answer {
        val beside = synchronized(this) { ++running }
        val from = now()
        try {
            val answer = get(url, false)
            val b = answer.bytes
            // Parts downloaded side by side share the connection.
            if (b.size > 30_000) { val s = b.size * 8000L / (now() - from).coerceAtLeast(1) * beside; speed = if (speed == 0L) s else (speed * 2 + s) / 3; known = speed }
            return answer
        } finally { synchronized(this) { running-- } }
    }

    private inner class Feed(val url: String, private val all: List<Quality>, private var level: Int) {
        private inner class Held(val part: HlsList.Part, val after: Boolean) { var number = 0L; var done = false; var bytes = 0; var fresh = after; var ending = "" }
        private val lock = Object()
        private val coming = ArrayDeque<Held>()  // downloading, in order
        private val shown = ArrayDeque<Held>()   // what the TV sees
        private var last = -1L                   // the channel's number of the newest part taken
        private var next = 0L                    // our own numbering, which never jumps back
        private var breaks = 0L                  // interruptions that already left the list
        private var gap = false
        private var target = 6; private var version = 3; private var independent = false
        private val began = now()
        @Volatile var touched = now()
        private var lastGoodAt = now()
        private var errors = 0
        private var weakReported = false
        private var calm = 0                     // parts since the quality last changed
        private var fixed = all.size < 2         // the qualities don't line up, so there is no changing between them
        private var changed = false
        private var jumpOnChange = false
        private var lastSnapshot: String? = null

        private fun markSignal(weak: Boolean) {
            if (weakReported != weak && !over) {
                weakReported = weak
                onSignal(weak)
            }
        }

        fun wake() = synchronized(lock) { lock.notifyAll() }

        fun take(l: HlsList) = synchronized(lock) {
            lastGoodAt = now()
            target = maxOf(target.takeIf { last >= 0 } ?: 1, l.target); version = maxOf(version, l.version); independent = l.independent
            val end = l.first + l.parts.size - 1
            val restarted = last >= 0 && end < last - 3
            val jumped = jumpOnChange || (last >= 0 && l.first > last + 1)
            jumpOnChange = false
            val news = when {
                last < 0 -> { var s = 0.0; l.parts.takeLastWhile { p -> (s < startSec).also { s += p.seconds } }.also { next = it.first().number } }
                jumped -> { var s = 0.0; l.parts.takeLastWhile { p -> (s < maxOf(target * 2.0, 8.0)).also { s += p.seconds } } }
                restarted -> l.parts
                else -> l.parts.filter { it.number > last }
            }
            if (news.isEmpty()) return@synchronized
            // Parts that came and went between two looks leave a hole the TV must know about.
            val hole = last >= 0 && (restarted || changed || jumped || news[0].number > last + 1)
            changed = false
            last = end
            news.forEachIndexed { i, p -> val h = Held(p, last >= 0 && p.fresh || (i == 0 && hole)); coming += h; runCatching { pool.execute { fetch(h) } } }
        }

        private fun fetch(h: Held) {
            var b: Answer? = null
            for (t in 0..2) { if (over) return; b = try { timed(h.part.url) } catch (e: Exception) { null }; if (b != null) break; runCatching { Thread.sleep(300L * (t + 1)) } }
            synchronized(lock) {
                if (over) return
                // Some channels list parts with nothing in them, which would stop the TV.
                if (b != null && b.bytes.size > (if (b.ending == ".ts") 8 * 188 else 0)) {
                    ready[h.part.url] = b; h.bytes = b.bytes.size; h.ending = b.ending; calm++
                    lastGoodAt = now()
                    if (weakReported && errors == 0) markSignal(false)
                }
                h.done = true
                while (coming.isNotEmpty() && coming.first().done) {
                    val d = coming.removeFirst()
                    if (d.bytes == 0) { gap = true; continue }
                    d.fresh = d.after || gap; gap = false
                    d.number = next++
                    shown += d
                }
                while (shown.size > 6 && (shown.sumOf { it.part.seconds } > windowSec || shown.sumOf { it.bytes.toLong() } > MEMORY)) shown.removeFirst().let { if (it.fresh) breaks++; ready.remove(it.part.url) }
                lock.notifyAll()
            }
        }

        /** The TV starts smoothly when some seconds are already here, but it shouldn't wait long for them. */
        fun await() = synchronized(lock) {
            val maxWait = (goalSec * 650).toLong().coerceIn(4500L, 14_000L)
            while (!over && !failing) {
                val have = shown.sumOf { it.part.seconds }; val waited = now() - began
                if (have >= goalSec || (coming.isEmpty() && have > 0) || (have >= goalSec / 2 && waited > 3000) || (have > 0 && waited > 5000) || waited > maxWait) break
                lock.wait(100)
            }
        }

        /** The quality that suits the connection and user preference now. Falls back to Auto if a pinned tier fails. */
        private fun wish(): Int = synchronized(lock) {
            if (all.size < 2) return level
            val pin = pinnedLevel
            if (pin in all.indices) {
                if (errors >= 3) {
                    // Fail-safe: if a manually pinned quality stalls or breaks, revert to Auto and step down instead of failing.
                    pinnedLevel = -1
                    return if (level > 0) level - 1 else (all.indices.firstOrNull { it != pin } ?: 0)
                }
                return pin
            }
            if (fixed) return level
            if (errors >= 2) return (level - 1).coerceAtLeast(0)
            if (speed == 0L) return level
            val late = coming.sumOf { it.part.seconds } > target * 2.5
            val fits = all.indexOfLast { it.bits * 5 / 4 <= speed }.coerceAtLeast(0)
            when {
                level > 0 && (fits < level || (late && calm >= 2)) -> minOf(fits, level - 1)
                !late && calm >= 4 && level + 1 < all.size && all[level + 1].bits * 2 <= speed -> level + 1
                else -> level
            }
        }

        fun start() = Thread({
            while (!over && now() - touched < 300_000) {
                val pause = if (errors == 0) (target * 500L).coerceIn(1000, 3000) else (1000L + errors * 350L).coerceAtMost(3500L)
                synchronized(lock) { runCatching { lock.wait(pause) } }
                if (over) break
                val wasPinned = pinnedLevel in all.indices
                val to = wish()
                val droppedPin = wasPinned && pinnedLevel < 0
                val manualSwitch = to != level && (pinnedLevel in all.indices || droppedPin)
                try {
                    val l = get(all[to].url, true).let { HlsList.parse(it.bytes.decodeToString(), it.from) }
                    var switched = false
                    if (to != level) synchronized(lock) {
                        val end = l.first + l.parts.size - 1
                        val aligned = l.first <= last + 2 && end in last - 1..last + 4
                        if (l.steady && l.parts.isNotEmpty() && (aligned || errors >= 2 || manualSwitch)) {
                            level = to
                            changed = true
                            jumpOnChange = !aligned
                            calm = 0
                            switched = true
                        } else if (errors == 0) {
                            fixed = true
                        }
                    }
                    if (switched || droppedPin) onQualities(all, level, droppedPin)
                    if (to == level) {
                        take(l)
                        errors = 0
                        markSignal(false)
                    } else if (fixed) {
                        continue
                    } else {
                        errors++
                    }
                } catch (e: Exception) {
                    errors++
                    if (errors >= 3) markSignal(true)
                    if (errors >= 14 && now() - lastGoodAt > 32_000 && !over) {
                        failing = true
                        down()
                        break
                    }
                }
            }
            synchronized(lock) { shown.forEach { ready.remove(it.part.url) }; shown.clear(); coming.clear(); lastSnapshot = null }
        }, "cast-live-list").apply { isDaemon = true }.start()

        fun show(via: (String, String) -> String): String? = synchronized(lock) {
            if (shown.isEmpty()) return lastSnapshot
            val b = StringBuilder("#EXTM3U\n#EXT-X-VERSION:${maxOf(version, 3)}\n")
            if (independent) b.append("#EXT-X-INDEPENDENT-SEGMENTS\n")
            b.append("#EXT-X-TARGETDURATION:$target\n#EXT-X-MEDIA-SEQUENCE:${shown.first().number}\n")
            if (breaks > 0) b.append("#EXT-X-DISCONTINUITY-SEQUENCE:$breaks\n")
            var key: String? = null
            for (h in shown) {
                val p = h.part
                if (h.fresh) b.append("#EXT-X-DISCONTINUITY\n")
                val k = p.key?.let { if ("IV=" in it) it else it + String.format(Locale.US, ",IV=0x%032x", p.number) }
                if (k != key) { b.append(if (k == null) "#EXT-X-KEY:METHOD=NONE" else Server.rewrite(k) { via(it, "") }).append('\n'); key = k }
                p.tags.forEach { b.append(it).append('\n') }
                b.append(via(p.url, h.ending)).append('\n')
            }
            b.toString().also { lastSnapshot = it }
        }
    }

    companion object {
        private const val AT_START = 18.0 // seconds fetched when a channel starts
        private const val GOAL = 14.0     // seconds the TV should find when it asks first
        private const val WINDOW = 75.0
        private const val FIRST = 3_200_000L
        private val MEMORY = minOf(48_000_000L, Runtime.getRuntime().maxMemory() / 5)
        /** The speed of the last channel, so the next one starts with the right quality. */
        @Volatile internal var known = 0L
    }
}
