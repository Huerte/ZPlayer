// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import kotlin.math.exp

/** Guesses which videos are films from their length, name, size, shape and folder. The user's own choice always wins. */
class Movies(private val prefs: Prefs) {
    fun pick(all: List<Media>): List<Media> {
        val yes = prefs.movieYes.lines().toHashSet(); val no = prefs.movieNo.lines().toHashSet()
        // Three or more files that differ only in their numbers are most likely episodes.
        val rows = all.groupingBy { series(it) }.eachCount()
        return all.filter { !it.audio && (it.key in yes || it.key !in no && chance(it, (rows[series(it)] ?: 0) >= 3) >= LIMIT) }
    }
    fun isMovie(m: Media, all: List<Media>) = pick(all.filter { series(it) == series(m) }.ifEmpty { listOf(m) }).any { it.key == m.key }

    fun mark(items: List<Media>, movie: Boolean) {
        val keys = items.map { it.key }.toSet()
        fun change(s: String, add: Boolean) = (s.lines().filter { it.isNotEmpty() && it !in keys } + if (add) keys else emptySet()).joinToString("\n")
        prefs.movieYes = change(prefs.movieYes, movie); prefs.movieNo = change(prefs.movieNo, !movie)
    }

    companion object {
        const val LIMIT = 0.7
        private val RELEASE = Regex("""(?i)(?<![a-z0-9])(2160p|1080p|720p|480p|360p|4k|uhd|blu-?ray|b[rd]-?rip|web-?rip|web-?dl|hd-?rip|dvd-?rip|dvd-?scr|hd-?cam|cam-?rip|hdtc|x26[45]|h\.?26[45]|hevc|xvid|yify|yts|rarbg|psa|extended|unrated|remastered|director'?s cut|dual[ .-]?audio|dubbed|subbed|eng?[ .-]?subs?|proper|repack)(?![a-z0-9])""")
        private val FULL = Regex("""(?i)full[ ._-]*(length[ ._-]*)?(movie|film)|pelikula""")
        private val YEAR = Regex("""(?<!\d)(?<!\d[-_.])(19[2-9]\d|20[0-4]\d)(?!\d|[-_.]\d{1,2}(?!\d))""")
        private val EPISODE = Regex("""(?i)(?<![a-z])s\d{1,2}[ ._-]*e\d{1,3}|(?<![a-z])(episode|ep|season|chapter|lesson|part)[ ._-]*\d+|(?<!\d)\d{1,2}x\d{2}(?!\d)""")
        private val RECORDED = Regex("""(?i)^(vid|video|mov|img|pxl|mvimg|dsc|gopr|gx|dji|inshot|capcut|record(ing)?|rec|trim|lv)[ _-]?\d|(?<!\d)20\d\d[-_.]?\d{2}[-_.]?\d{2}[-_ .]*(at[ ])?\d{2}|screen[ _-]?rec|xrecorder|^fb_|^received_|-wa\d+|zoom_\d|^(?!(19|20)\d\d$)\d+$""")
        private val OTHER = Regex("""(?i)(?<![a-z])(tutorial|lecture|webinar|seminar|meeting|livestream|live stream|gameplay|walkthrough|podcast|concert|compilation|playlist|course|class|how to|vlog|interview|lofi|mixtape|nonstop|karaoke|trailer|teaser|sermon|wedding|birthday|graduation|defense|orientation|workshop|full album|highlights|full game|replay)(?![a-z])""")
        private val CAMERA = Regex("""(?i)/(dcim(/(camera|\d{3}[a-z_]*|videos?))?$|(camera|screen ?-?records?(ing|er)?s?|xrecorder|whatsapp[^/]*|messenger|snapchat|instagram|tiktok|viber[^/]*|bluetooth|zoom)(/|$))""")
        private val LANGUAGE = Regex("""(?i)[\[(](tagalog|english|filipino|hindi|korean|japanese|spanish|chinese|french|thai|indonesian)( dub(bed)?| sub(bed|s)?)?[\])]""")
        private val FILMS = Regex("""(?i)/[^/]*(movie|film|cinema)[^/]*(/|$)""")

        private fun series(m: Media) = m.folder + "/" + m.title.lowercase().replace(Regex("""\d+"""), "#")

        /** From 0 to 1, how likely this is a film. */
        fun chance(m: Media, numbered: Boolean = false): Double = chance(m.title, m.folder, m.duration, m.size, m.width, m.height, numbered)
        fun chance(title: String, folder: String, duration: Long, size: Long, width: Int, height: Int, numbered: Boolean = false): Double {
            val minutes = duration / 60_000.0
            val mb = size / 1_000_000
            var s = when { minutes <= 0 -> if (mb > 500) 1.0 else return 0.0; minutes < 40 -> return 0.0; minutes < 60 -> 0.0; minutes < 72 -> 1.5; minutes <= 215 -> 3.0; minutes <= 270 -> 1.0; else -> -2.0 }
            if (YEAR.containsMatchIn(title)) s += 2
            s += minOf(3.0, RELEASE.findAll(title).count() * 1.5)
            if (FULL.containsMatchIn(title)) s += 3
            if (EPISODE.containsMatchIn(title)) s -= 5
            if (RECORDED.containsMatchIn(title)) s -= 6
            if (OTHER.containsMatchIn(title)) s -= 3
            s += if (title.count(Char::isLetter) >= 3) 0.5 else -2.0
            if (LANGUAGE.containsMatchIn(title)) s += 1
            // "Movies" is where many apps save everything, so it says less than a folder like "MovieBox".
            val films = FILMS.findAll(folder).lastOrNull()?.value?.trim('/')
            if (CAMERA.containsMatchIn(folder)) s -= 4 else if (films != null) s += if (films.equals("Movies", true)) 0.5 else 1.5
            if (numbered && minutes < 75) s -= 3
            s += if (mb >= 250) 1.0 else if (mb < 80) -2.0 else 0.0
            if (width > 0 && height > 0) s += when { height > width -> -4.0; width >= height * 1.8 -> 1.0; width >= height * 1.7 -> 0.5; else -> 0.0 }
            return 1 / (1 + exp(3 - s))
        }
    }
}
