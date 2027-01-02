// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import javax.xml.parsers.SAXParserFactory

/** One scheduled show from an XMLTV guide. Times are UTC epoch milliseconds. */
data class EpgProgram(
    val channelId: String,
    val title: String,
    val desc: String,
    val startMs: Long,
    val endMs: Long,
) {
    fun isLiveAt(nowMs: Long): Boolean = nowMs in startMs until endMs

    fun progressAt(nowMs: Long): Float {
        val len = endMs - startMs
        if (len <= 0L) return 0f
        return ((nowMs - startMs).toFloat() / len.toFloat()).coerceIn(0f, 1f)
    }

    fun remainingMinutesAt(nowMs: Long): Long =
        ((endMs - nowMs).coerceAtLeast(0L) + 59_999L) / 60_000L
}

/** Pure, streaming XMLTV parser and timezone formatter safe for both Android and JVM tests. */
object EpgParser {
    private val URL_TVG_ATTR = Regex("""(?i)\b(?:url-tvg|x-tvg-url)\s*=\s*"([^"]+)"""")
    private val TIME_REGEX = Regex("""^\s*(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?(?:\s*([Zz]|[+-]\d{4}))?""")
    private const val MAX_PROGRAMS_PER_CHANNEL = 120
    private const val PAST_WINDOW_MS = 2 * 3_600_000L
    private const val FUTURE_WINDOW_MS = 48 * 3_600_000L

    /** Extracts XMLTV guide URLs from an M3U `#EXTM3U` header line (supports comma-separated values). */
    fun extractEpgUrls(headerLine: String): List<String> {
        if (!headerLine.trimStart('\uFEFF').startsWith("#EXTM3U", ignoreCase = true)) return emptyList()
        return URL_TVG_ATTR.findAll(headerLine)
            .flatMap { it.groupValues[1].split(',') }
            .map { it.trim() }
            .filter { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            .distinct()
            .toList()
    }

    /** Parses XMLTV timestamps such as `20270102180000 +0800`, `20270102100000 +0000`, `20270102100000 Z`, or `202701021000`. */
    fun parseTime(raw: String): Long? {
        val m = TIME_REGEX.find(raw) ?: return null
        val year = m.groupValues[1].toIntOrNull() ?: return null
        val month = m.groupValues[2].toIntOrNull() ?: return null
        val day = m.groupValues[3].toIntOrNull() ?: return null
        val hour = m.groupValues[4].toIntOrNull() ?: return null
        val minute = m.groupValues[5].toIntOrNull() ?: return null
        val second = m.groupValues[6].toIntOrNull() ?: 0
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        val tzToken = m.groupValues[7].trim()
        val offsetMs = when {
            tzToken.isEmpty() || tzToken.equals("Z", ignoreCase = true) -> 0
            tzToken.length == 5 -> {
                val sign = if (tzToken[0] == '-') -1 else 1
                val oh = tzToken.substring(1, 3).toIntOrNull() ?: return null
                val om = tzToken.substring(3, 5).toIntOrNull() ?: return null
                if (oh > 18 || om > 59) return null
                sign * (oh * 3_600_000 + om * 60_000)
            }
            else -> 0
        }
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month - 1, day, hour, minute, second)
        }
        return cal.timeInMillis - offsetMs
    }

    /** Formats the active timezone badge, e.g. `GMT`, `GMT+8`, or `GMT-5:30`. */
    fun zoneLabel(useGmt: Boolean, tz: TimeZone = TimeZone.getDefault()): String {
        if (useGmt) return "GMT"
        val offsetMs = tz.getOffset(System.currentTimeMillis())
        if (offsetMs == 0) return "GMT"
        val sign = if (offsetMs >= 0) "+" else "-"
        val absMin = Math.abs(offsetMs) / 60_000
        val hours = absMin / 60
        val mins = absMin % 60
        return if (mins == 0) "GMT$sign$hours" else "GMT$sign$hours:${String.format(Locale.US, "%02d", mins)}"
    }

    /** Formats a showtime range in either local phone time or GMT/UTC. */
    fun formatTimeRange(startMs: Long, endMs: Long, useGmt: Boolean, tz: TimeZone = TimeZone.getDefault()): String {
        val zone = if (useGmt) TimeZone.getTimeZone("UTC") else tz
        val fmt = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = zone }
        val startStr = fmt.format(Date(startMs))
        val endStr = fmt.format(Date(endMs))
        return "$startStr - $endStr"
    }

    /** Formats a day label (Today, Tomorrow, or `EEE d MMM`) in local time or GMT. */
    fun dayLabel(timeMs: Long, nowMs: Long, useGmt: Boolean, tz: TimeZone = TimeZone.getDefault()): String {
        val zone = if (useGmt) TimeZone.getTimeZone("UTC") else tz
        val nowCal = Calendar.getInstance(zone).apply { timeInMillis = nowMs }
        val targetCal = Calendar.getInstance(zone).apply { timeInMillis = timeMs }
        val sameYear = nowCal.get(Calendar.YEAR) == targetCal.get(Calendar.YEAR)
        val dayDiff = targetCal.get(Calendar.DAY_OF_YEAR) - nowCal.get(Calendar.DAY_OF_YEAR)
        return when {
            sameYear && dayDiff == 0 -> "Today"
            sameYear && dayDiff == 1 -> "Tomorrow"
            else -> SimpleDateFormat("EEE, MMM d", Locale.US).apply { timeZone = zone }.format(Date(timeMs))
        }
    }

    /**
     * Streams an XMLTV input stream (plain XML or GZIP) with SAX so large guides never exhaust RAM.
     * Keys in the returned map are lowercased `tvg-id`s.
     */
    fun parse(
        input: InputStream,
        wantedIds: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        maxBytes: Long = 60L * 1024 * 1024,
    ): Map<String, List<EpgProgram>> {
        val buffered = BufferedInputStream(input, 32 * 1024)
        buffered.mark(4)
        val b0 = buffered.read()
        val b1 = buffered.read()
        buffered.reset()
        val isGzip = b0 == 0x1F && b1 == 0x8B
        val rawStream: InputStream = if (isGzip) GZIPInputStream(buffered) else buffered
        val limited = LimitedInputStream(rawStream, maxBytes)

        val wantedLower = wantedIds.mapTo(HashSet()) { it.trim().lowercase(Locale.US) }.apply { remove("") }
        val minKeep = nowMs - PAST_WINDOW_MS
        val maxKeep = nowMs + FUTURE_WINDOW_MS
        val result = HashMap<String, MutableList<EpgProgram>>()

        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val parser = factory.newSAXParser()

        val handler = object : DefaultHandler() {
            private var inProgramme = false
            private var curChannelId = ""
            private var curStart = -1L
            private var curEnd = -1L
            private var captureField = 0 // 1=title, 2=desc
            private val textBuf = StringBuilder()
            private var curTitle = ""
            private var curDesc = ""

            override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes?) {
                val tag = qName?.lowercase(Locale.US) ?: return
                when (tag) {
                    "programme" -> {
                        val chRaw = attrs?.getValue("channel").orEmpty().trim()
                        val chKey = chRaw.lowercase(Locale.US)
                        val start = attrs?.getValue("start")?.let(::parseTime) ?: -1L
                        val stop = attrs?.getValue("stop")?.let(::parseTime) ?: -1L
                        val keepChannel = chKey.isNotEmpty() && (wantedLower.isEmpty() || chKey in wantedLower)
                        val keepTime = start > 0L && stop > start && stop >= minKeep && start <= maxKeep
                        if (keepChannel && keepTime) {
                            inProgramme = true
                            curChannelId = chKey
                            curStart = start
                            curEnd = stop
                            curTitle = ""
                            curDesc = ""
                        } else {
                            inProgramme = false
                        }
                    }
                    "title" -> if (inProgramme && curTitle.isEmpty()) {
                        captureField = 1
                        textBuf.setLength(0)
                    }
                    "desc" -> if (inProgramme && curDesc.isEmpty()) {
                        captureField = 2
                        textBuf.setLength(0)
                    }
                }
            }

            override fun characters(ch: CharArray?, start: Int, length: Int) {
                if (captureField != 0 && ch != null && textBuf.length < 400) {
                    textBuf.append(ch, start, minOf(length, 400 - textBuf.length))
                }
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val tag = qName?.lowercase(Locale.US) ?: return
                when (tag) {
                    "title" -> if (captureField == 1) {
                        curTitle = textBuf.toString().trim()
                        captureField = 0
                    }
                    "desc" -> if (captureField == 2) {
                        curDesc = textBuf.toString().trim()
                        captureField = 0
                    }
                    "programme" -> {
                        if (inProgramme && curTitle.isNotEmpty()) {
                            val list = result.getOrPut(curChannelId) { ArrayList() }
                            if (list.size < MAX_PROGRAMS_PER_CHANNEL) {
                                list.add(EpgProgram(curChannelId, curTitle, curDesc, curStart, curEnd))
                            }
                        }
                        inProgramme = false
                        captureField = 0
                    }
                }
            }
        }

        // Ignore trailing corruption errors so valid earlier programmes are still preserved.
        runCatching { parser.parse(limited, handler) }
        return result.mapValues { (_, list) -> list.sortedBy { it.startMs } }
    }

    private class LimitedInputStream(private val base: InputStream, private val limit: Long) : InputStream() {
        private var readSoFar = 0L
        override fun read(): Int {
            if (readSoFar >= limit) return -1
            val b = base.read()
            if (b >= 0) readSoFar++
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (readSoFar >= limit) return -1
            val allowed = minOf(len.toLong(), limit - readSoFar).toInt()
            val n = base.read(b, off, allowed)
            if (n > 0) readSoFar += n
            return n
        }
        override fun close() = base.close()
    }
}

/** Lazy, cached XMLTV TV Guide store. Fetches only when opened or refreshed so launch stays instant. */
class EpgStore(
    private val context: Context,
    private val prefs: Prefs,
    private val channels: Channels,
    private val scope: CoroutineScope,
) {
    private val cacheFile = File(context.filesDir, "epg_cache.json")
    @Volatile private var data: Map<String, List<EpgProgram>> = emptyMap()
    private var loadJob: Job? = null
    private var cacheLoaded = false

    var version by mutableLongStateOf(0L); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null)
    var lastUpdatedMs by mutableLongStateOf(0L); private set

    fun configuredUrls(): List<String> {
        val custom = prefs.epgUrl.trim()
            .takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        return (listOfNotNull(custom) + channels.epgUrls).distinct()
    }

    fun hasSources(): Boolean = configuredUrls().isNotEmpty()

    /** Ensures cached data is read and refreshes if stale (older than 6 hours). */
    fun ensureLoaded(force: Boolean = false) {
        if (loading) return
        val now = System.currentTimeMillis()
        val stale = lastUpdatedMs == 0L || now - lastUpdatedMs > 6 * 3_600_000L
        if (!force && cacheLoaded && !stale && data.isNotEmpty()) return
        if (!force && cacheLoaded && configuredUrls().isEmpty()) return

        loadJob?.cancel()
        loadJob = scope.launch {
            if (!cacheLoaded) {
                cacheLoaded = true
                val cached = withContext(Dispatchers.IO) { readCache() }
                if (cached.isNotEmpty()) {
                    data = cached
                    lastUpdatedMs = cacheFile.lastModified()
                    version++
                }
            }
            val urls = configuredUrls()
            if (urls.isEmpty()) {
                if (force) error = "No TV guide link found. Add an XMLTV (.xml or .xml.gz) link below."
                return@launch
            }
            val freshEnough = !force && lastUpdatedMs > 0L && System.currentTimeMillis() - lastUpdatedMs < 6 * 3_600_000L && data.isNotEmpty()
            if (freshEnough) return@launch

            loading = true
            error = null
            try {
                val wantedIds = channels.all.value.orEmpty()
                    .map { it.tvgId }
                    .filter { it.isNotBlank() }
                    .toSet()
                val fetched = withContext(Dispatchers.IO) {
                    val merged = HashMap<String, MutableList<EpgProgram>>()
                    var anySuccess = false
                    var lastErr: String? = null
                    for (url in urls.take(4)) {
                        runCatching {
                            fetchOne(url, wantedIds)
                        }.onSuccess { map ->
                            anySuccess = true
                            map.forEach { (k, v) -> merged.getOrPut(k) { ArrayList() }.addAll(v) }
                        }.onFailure { e ->
                            lastErr = e.message ?: "Couldn't download TV guide."
                        }
                    }
                    if (!anySuccess && merged.isEmpty()) {
                        error(lastErr ?: "Couldn't download TV guide.")
                    }
                    merged.mapValues { (_, list) ->
                        list.distinctBy { "${it.startMs}_${it.endMs}_${it.title}" }.sortedBy { it.startMs }
                    }.also { writeCache(it) }
                }
                data = fetched
                lastUpdatedMs = System.currentTimeMillis()
                version++
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                error = e.message ?: "Couldn't load the TV guide."
            } finally {
                loading = false
            }
        }
    }

    /** Returns current and upcoming programs for [channel], or empty when unavailable. */
    fun programsFor(channel: Channel?, nowMs: Long = System.currentTimeMillis()): List<EpgProgram> {
        if (channel == null) return emptyList()
        val key = channel.tvgId.trim().lowercase(Locale.US)
        if (key.isEmpty()) return emptyList()
        return data[key].orEmpty().filter { it.endMs > nowMs }
    }

    private fun fetchOne(address: String, wantedIds: Set<String>): Map<String, List<EpgProgram>> {
        var currentUrl = address
        var hops = 0
        while (true) {
            val conn = URL(currentUrl).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 12_000
                conn.readTimeout = 25_000
                conn.setRequestProperty("User-Agent", "ZPlayer/1.0")
                val code = conn.responseCode
                if (code in 301..308 && code != 304) {
                    val next = conn.getHeaderField("Location")?.takeIf { it.isNotBlank() }
                        ?: throw java.io.IOException("Redirected to empty link")
                    if (++hops > 5) throw java.io.IOException("Too many redirects")
                    currentUrl = URL(URL(currentUrl), next).toString()
                    continue
                }
                if (code != 200) throw java.io.IOException("Guide server returned HTTP $code")
                return conn.inputStream.use { EpgParser.parse(it, wantedIds) }
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun readCache(): Map<String, List<EpgProgram>> = runCatching {
        if (!cacheFile.exists() || cacheFile.length() > 25_000_000L) return emptyMap()
        val now = System.currentTimeMillis()
        val root = JSONObject(cacheFile.readText())
        val out = HashMap<String, List<EpgProgram>>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val arr = root.optJSONArray(k) ?: continue
            val list = ArrayList<EpgProgram>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val end = o.optLong("e")
                if (end <= now) continue
                list.add(EpgProgram(k, o.optString("t"), o.optString("d"), o.optLong("s"), end))
            }
            if (list.isNotEmpty()) out[k] = list.sortedBy { it.startMs }
        }
        out
    }.getOrDefault(emptyMap())

    private fun writeCache(map: Map<String, List<EpgProgram>>) {
        runCatching {
            val root = JSONObject()
            map.forEach { (k, list) ->
                val arr = JSONArray()
                list.forEach { p ->
                    arr.put(JSONObject().put("t", p.title).put("d", p.desc).put("s", p.startMs).put("e", p.endMs))
                }
                root.put(k, arr)
            }
            val tmp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(cacheFile)) tmp.delete()
        }
    }
}

