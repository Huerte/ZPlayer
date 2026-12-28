// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** What a search is about, read from the words typed: "Show S02E03" or "Movie 2016". */
class Wanted(query: String) {
    private val mark = Regex("""(?i)\bs(\d{1,2})\s?e(\d{1,3})\b|\b(\d{1,2})x(\d{2,3})\b""").find(query)
    val season = mark?.run { (groupValues[1] + groupValues[3]).toInt() }
    val episode = mark?.run { (groupValues[2] + groupValues[4]).toInt() }
    val full = (if (mark != null) query.substring(0, mark.range.first) else query).trim(' ', '-').ifEmpty { query }
    private val yearAt = Regex("""\b(19|20)\d\d\b""").findAll(full).lastOrNull()?.takeIf { it.range.first > 0 }
    val year = yearAt?.value?.toInt()
    val title = (if (yearAt != null) full.substring(0, yearAt.range.first) else full).trim(' ', '-')

    /** How well a title fits; 0 is no match. */
    fun fits(name: String, other: String, released: Int, part: Int): Int {
        if (season != null && part != season) return 0
        val names = listOf(plain(name), plain(other)).filter { it.isNotEmpty() }
        if (plain(full) in names) return 4
        if (year != null && released != 0 && Math.abs(released - year) > 1) return 0
        val t = plain(title)
        return when {
            t.isEmpty() -> 0
            t in names -> 3
            names.any { it.startsWith("$t ") } -> 2
            names.any { ' ' in it && t.startsWith("$it ") } -> 1
            else -> 0
        }
    }

    /** False only when [text] names other episodes and not this one. */
    fun allows(text: String): Boolean {
        if (episode == null) return true
        val named = MARKS.findAll(text).map { (it.groupValues[1] + it.groupValues[3]).toInt() to (it.groupValues[2] + it.groupValues[4]).toInt() }.toList()
        return named.isEmpty() || (season to episode) in named
    }

    fun names(text: String) = episode != null && MARKS.containsMatchIn(text) && allows(text)

    companion object {
        private val MARKS = Regex("""(?i)(?<![a-z0-9])s(\d{1,2})[ ._-]?e(\d{1,3})(?!\d)|(?<!\d)(\d{1,2})x(\d{2,3})(?!\d)""")
        fun plain(s: String) = s.lowercase(Locale.ROOT).replace("&", " and ").replace(Regex("""['’]"""), "").replace(Regex("""[^\p{L}\p{N}\p{M}]+"""), " ").trim()
        /** Words two file names share, such as "bluray" or the group's name. The more, the likelier the timing fits. */
        fun shared(a: String, b: String) = plain(a).split(' ').toSet().intersect(plain(b).split(' ').toSet()).size
    }
}

/** Searches and downloads from SubSource.net. Takes over when OpenSubtitles.com can't help. */
class SubSource(private val key: String, private val base: String = "https://api.subsource.net/api/v1") {

    fun search(query: String, languages: List<String>, file: String): List<FoundSub> {
        val w = Wanted(query)
        val movies = JSONObject(String(call("/movies/search?searchType=text&q=" + URLEncoder.encode(w.title, "UTF-8")))).optJSONArray("data") ?: JSONArray()
        val best = (0 until movies.length()).map { movies.getJSONObject(it) }.map { m -> m to w.fits(m.text("title"), m.text("alternateTitle"), m.optInt("releaseYear"), m.optInt("season", -1)) }
            .filter { it.second > 0 }.maxWithOrNull(compareBy({ it.second }, { it.first.optInt("subtitleCount") }))?.first ?: return emptyList()
        return languages.take(6).flatMap { l ->
            val name = NAMES[l] ?: return@flatMap emptyList()
            parse(JSONObject(String(call("/subtitles?movieId=${best.getLong("movieId")}&language=$name&limit=100&sort=popular"))), l, w, file)
        }
    }

    private val kept = ConcurrentHashMap<Long, ByteArray>()
    fun download(s: FoundSub): ByteArray = kept[s.fileId] ?: pick(call("/subtitles/${s.fileId}/download"), s.wanted).also { kept[s.fileId] = it }

    private fun call(path: String): ByteArray {
        if (key.isEmpty()) throw Unavailable("Online subtitles aren't set up in this build.")
        val c = URL(base + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000; c.readTimeout = 30_000
            c.setRequestProperty("X-API-Key", key)
            c.setRequestProperty("User-Agent", "ZPlayer v1.0")
            val code = c.responseCode
            if (code >= 400) throw Unavailable(when (code) {
                401, 403 -> "SubSource didn't accept the app's key."
                429 -> "Too many downloads right now. Try again later."
                else -> "SubSource has a problem ($code)."
            })
            return c.inputStream.use { readLimited(it) }
        } finally { c.disconnect() }
    }

    companion object {
        private fun JSONObject.text(name: String) = if (isNull(name)) "" else optString(name)

        fun parse(o: JSONObject, language: String, w: Wanted, file: String): List<FoundSub> {
            val data = o.optJSONArray("data") ?: JSONArray()
            return (0 until data.length()).map { data.getJSONObject(it) }.mapNotNull { s ->
                val r = s.optJSONArray("releaseInfo") ?: JSONArray()
                val releases = (0 until r.length()).map { r.optString(it) }.filter { it.isNotBlank() }
                if (releases.isNotEmpty() && releases.none { w.allows(it) }) return@mapNotNull null
                val name = releases.filter { w.allows(it) }.maxByOrNull { (if (w.names(it)) 100 else 0) + Wanted.shared(it, file) } ?: "Subtitle ${s.optLong("subtitleId")}"
                FoundSub(s.getLong("subtitleId"), name, language, s.optInt("downloads"), false, w)
            }.sortedWith(compareByDescending<FoundSub> { w.names(it.name) }.thenByDescending { Wanted.shared(it.name, file) }.thenByDescending { it.downloads })
        }

        /** Downloads arrive as a zip. A season comes in one zip, so the right episode is taken out of it. */
        fun pick(zip: ByteArray, w: Wanted?): ByteArray {
            val files = ArrayList<Pair<String, ByteArray>>()
            var room = 20_000_000
            ZipInputStream(ByteArrayInputStream(zip)).use { z ->
                while (files.size < 300) {
                    val e = z.nextEntry ?: break
                    val name = e.name.substringAfterLast('/')
                    if (e.isDirectory || name.startsWith(".") || name.substringAfterLast('.').lowercase(Locale.ROOT) !in TYPES) continue
                    files += name to readLimited(z, room).also { room -= it.size }
                }
            }
            val fit = if (w?.episode == null || files.size == 1) files else files.filter { w.names(it.first) }
            return fit.minByOrNull { TYPES.indexOf(it.first.substringAfterLast('.').lowercase(Locale.ROOT)) }?.second
                ?: throw IOException(if (files.isEmpty()) "That download has no subtitle the player can read." else "That download doesn't include this episode. Try another one.")
        }

        private val TYPES = listOf("srt", "ass", "ssa", "vtt")

        /** The names SubSource uses for languages. */
        private val NAMES = ("en english,tl tagalog,es spanish,ja japanese,ko korean,zh-cn chinese_bg_code,zh-tw chinese_traditional,hi hindi,ar arabic,fr french,de german,it italian,pt-pt portuguese,pt-br brazilian_portuguese," +
            "ru russian,id indonesian,ms malay,th thai,vi vietnamese,tr turkish,pl polish,nl dutch,sv swedish,da danish,no norwegian,fi finnish,el greek,he hebrew,hu hungarian,cs czech,sk slovak,ro romanian,bg bulgarian," +
            "hr croatian,sr serbian,sl slovenian,uk ukrainian,fa farsi_persian,ur urdu,bn bengali,ta tamil,te telugu,ml malayalam,si sinhala,et estonian,lv latvian,lt lithuanian,sq albanian,mk macedonian,is icelandic," +
            "ka georgian,hy armenian,kk kazakh,az azerbaijani,mn mongolian,my burmese,km khmer,ne nepali,ca catalan,eu basque,gl galician").split(',').associate { it.substringBefore(' ') to it.substringAfter(' ') }
    }
}

/** The service answered but can't help now: today's limit is reached, it refused the key, or it has a fault. */
class Unavailable(message: String, val until: Long = 0) : IOException(message)

/** [switched] is true when OpenSubtitles couldn't help and SubSource gave the list. */
class SubResults(val list: List<FoundSub>, val switched: Boolean)

/** Asks both services at once and puts what suits the video best on top. */
class OnlineSubtitles(private val first: OpenSubtitles, private val second: SubSource) {

    /** [length] is the video's, in milliseconds, or 0 when unknown. */
    fun search(query: String, languages: List<String>, hash: String?, file: String, length: Long = 0): SubResults {
        val pool = Executors.newFixedThreadPool(5) { r -> Thread(r, "subtitles").apply { isDaemon = true } }
        try {
            val w = Wanted(query)
            val paused = System.currentTimeMillis() < pausedUntil
            val a = if (paused) null else pool.submit(Callable { runCatching { first.search(query, languages, hash) } })
            val b = pool.submit(Callable { runCatching { second.search(query, languages, file) } })
            val one = a?.get()
            val two = b.get()
            val failed = one?.exceptionOrNull()
            if (failed is Unavailable) pause(failed)
            val here = one?.getOrNull().orEmpty().filter { it.exact || w.allows(it.name) }
            val there = check(two.getOrNull().orEmpty(), length, pool)
            if (here.isEmpty() && there.isEmpty()) (failed ?: two.exceptionOrNull())?.let { throw it }
            return SubResults(rank(here + there, file, length, w), (paused || failed != null) && there.isNotEmpty())
        } finally { pool.shutdown() }
    }

    /** Reads the likeliest ones from SubSource to see where they end. OpenSubtitles counts every download, so those are left alone. */
    private fun check(list: List<FoundSub>, length: Long, pool: java.util.concurrent.ExecutorService): List<FoundSub> {
        if (length < 60_000 || list.isEmpty()) return list
        val each = maxOf(2, 8 / list.distinctBy { it.language }.size)
        val some = list.groupBy { it.language }.values.flatMap { l -> (l.take((each + 1) / 2) + l.sortedByDescending { it.downloads }).distinct().take(each) }.take(8)
        val ends = pool.invokeAll(some.map { s -> Callable { s.id to left(second.download(s), length) } }, 7, TimeUnit.SECONDS)
            .mapNotNull { f -> runCatching { f.get() }.getOrNull() }.toMap()
        return list.map { s -> ends[s.id]?.let { s.copy(left = it) } ?: s }
    }

    /** Throws [Unavailable] when OpenSubtitles.com can't give more today. Searching again then uses SubSource. */
    fun download(s: FoundSub): ByteArray = if (s.wanted != null) second.download(s) else try { first.download(s) } catch (e: Unavailable) { pause(e); throw e }

    private fun pause(e: Unavailable) { pausedUntil = maxOf(pausedUntil, if (e.until > 0) e.until else System.currentTimeMillis() + 60_000) }

    companion object {
        @Volatile var pausedUntil = 0L
        private const val POPULAR = 5
        /** Credits and links people add after the last spoken line. */
        private val ADDED = Regex("""(?i)www\.|https?:|\.(com|org|net|tv)\b|subtitle|\bsubs?\b|\bsync|correct|translat|encoded|ripped|uploaded|opensub|subscene|addic7ed""")

        /** How much video is left after the last spoken line. */
        fun left(bytes: ByteArray, length: Long): Long? = if (length <= 0) null else
            runCatching { Subtitles.parse(bytes, "a.srt") }.getOrNull()?.filter { !ADDED.containsMatchIn(it.text) }?.maxOfOrNull { it.end }?.let { length - it }

        /** This very file, then the closest in length, then the most downloaded, then the rest by how alike the file names are. */
        fun rank(all: List<FoundSub>, file: String, length: Long, w: Wanted): List<FoundSub> {
            // The same release has the same timing, whichever service or language it comes from.
            val known = all.filter { it.left != null }.associate { Wanted.plain(it.name) to it.left }
            val list = all.distinctBy { it.id }.map { s -> if (s.left == null) known[Wanted.plain(s.name)]?.let { s.copy(left = it) } ?: s else s }
            val exact = list.filter { it.exact }
            val fits = (list - exact.toSet()).filter { it.fits(length) == true }.sortedWith(compareBy<FoundSub> { it.poor }.thenBy { Math.abs(it.left!!) / 2000 }.thenByDescending { it.downloads })
            val others = (list - exact.toSet() - fits.toSet())
            val (good, bad) = others.partition { !it.poor && it.fits(length) != false }
            // For an episode, its own subtitles go before those of whole seasons.
            val popular = good.sortedWith(compareByDescending<FoundSub> { w.names(it.name) }.thenByDescending { it.downloads }).take(POPULAR)
            val alike = compareByDescending<FoundSub> { w.names(it.name) }.thenByDescending { Wanted.shared(it.name, file) }.thenByDescending { it.downloads }
            return exact + fits + popular + (good - popular.toSet()).sortedWith(alike) + bad.sortedWith(compareBy<FoundSub> { it.fits(length) == false }.then(alike))
        }
    }
}
