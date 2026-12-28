// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class LyricLine(val at: Long, val text: String)
/** [synced] lyrics have a time for every line. */
data class Lyrics(val title: String, val artist: String, val lines: List<LyricLine>, val synced: Boolean, val shift: Long = 0)
data class FoundLyrics(val id: Long, val title: String, val artist: String, val album: String, val seconds: Int, val synced: String, val plain: String)

/** Lyrics from LRCLIB, a free public library that needs no key. What the user picks is kept on the phone. */
class LyricsStore(context: Context, private val source: ((String) -> List<FoundLyrics>)? = null) {
    private val dir = File(context.filesDir, "lyrics")
    private fun file(m: Media) = File(dir, java.util.UUID.nameUUIDFromBytes(m.key.toByteArray()).toString() + ".json")

    fun saved(m: Media): Lyrics? {
        runCatching { JSONObject(file(m).readText()) }.getOrNull()?.let { return build(it.optString("title"), it.optString("artist"), it.optString("synced"), it.optString("plain"))?.copy(shift = it.optLong("shift")) }
        // A file next to the song, as many downloaders leave behind.
        val beside = if (m.path.isEmpty()) null else File(m.path.substringBeforeLast('.') + ".lrc").takeIf { it.canRead() && it.length() < 1_000_000 }
        return beside?.let { f -> val t = f.readText(); build(m.title, m.artist, t, t) }
    }

    fun save(m: Media, f: FoundLyrics) { dir.mkdirs(); file(m).writeText(JSONObject().put("title", f.title).put("artist", f.artist).put("synced", f.synced).put("plain", f.plain).toString()) }
    /** Moves the words earlier or later, or back to where they were when [by] is null, for recordings with a longer or shorter start. */
    @Synchronized fun shift(m: Media, l: Lyrics, by: Long?) {
        dir.mkdirs()
        val o = runCatching { JSONObject(file(m).readText()) }.getOrElse { JSONObject().put("title", l.title).put("artist", l.artist).put("plain", "").put("synced", l.lines.joinToString("\n") { x -> "[%02d:%02d.%03d]".format(java.util.Locale.US, x.at / 60000, x.at / 1000 % 60, x.at % 1000) + x.text }) }
        file(m).writeText(o.put("shift", if (by == null) 0 else (o.optLong("shift") + by).coerceIn(-60_000, 60_000)).toString())
    }
    fun remove(m: Media) { file(m).delete() }

    /**
     * Copes with names in either order, extra words, missing artists, accents and small typos: it asks in several ways,
     * widening only while nothing fits, then sorts by how well the name, artist and length match.
     */
    fun search(title: String, artist: String, seconds: Int = 0): List<FoundLyrics> {
        val t = title.trim(); val a = artist.trim()
        if (t.isEmpty() && a.isEmpty()) return emptyList()
        val found = LinkedHashMap<Long, FoundLyrics>()
        val asked = HashSet<String>()
        var trouble: Throwable? = null
        var answered = false
        fun best() = found.values.maxOfOrNull { fit(it, t, a) } ?: 0.0
        fun round(queries: List<String>) {
            val list = queries.filter { it.isNotEmpty() && asked.add(it) }
            if (list.isEmpty()) return
            val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
            try {
                list.map { q -> pool.submit(java.util.concurrent.Callable { runCatching { (source ?: ::ask)(q) } }) }.map { it.get() }
                    .forEach { one -> one.onSuccess { l -> answered = true; l.forEach { found.putIfAbsent(it.id, it) } }.onFailure { trouble = it } }
            } finally { pool.shutdownNow() }
        }
        fun track(x: String, y: String) = if (x.isBlank()) "" else "track_name=${q(x)}" + if (y.isNotBlank()) "&artist_name=${q(y)}" else ""
        fun any(x: String) = if (x.isBlank()) "" else "q=${q(x)}"
        round(listOf(track(t, a), if (a.isEmpty()) "" else track(a, t), any("$t $a")))
        val st = simple(t); val sa = simple(a.split(Regex("(?i),|&| x | feat| ft\\b| and "))[0])
        if (best() < 0.75) round(listOf(track(st, sa), any("$st $sa"), track(st, "")))
        if (best() < 0.75) {
            // A misspelt word finds nothing, so each word is left out in turn. The artist's list helps with short titles.
            val words = "$st $sa".split(' ').filter { it.isNotEmpty() }.distinct()
            val without = if (words.size in 2..8) words.indices.map { n -> any(words.filterIndexed { k, _ -> k != n }.joinToString(" ")) } else listOf(any(words.take(4).joinToString(" ")), any(words.takeLast(4).joinToString(" ")))
            round(without + any(sa))
        }
        if (!answered) throw trouble ?: java.io.IOException()
        return rank(found.values, t, a, seconds)
    }

    private fun q(s: String) = URLEncoder.encode(s.trim(), "UTF-8")

    private fun ask(query: String, again: Boolean = true): List<FoundLyrics> {
        val c = URL("https://lrclib.net/api/search?$query").openConnection() as HttpURLConnection
        c.connectTimeout = 12_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "ZPlayer/1.0")
        try {
            val code = c.responseCode
            if (code == 200) return parse(c.inputStream.use { it.readBytes().decodeToString() })
            if (!again || code in 400..499 && code != 429) error("The lyrics library isn't answering right now. Try again later.")
        } finally { c.disconnect() }
        Thread.sleep(1200)
        return ask(query, false)
    }
    private fun ask(query: String) = ask(query, true)

    companion object {
        fun parse(json: String): List<FoundLyrics> {
            val a = JSONArray(json)
            fun JSONObject.text(k: String) = if (isNull(k)) "" else optString(k)
            return (0 until a.length()).map { a.getJSONObject(it) }.map { FoundLyrics(it.optLong("id"), it.text("trackName"), it.text("artistName"), it.text("albumName"), it.optDouble("duration", 0.0).toInt(), it.text("syncedLyrics"), it.text("plainLyrics")) }
                .filter { it.synced.isNotBlank() || it.plain.isNotBlank() }
        }

        /** Lower case, without accents, brackets, guests or punctuation. */
        fun simple(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("""\p{M}+"""), "").lowercase()
            .replace(Regex("""[\[(].*?[\])]|\b(feat|ft|featuring)\b.*"""), " ").replace(Regex("""['’`]"""), "").replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

        /** 1 is the same text, 0 has nothing in common. */
        fun alike(a: String, b: String): Double {
            val x = simple(a); val y = simple(b)
            if (x.isEmpty() || y.isEmpty()) return 0.0
            if (x == y) return 1.0
            var row = IntArray(y.length + 1) { it }
            for (i in 1..x.length) { val next = IntArray(y.length + 1); next[0] = i; for (j in 1..y.length) next[j] = minOf(next[j - 1] + 1, row[j] + 1, row[j - 1] + if (x[i - 1] == y[j - 1]) 0 else 1); row = next }
            val spelled = 1 - row[y.length].toDouble() / maxOf(x.length, y.length)
            // One name inside the other, such as a title with extra words around it.
            val p = x.split(' ').toSet(); val o = y.split(' ').toSet()
            val shared = p.intersect(o).sumOf { it.length }.toDouble() / minOf(p.sumOf { it.length }, o.sumOf { it.length })
            return maxOf(spelled, shared * 0.85)
        }

        private val VERSION = Regex("""(?i)\b(acoustic|live|remix|mix|cover|karaoke|instrumental|demo|sped up|slowed|nightcore|unplugged|drumless|acapella|a cappella)\b""")

        /** Best match first. Another version of the song (acoustic, live...) is timed differently, so it comes after the normal one unless asked for or its length fits better. */
        fun rank(found: Collection<FoundLyrics>, title: String, artist: String, seconds: Int): List<FoundLyrics> {
            val asked = "$title $artist".lowercase()
            fun other(f: FoundLyrics) = VERSION.findAll(f.title + " " + f.album).any { it.value.lowercase() !in asked }
            return found.map { it to fit(it, title, artist) }.filter { it.second >= 0.4 }
                .sortedByDescending { (f, name) -> name + (if (seconds > 0 && f.seconds > 0) 0.35 * (1 - minOf(1.0, kotlin.math.abs(f.seconds - seconds) / 30.0)) else 0.0) + (if (f.synced.isNotBlank()) 0.12 else 0.0) - if (other(f)) 0.15 else 0.0 }
                .map { it.first }.distinctBy { listOf(simple(it.title), simple(it.artist), it.seconds / 3, it.synced.isBlank()) }.take(40)
        }

        /** How well a result fits what was typed, whichever way round the names are. */
        fun fit(f: FoundLyrics, title: String, artist: String): Double {
            if (artist.isBlank()) return maxOf(alike(f.title, title), alike(f.title + " " + f.artist, title), alike(f.artist + " " + f.title, title))
            if (title.isBlank()) return alike(f.artist, artist)
            return maxOf(alike(f.title, title) * 0.65 + alike(f.artist, artist) * 0.35, alike(f.title, artist) * 0.65 + alike(f.artist, title) * 0.35)
        }

        private val STAMP = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")

        fun build(title: String, artist: String, synced: String, plain: String): Lyrics? {
            val timed = synced.lines().flatMap { l ->
                val text = l.replace(Regex("""\[[^\]]*]|<\d+:[^>]*>"""), "").trim()
                STAMP.findAll(l).map { m -> val f = m.groupValues[3]; LyricLine(m.groupValues[1].toLong() * 60_000 + m.groupValues[2].toLong() * 1000 + if (f.isEmpty()) 0 else (f.padEnd(3, '0')).toLong(), text) }.toList()
            }.sortedBy { it.at }
            if (timed.any { it.text.isNotEmpty() }) return Lyrics(title, artist, timed, true)
            val lines = plain.lines().filterNot { Regex("""^\[\w+:.*]$""").matches(it.trim()) }.map { LyricLine(-1, it.trim()) }
            return if (lines.any { it.text.isNotEmpty() }) Lyrics(title, artist, lines, false) else null
        }

        /** Guesses song and artist from tags or a file name like "Artist_-_Song__Lyrics_(128k).mp3". */
        fun guess(m: Media) = guess(m.title, m.artist)
        fun guess(title: String, artist: String): Pair<String, String> {
            val artist = artist.replace(Regex("""(?i)\s*-\s*topic$|vevo$"""), "").trim().takeIf { !Regex("""(?i)<?unknown.*|various artists|.*\.(com|net|org)\b.*""").matches(it) }.orEmpty()
            var s = title.replace(Regex("""(?i)\.(mp3|m4a|flac|ogg|opus|wav|aac|wma)$"""), "").replace(Regex("""^\s*\d{1,3}\s*[-._)]+\s*(?=\D)"""), "").replace(Regex("""\s*[|｜]\s*"""), " - ").replace(Regex("""[\p{So}\p{Cs}]"""), " ").replace(Regex("""[\[(][^\])]*[\])]"""), " ").replace('_', ' ')
            s = s.replace(Regex("""(?i)\b(official|lyrics?|lyric video|music video|hd video|video|audio|hd|hq|4k|with lyrics|full song|visuali[sz]er|remaster(ed)?( (19|20)\d\d)?|(19|20)\d\d remaster(ed)?)\b"""), " ")
            // Downloaders turn apostrophes into gaps: "Don_t", "Livin__On".
            s = s.replace(Regex("""(?i)\b(\w+n) t\b"""), "$1't").replace(Regex("""(?i)\b(\w{2,}in) {2}(?=\S)"""), "$1' ").replace(Regex("""(?i)\b(I|you|we|they) (m|re|ve|ll)\b"""), "$1'$2")
            s = s.replace(Regex("""\s+"""), " ").replace(Regex("""(\s*-){2,}"""), " - ").trim(' ', '-', ',')
            val dash = s.split(Regex("""\s+-+\s+"""), 2)
            val by = Regex("""(?i)^(.+?)\s+by\s+(.+)$""").find(s)
            return when {
                artist.isNotEmpty() -> (dash.getOrNull(1)?.takeIf { dash[0].equals(artist, true) } ?: s) to artist
                dash.size == 2 -> dash[1].trim() to dash[0].trim()
                by != null -> by.groupValues[1] to by.groupValues[2]
                else -> s to ""
            }
        }
    }
}
