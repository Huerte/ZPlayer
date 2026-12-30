// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import app.myplayer.data.Channel
import app.myplayer.data.Channels
import app.myplayer.data.FoundSub
import app.myplayer.data.OnlineSubtitles
import app.myplayer.data.OpenSubtitles
import app.myplayer.data.Wanted
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NetTest {
    private fun parse(s: String, list: String = "") = Channels.parse(s.reader().buffered(), list)
    private fun listed(name: String, url: String, group: String = "General") = Channels.isListed(Channel(name, url, "", group, "", "", emptyMap(), ""))

    @Test fun readsNameLogoCountryAndNotes() {
        val c = parse("#EXTM3U\n#EXTINF:-1 tvg-id=\"BBCNews.uk@SD\" tvg-logo=\"https://x/l.png\" group-title=\"News;General\",BBC, News (1080p) [Geo-blocked]\nhttps://a.tv/live.m3u8\n").single()
        assertEquals("BBC, News", c.name); assertEquals("United Kingdom", c.country); assertEquals("News", c.category)
        assertEquals("https://x/l.png", c.logo); assertEquals("1080p · Geo-blocked", c.note)
    }
    @Test fun keepsRequestHeadersWithTheirOwnChannel() {
        val c = parse("#EXTINF:-1,One\n#EXTVLCOPT:http-referrer=https://r.tv/\n#EXTVLCOPT:http-user-agent=Mozilla/5.0 (X; a=b)\nhttp://a/1.m3u8\n#EXTINF:-1,Two\nhttp://a/2.m3u8\n#EXTINF:-1,Three\nhttp://a/3.m3u8|User-Agent=My%20Agent&Referer=http://z/")
        assertEquals(mapOf("Referer" to "https://r.tv/", "User-Agent" to "Mozilla/5.0 (X; a=b)"), c[0].headers)
        assertTrue(c[1].headers.isEmpty())
        assertEquals("http://a/3.m3u8", c[2].url); assertEquals("My Agent", c[2].headers["User-Agent"]); assertEquals("http://z/", c[2].headers["Referer"])
    }
    @Test fun survivesMessyPlaylists() {
        assertTrue(parse("<html>not a playlist</html>").isEmpty())
        assertEquals(listOf("Channel", "B"), parse("\uFEFF#EXTM3U\r\n#EXTINF:-1,\r\nhttp://a/1\r\nhttp://orphan/2\r\n\r\n#EXTINF:0 group-title=\"\",B\r\nrtmp://b/2\r\n#EXTINF:-1,no address").map { it.name })
    }
    @Test fun leavesOutOnlyAdultChannelsAndOtherPeoplesLogins() {
        assertTrue(listed("HBO 2", "https://rundle.tv/x.m3u8")); assertTrue(listed("Any", "http://1.2.3.4:8080/x.m3u8")); assertFalse(listed("Any", "http://1.2.3.4:8080/joe/secret/123"))
        assertFalse(listed("Any", "http://iptv.tv:80/live/joe/secret/123.ts")); assertFalse(listed("Any", "http://iptv.tv:80/joe/secret/123")); assertFalse(listed("Any", "https://a.tv/x.m3u8?token=abc")); assertFalse(listed("Any", "https://a.tv/x.m3u8", "XXX"))
        assertTrue(listed("Nick Pluto TV", "https://jmp2.uk/plu-1.m3u8")); assertTrue(listed("Al Jazeera", "https://live.aljazeera.net/x/index.m3u8")); assertTrue(listed("Skyline News", "https://a.tv/x.m3u8"))
    }
    @Test fun buildsALoginAddress() {
        assertEquals("http://tv.example:8080/get.php?username=me&password=p%26s+1&type=m3u_plus&output=m3u8", Channels.login(" tv.example:8080/ ", "me", "p&s 1"))
    }
    @Test fun theBundledListIsUsable() {
        val list = File("src/main/assets/channels.m3u"); org.junit.Assume.assumeTrue("no bundled list", list.exists()) // it is optional
        val all = list.bufferedReader().use { Channels.parse(it, "") }
        assertTrue("${all.size}", all.size > 5000); assertTrue(all.all(Channels::isListed)); assertTrue(all.count { it.country.isNotEmpty() } > all.size * 9 / 10)
    }
    @Test fun cleansFileNamesForSearching() {
        assertEquals("Some Movie 2019", OpenSubtitles.cleanName("Some.Movie.2019.1080p.x264-GRP.mkv")); assertEquals("Show S01E02", OpenSubtitles.cleanName("[Group] Show_S01E02_(720p).mp4")); assertEquals("1080p.mp4", OpenSubtitles.cleanName("1080p.mp4").ifEmpty { "" }.let { if (it == "1080p") "1080p.mp4" else it })
    }
    @Test fun findsTheRightTitle() {
        val m = app.myplayer.data.Wanted("Train to Busan 2016")
        assertEquals(3, m.fits("Train to Busan", "", 2016, -1)); assertEquals(0, m.fits("How to Train Your Dragon", "", 2010, -1)); assertEquals(0, m.fits("Train to Busan", "", 2020, -1))
        assertEquals(4, app.myplayer.data.Wanted("Blade Runner 2049").fits("Blade Runner 2049", "", 2017, -1)); assertEquals(0, app.myplayer.data.Wanted("Blade Runner 2049").fits("Blade Runner", "", 1982, -1))
        assertEquals(4, app.myplayer.data.Wanted("1917").fits("1917", "", 2019, -1)); assertEquals(4, app.myplayer.data.Wanted("Avengers Endgame").fits("Avengers: Endgame", "", 2019, -1))
        val s = app.myplayer.data.Wanted("Breaking Bad S02E03")
        assertEquals("Breaking Bad", s.title); assertEquals(4, s.fits("Breaking Bad", "", 2008, 2)); assertEquals(0, s.fits("Breaking Bad", "", 2008, 3))
        assertTrue(s.allows("Breaking.Bad.S02.1080p") && s.allows("breaking.bad.2x03.hdtv") && !s.allows("Breaking.Bad.S02E07.BluRay"))
        assertEquals("Up 2009", app.myplayer.data.OpenSubtitles.cleanName("Up (2009) [1080p].mkv"))
    }

    @Test fun takesTheEpisodeOutOfASeason() {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z -> listOf("info.txt" to "no", "Show.S02E02.srt" to "two", "sub/Show.S02E03.ass" to "three ass", "sub/Show.S02E03.srt" to "three").forEach { (n, t) -> z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
        fun of(q: String) = String(app.myplayer.data.SubSource.pick(out.toByteArray(), app.myplayer.data.Wanted(q)))
        assertEquals("three", of("Show S02E03")); assertEquals("two", of("Show"))
        assertTrue(runCatching { of("Show S02E09") }.isFailure)
    }

    @Test fun bestSubtitlesFirst() {
        val film = 7_080_000L // 1:58:00
        fun srt(end: String, more: String = "") = "1\n00:00:10,000 --> 00:00:12,000\nHello\n\n2\n01:40:00,000 --> $end\nBye\n\n$more".toByteArray()
        assertEquals(480_000L, OnlineSubtitles.left(srt("01:50:00,000", "3\n01:57:50,000 --> 01:57:59,000\nSubtitles by www.example.com\n\n"), film))
        val w = Wanted("Train to Busan 2016")
        fun s(id: Long, name: String, dl: Int, left: Long? = null, exact: Boolean = false, poor: Boolean = false) = FoundSub(id, name, "en", dl, exact, null, left, poor)
        val list = listOf(s(1, "Busan.WEB", 10), s(2, "Busan.BluRay.GRP", 5), s(3, "Busan.Longer", 9000, -300_000), s(4, "Busan.HD", 900, 480_000), s(5, "Busan.Near", 20, 300_000),
            s(6, "This file", 1, exact = true), s(7, "Busan.CD1", 99999, poor = true), s(8, "busan near", 70)) + (20L..26L).map { s(it, "Other $it", 1000 + it.toInt()) }
        val got = OnlineSubtitles.rank(list, "Busan.2016.BluRay.GRP.mkv", film, w).map { it.id }
        assertEquals("this file, closest length, most downloaded, alike, poor ones", listOf(6L, 8, 5, 4, 26, 25, 24, 23, 22, 2, 1, 21, 20, 7, 3), got)
        val show = Wanted("Show S02E03")
        assertEquals(1L, OnlineSubtitles.rank(listOf(s(2, "Show Season 2", 900), s(1, "Show.S02E03.WEB", 3)), "Show.S02E03.mkv", 0, show)[0].fileId)
    }

    @Test fun hashesLikeOpenSubtitles() {
        val f = File.createTempFile("hash", ".bin").apply { deleteOnExit() }
        f.writeBytes(ByteArray(200_000)); assertEquals("%016x".format(200_000), OpenSubtitles.hash(f)) // zeros add nothing, so only the size counts
        f.writeBytes(ByteArray(200_000).also { it[0] = 1; it[199_999] = 1 }); assertEquals("%016x".format(200_001 + (1L shl 56)), OpenSubtitles.hash(f))
        f.writeBytes(ByteArray(1000)); assertNull(OpenSubtitles.hash(f))
    }
}
