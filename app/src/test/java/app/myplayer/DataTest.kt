// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import app.myplayer.data.*
import app.myplayer.player.Ratio
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.random.Random

class SubtitlesTest {
    private fun parse(s: String, name: String = "a.srt") = Subtitles.parse(s.toByteArray(), name)

    @Test fun srt() {
        val l = parse("1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>Hello</i>\r\nthere\r\n\r\n2\r\n01:00:00,000 --> 01:00:02,250\r\n{\\an8}Top\r\n")
        assertEquals(listOf(SubLine(1500, 3000, "Hello\nthere", italic = true), SubLine(3_600_000, 3_602_250, "Top", top = true)), l)
    }
    @Test fun srtWithoutBlankLines() = assertEquals(listOf("One", "Two"), parse("1\n00:00:01,0 --> 00:00:02,0\nOne\n2\n00:00:03,0 --> 00:00:04,0\nTwo").map { it.text })
    @Test fun srtBadEntryIsSkipped() = assertEquals(listOf("Good"), parse("1\n00:00:xx,0 --> 00:00:02,0\nBad\n\n2\n00:00:03,000 --> 00:00:04,000\nGood\n").map { it.text })
    @Test fun srtEndBeforeStartIsSkipped() = assertTrue(parse("1\n00:00:05,000 --> 00:00:02,000\nBad\n").isEmpty())
    @Test fun vtt() = assertEquals(listOf(SubLine(1000, 2000, "Hi & bye")), parse("WEBVTT\n\nSTYLE\n::cue{}\n\nid\n00:01.000 --> 00:02.000 align:start\n<v Bob>Hi &amp; bye\n", "a.vtt"))
    @Test fun ass() {
        val l = parse("[Script Info]\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:01.50,0:00:02.00,D,,0,0,0,,{\\i1}One, two\\Nthree\nDialogue: 0,0:00:03.00,0:00:04.00,D,,0,0,0,,{\\p1}m 0 0 l 1 1\n", "a.ass")
        assertEquals(listOf(SubLine(1500, 2000, "One, two\nthree", italic = true)), l)
    }
    @Test fun sami() = assertEquals(listOf(SubLine(1000, 2500, "Hello\nyou")), parse("<SAMI><BODY><SYNC Start=1000><P Class=EN>Hello<br>you<SYNC Start=2500><P>&nbsp;</BODY></SAMI>", "a.smi"))
    @Test fun microDvd() = assertEquals(listOf(SubLine(1000, 2000, "A\nB")), parse("{1}{1}25.000\n{25}{50}A|B\n", "a.sub"))
    @Test fun junkGivesNothing() { assertTrue(Subtitles.parse(Random(1).nextBytes(50_000), "a.srt").isEmpty()); assertTrue(parse("").isEmpty()) }
    @Test fun encodings() {
        assertEquals("é", Subtitles.decode(byteArrayOf(0xE9.toByte())))
        assertEquals("é", Subtitles.decode("é".toByteArray()))
        assertEquals("é", Subtitles.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "é".toByteArray(Charsets.UTF_16LE)))
        assertEquals("Привет", Subtitles.decode("Привет".toByteArray(charset("windows-1251")), "windows-1251"))
    }
    @Test fun overlappingLines() {
        val l = listOf(SubLine(0, 10_000, "long"), SubLine(1000, 2000, "a"), SubLine(3000, 4000, "b"))
        assertEquals(listOf("long", "a"), Subtitles.at(l, 1500, 10_000).map { it.text })
        assertEquals(listOf("long"), Subtitles.at(l, 2000, 10_000).map { it.text })
        assertTrue(Subtitles.at(l, 10_000, 10_000).isEmpty())
        assertTrue(Subtitles.at(emptyList(), 5, 0).isEmpty())
    }
}

class VaultFileTest {
    private val master = ByteArray(32) { it.toByte() }
    private val meta = VaultMeta("Vidéo 1.mp4", "/storage/emulated/0/Movies/Vidéo 1.mp4", 61_000, 5)
    private val data = Random(7).nextBytes(1_000_003)
    private val dir = Files.createTempDirectory("vault").toFile()
    private fun make() = File(dir, "x").also { VaultFile.encrypt(master, ByteArrayInputStream(data), it, meta) }

    @Test fun roundTripAndSeeks() = VaultFile.Reader(make(), master).use { r ->
        assertEquals(meta, r.meta); assertEquals(data.size.toLong(), r.size)
        val rnd = Random(3)
        repeat(300) {
            val at = rnd.nextInt(data.size); val want = rnd.nextInt(1, 70_000); val b = ByteArray(want + 5)
            val n = r.read(at.toLong(), b, 5, want)
            assertTrue(n > 0); assertArrayEquals(data.copyOfRange(at, at + n), b.copyOfRange(5, 5 + n))
        }
        assertEquals(-1, r.read(data.size.toLong(), ByteArray(4), 0, 4))
    }
    @Test fun contentIsNotReadable() { val raw = make().readBytes(); assertFalse(String(raw, Charsets.ISO_8859_1).contains("Movies")); assertFalse(raw.copyOfRange(4096, 4196).contentEquals(data.copyOf(100))) }
    @Test fun wrongKeyIsRefused() { val f = make(); assertThrows(Exception::class.java) { VaultFile.Reader(f, ByteArray(32)) } }
    @Test fun damagedHeaderIsRefused() { val f = make(); val b = f.readBytes(); b[60] = (b[60] + 1).toByte(); f.writeBytes(b); assertThrows(Exception::class.java) { VaultFile.Reader(f, master) } }
    @Test fun failedCopyLeavesNothing() {
        val broken = object : java.io.InputStream() { var n = 0; override fun read() = if (n++ > 5000) throw IOException("gone") else 1 }
        assertThrows(IOException::class.java) { VaultFile.encrypt(master, broken, File(dir, "y"), meta) }
        assertTrue(dir.listFiles()!!.none { it.name.startsWith("y") })
    }
    @Test fun counterCarries() { // seeks still work when the counter overflows a byte
        val big = ByteArray(16 * 300) { it.toByte() }; val f = File(dir, "z"); VaultFile.encrypt(master, ByteArrayInputStream(big), f, meta)
        VaultFile.Reader(f, master).use { r -> val b = ByteArray(16); r.read(16 * 290L, b, 0, 16); assertArrayEquals(big.copyOfRange(16 * 290, 16 * 291), b) }
    }
}

class OrderAndShapeTest {
    @Test fun naturalOrder() = assertEquals(listOf("ep 1", "Ep 2", "ep 010", "ep 11", "Ep 11b"), listOf("Ep 11b", "ep 11", "ep 010", "Ep 2", "ep 1").sortedWith(Library::natural))
    @Test fun ratios() {
        assertEquals(1000 to 563, Ratio.size(0, 1000, 2000, 1920, 1080))
        assertEquals(1000 to 500, Ratio.size(0, 1000, 500, 200, 100))
        assertEquals(3556 to 2000, Ratio.size(1, 1000, 2000, 1920, 1080))
        assertEquals(1000 to 2000, Ratio.size(2, 1000, 2000, 1920, 1080))
        assertEquals(320 to 180, Ratio.size(3, 1000, 2000, 320, 180))
        assertEquals(1000 to 750, Ratio.size(5, 1000, 2000, 320, 180))
        assertEquals(10 to 20, Ratio.size(0, 10, 20, 0, 0))
    }
}
