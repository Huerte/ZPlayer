// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class FoundSub(val fileId: Long, val name: String, val language: String, val downloads: Int, val exact: Boolean, val wanted: Wanted? = null,
    /** Milliseconds of video after the last line, when that is known. Negative when the subtitle runs longer than the video. */
    val left: Long? = null,
    /** Split over several discs, for foreign parts only, or translated by a machine. */
    val poor: Boolean = false) {
    /** Both services count from 1, so the sign keeps them apart. */
    val id get() = if (wanted != null) -fileId else fileId

    /** Films end with some minutes of credits. Null when it can't be told. */
    fun fits(length: Long): Boolean? = when {
        left == null || length <= 0 -> null
        left < -5000 || left > maxOf(length / 4, 120_000) -> false
        left <= maxOf(length * 12 / 100, 60_000) -> true
        else -> null
    }
}

/** Searches and downloads from OpenSubtitles.com with the free API key this build carries. */
class OpenSubtitles(private val key: String, private val base: String = "https://api.opensubtitles.com/api/v1") {

    /** [hash] identifies the exact video file, so its subtitles are already in sync. */
    fun search(query: String, languages: List<String>, hash: String?): List<FoundSub> {
        fun ask(vararg p: Pair<String, String>) = parse(JSONObject(call("/subtitles?" + p.sortedBy { it.first }.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v.lowercase(), "UTF-8") })))
        val lang = "languages" to languages.sorted().joinToString(",")
        val exact = if (hash == null) emptyList() else ask(lang, "moviehash" to hash).filter { it.exact }
        return (exact + ask(lang, "query" to query)).distinctBy { it.fileId }
    }

    fun download(s: FoundSub): ByteArray {
        val link = JSONObject(call("/download", JSONObject().put("file_id", s.fileId).put("sub_format", "srt").toString())).getString("link")
        if (!link.startsWith("https://")) throw IOException("Unexpected download address.")
        return (URL(link).openConnection() as HttpURLConnection).run {
            connectTimeout = 20_000; readTimeout = 30_000
            try {
                if (responseCode != 200) throw IOException("The download failed ($responseCode).")
                inputStream.use { readLimited(it) }
            } finally { disconnect() }
        }
    }

    private fun call(path: String, body: String? = null): String {
        val c = URL(base + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000; c.readTimeout = 30_000
            if (key.isEmpty()) throw Unavailable("Online subtitles aren't set up in this build.")
            c.setRequestProperty("Api-Key", key)
            c.setRequestProperty("User-Agent", "ZPlayer v1.0")
            c.setRequestProperty("Accept", "application/json")
            if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toByteArray()) } }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { String(readLimited(it)) }.orEmpty()
            if (code < 400) return text
            val said = runCatching { JSONObject(text).run { optString("message").ifEmpty { optJSONArray("errors")?.optString(0).orEmpty() } } }.getOrDefault("")
            val now = System.currentTimeMillis()
            val until = when (code) {
                406 -> runCatching { java.time.Instant.parse(JSONObject(text).getString("reset_time_utc")).toEpochMilli() }.getOrDefault(0).takeIf { it in now..now + DAY } ?: ((now / DAY + 1) * DAY)
                401, 403 -> now + DAY / 24
                else -> 0
            }
            throw Unavailable(when (code) {
                401, 403 -> "OpenSubtitles didn't accept the app's key."
                406 -> "Today's OpenSubtitles downloads are used up."
                429 -> "Too many requests. Wait a few seconds."
                else -> said.ifEmpty { "OpenSubtitles has a problem ($code)." }
            }, until)
        } finally { c.disconnect() }
    }

    companion object {
        private const val DAY = 86_400_000L

        fun parse(o: JSONObject): List<FoundSub> {
            val data = o.optJSONArray("data") ?: JSONArray()
            return (0 until data.length()).mapNotNull { i ->
                val a = data.getJSONObject(i).optJSONObject("attributes") ?: return@mapNotNull null
                val f = a.optJSONArray("files")?.optJSONObject(0) ?: return@mapNotNull null
                FoundSub(f.optLong("file_id"), a.optString("release").ifEmpty { f.optString("file_name") }.ifEmpty { "Subtitle ${f.optLong("file_id")}" }, a.optString("language"), a.optInt("download_count"), a.optBoolean("moviehash_match"),
                    poor = a.optInt("nb_cd", 1) > 1 || a.optBoolean("foreign_parts_only") || a.optBoolean("ai_translated") || a.optBoolean("machine_translated"))
            }
        }

        /** The OpenSubtitles file hash: the size plus the first and last 64 KB, added as 64-bit numbers. */
        fun hash(f: File): String? {
            val part = 65536
            if (!f.canRead() || f.length() < part * 2) return null
            return RandomAccessFile(f, "r").use { r ->
                var h = f.length()
                val b = ByteArray(part)
                for (at in longArrayOf(0, f.length() - part)) { r.seek(at); r.readFully(b); val l = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asLongBuffer(); while (l.hasRemaining()) h += l.get() }
                "%016x".format(h)
            }
        }

        /** "Some.Movie.2019.1080p.x264.mkv" becomes "Some Movie 2019", which finds more. */
        fun cleanName(name: String): String {
            val s = name.replace(Regex("""\.(\w{2,4})$"""), "").replace(Regex("""\(((19|20)\d\d)\)"""), " $1 ").replace(Regex("""[\[(][^\])]*[\])]"""), " ").replace(Regex("""[._]+"""), " ")
            val cut = Regex("""(?i)\b(480p|576p|720p|1080p|2160p|4k|x26[45]|h26[45]|hevc|web|webrip|web-dl|bluray|brrip|bdrip|dvdrip|hdrip|hdtv|xvid|aac|proper|repack)\b""").find(s)?.range?.first
            return (if (cut != null && cut > 2) s.substring(0, cut) else s).replace(Regex("""\s+"""), " ").trim(' ', '-').ifEmpty { name }
        }
    }
}

internal fun readLimited(s: java.io.InputStream, most: Int = 20_000_000): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(32768)
    while (true) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > most) throw IOException("The file is too large.") }
    return out.toByteArray()
}
