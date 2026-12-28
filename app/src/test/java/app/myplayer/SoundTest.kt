// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import app.myplayer.cast.*
import app.myplayer.data.*
import app.myplayer.player.Reverb
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SoundTest {
    /** Runs a short loud click followed by silence through the effect and returns the loudness of each tenth of a second. */
    private fun tail(room: Int, channels: Int = 2, change: (Reverb, Int) -> Unit = { _, _ -> }): List<Double> {
        val r = Reverb().apply { preset = room; configure(AudioFormat(44100, channels, C.ENCODING_PCM_16BIT)); flush() }
        return (0 until 20).map { n ->
            change(r, n)
            val b = ByteBuffer.allocateDirect(4410 * 2 * channels).order(ByteOrder.nativeOrder())
            repeat(4410 * channels) { i -> b.putShort(if (n in 2..4 && i / channels % 100 < 50) 9000 else if (n in 2..4) -9000 else 0) }
            b.flip()
            r.queueInput(b); assertFalse(b.hasRemaining())
            val o = r.output; var e = 0.0; val k = o.remaining() / 2; assertEquals(4410 * channels, k)
            while (o.hasRemaining()) { val v = o.short.toDouble(); e += v * v }
            Math.sqrt(e / k)
        }
    }

    @Test fun reverbRingsOnAndDiesAway() {
        val dry = tail(0); assertEquals(0.0, dry[6], 0.0); assertEquals(9000.0, dry[3], 1.0)
        val small = tail(1); val hall = tail(5)
        assertTrue("$hall", hall[6] > 150 && hall[19] < hall[6]); assertTrue("$small $hall", small[12] < hall[12])
        (1..6).forEach { val t = tail(it); assertTrue("room $it: $t", t[5] > 60 && t[3] in 4000.0..16000.0 && t[19] < t[5]); assertTrue(tail(it, 1)[5] > 60) }
    }
    @Test fun reverbSwitchesOffWithoutLeftovers() { val t = tail(5) { r, n -> if (n == 6) r.preset = 0 }; assertTrue("$t", t[5] > 100 && t[8] == 0.0) }

    @Test fun lyricsKeepTimes() {
        val l = LyricsStore.build("a", "b", "[ar:x]\n[00:12.50]First\n[00:20.5][01:02]Again\n[00:14.123]", "")!!
        assertTrue(l.synced); assertEquals(listOf(12500L to "First", 14123L to "", 20500L to "Again", 62000L to "Again"), l.lines.map { it.at to it.text })
        assertFalse(LyricsStore.build("a", "b", "", "One\n\nTwo")!!.synced); assertNull(LyricsStore.build("a", "b", "", ""))
    }

    @Test fun songsOnly() {
        fun ok(p: String, ms: Long, size: Long = 3_000_000) = Library.isSong(p, ms, size, true)
        assertTrue(ok("/storage/emulated/0/Music/Creep.mp3", 236_000)); assertTrue(ok("/storage/emulated/0/Download/x.flac", 0))
        assertTrue(ok("/storage/emulated/0/Music/Voices Album/a.mp3", 200_000)); assertTrue(ok("/storage/emulated/0/Music/Records Of Life/a.mp3", 200_000))
        assertFalse(ok("/storage/emulated/0/ArduinoDroid/themes/Default.adt", 0, 329)); assertFalse(ok("/storage/emulated/0/Ringtones/linging.mp3", 40_000)); assertFalse(ok("/storage/emulated/0/Music/broken.mp3", 0, 900))
        assertFalse(ok("/storage/emulated/0/Recordings/Call/a.m4a", 90_000)); assertFalse(ok("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes/1/a.opus", 90_000)); assertFalse(ok("/storage/emulated/0/x/a.amr", 90_000))
    }

    @Test fun subtitlesForTheTv() {
        val v = vtt(TvSubs(listOf(SubLine(1000, 2500, "Tom & <Jerry>\n\nrun", true), SubLine(100, 300, "gone"), SubLine(3_600_000, 3_601_000, "top", top = true)), -500, TvStyle(1f, -1, 1f, false, false, false)))
        assertEquals("WEBVTT\n\n00:00:00.500 --> 00:00:02.000\n<i>Tom &amp; &lt;Jerry&gt;\nrun</i>\n\n00:59:59.500 --> 01:00:00.500 line:0\ntop\n\n", v)
    }
    @Test fun castMessages() {
        val m = CastMessage.parse(CastMessage("a", "b", "urn:x", "{\"text\":\"${"é".repeat(300)}\"}").bytes())
        assertEquals("a", m.source); assertEquals("b", m.target); assertEquals("urn:x", m.space); assertTrue(m.body.endsWith("é\"}"))
    }
    @Test fun playlistsGoThroughThePhone() {
        assertEquals("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"<k>\",IV=0x1\n#EXT-X-MAP:URI=\"data:x\"\n<seg.ts?a=1>\n", Server.rewrite("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=0x1\n#EXT-X-MAP:URI=\"data:x\"\nseg.ts?a=1\n") { "<$it>" })
    }
    @Test fun subtitlesInsideFiles() {
        assertEquals(SubLine(5000, 7000, "Hello"), Embedded.line("application/x-subrip", "1\n00:00:00,000 --> 00:00:02,000\nHello".toByteArray(), 5000))
        assertEquals(SubLine(5000, 7340, "One\nTwo, three", false, true), Embedded.line("text/x-ssa", "Dialogue: 0:00:00:00,0:00:02:34,0,0,Default,,0,0,0,,{\\an8}One\\NTwo, three".toByteArray(), 5000))
        assertEquals("Hi", Embedded.line("application/x-quicktime-tx3g", byteArrayOf(0, 2) + "Hi".toByteArray(), 0)!!.text)
        assertEquals(listOf(0L to 2000L), Embedded.tidy(listOf(SubLine(0, 0, "a"), SubLine(2000, 2000, ""))).map { it.start to it.end })
    }
}

class LyricsGuessTest {
    @Test fun readsNames() {
        fun g(t: String, a: String = "") = LyricsStore.guess(t, a)
        assertEquals("Livin' On A Prayer" to "Bon Jovi", g("Bon_Jovi_-_Livin__On_A_Prayer(0)"))
        assertEquals("Journey" to "Don't Stop Believin'", g("Don_t_Stop_Believin__-_Journey(128k)"))
        assertEquals("Ang Huling El Bimbo" to "Eraserheads", g("Eraserheads_-_Ang_Huling_El_Bimbo_-Lyric_Video-(128k)"))
        assertEquals("Umaaraw, Umuulan" to "Rivermaya", g("Umaaraw,_Umuulan_by_Rivermaya__Official_Lyric_Video_(128k)"))
        assertEquals("Creep" to "Radiohead", g("03 - Creep.mp3", "Radiohead - Topic")); assertEquals("99 Luftballons" to "Nena", g("Nena | 99 Luftballons (Remastered 2009)"))
        assertEquals("Solo" to "", g("Solo(128k)", "<unknown>")); assertEquals("Imagine" to "John Lennon", g("John_Lennon_-_Imagine__Lyrics_🎶(128k)"))
    }
    @Test fun comparesNames() {
        assertEquals(1.0, LyricsStore.alike("Beyoncé  Halo!", "beyonce halo"), 0.0); assertTrue(LyricsStore.alike("believin", "beleivin") > 0.7); assertTrue(LyricsStore.alike("creep", "hello world") < 0.4)
        val f = FoundLyrics(1, "Creep", "Radiohead", "", 239, "", "x")
        assertEquals(1.0, LyricsStore.fit(f, "Radiohead", "Creep"), 0.001); assertTrue(LyricsStore.fit(f, "creep radiohead", "") > 0.95)
    }
    @Test fun normalVersionComesFirst() {
        val acoustic = FoundLyrics(1, "Creep (Acoustic) (Creep)", "Radiohead", "Pablo Honey", 259, "", "x"); val normal = FoundLyrics(2, "Creep", "Radiohead", "90s Rock", 236, "", "x")
        fun first(title: String, seconds: Int) = LyricsStore.rank(listOf(acoustic, normal), title, "Radiohead", seconds).first().id
        assertEquals(2L, first("Creep", 0)); assertEquals(2L, first("Creep", 236)); assertEquals(1L, first("Creep acoustic", 0)); assertEquals(1L, first("Creep", 259))
    }
}

class ChannelOrderTest {
    @Test fun symbolsDoNotBreakTheAlphabet() {
        val names = listOf("Zoo", "&TV", "24 Horas", "Mega", "ABC", "+TV", "T News", "Éclair", "Eagle", "(M) One", "Россия", "abc 2", "ABC 10")
        val sorted = names.sortedWith(app.myplayer.ui.NAMES)
        assertEquals(listOf("A", "E", "M", "T", "Z", "#"), sorted.map { app.myplayer.ui.letter(it) }.distinct())
        assertEquals(listOf("ABC", "abc 2", "ABC 10"), sorted.take(3)); assertEquals("ABC", names.sortedWith(app.myplayer.ui.NAMES.reversed()).last())
    }
}

class SongNameTest {
    @Test fun leftoversOfDownloadSitesGo() {
        val t = app.myplayer.data.Media.Companion::tidy
        assertEquals("Bitiw", t("Bitiw(128k)")); assertEquals("Bon Jovi - Livin On A Prayer", t("Bon_Jovi_-_Livin__On_A_Prayer(0)")); assertEquals("Don't Stop Believin - Journey", t("Don_t_Stop_Believin__-_Journey(128k)"))
        assertEquals("John Lennon - Imagine Lyrics", t("John_Lennon_-_Imagine__Lyrics_🎶(128k)")); assertEquals("ひまわり", t("ひまわり(320k)"))
        assertEquals("My Way", t("My Way ")); assertEquals("1999 (Live)", t("1999 (Live)")); assertEquals("Song (1999)", t("Song (1999)")); assertEquals("___", t("___"))
    }
}
