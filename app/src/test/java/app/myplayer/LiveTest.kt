// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import app.myplayer.cast.HlsList
import app.myplayer.cast.LiveRelay
import org.junit.Assert.*
import org.junit.Test
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

class LiveTest {
    private val at = URL("http://tv.example/a/list.m3u8")
    private fun numbers(s: String) = Regex("p(\\d+)\\.ts").findAll(s).map { it.groupValues[1].toInt() }.toList()

    /** A channel that lists only its last three seconds, like the ones that made the TV jump. */
    @Test fun keepsAShortWindowOpen() {
        var first = 100; val broken = 106; val asked = ConcurrentHashMap<String, Int>()
        fun text() = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$first\n" + (first until first + 3).joinToString("") { "#EXTINF:1.0,\np$it.ts\n" }
        val relay = LiveRelay { u -> asked.merge(u, 1, Int::plus); if (u.endsWith(".m3u8")) LiveRelay.Answer(at, text().toByteArray()) else if (u.endsWith("p$broken.ts")) throw java.io.IOException("gone") else { Thread.sleep(50); LiveRelay.Answer(URL(u), ByteArray(1000), "video/mp2t") } }
        val via = { u: String -> "x/$u" }
        assertEquals(listOf(100, 101, 102), numbers(relay.follow(at.toString(), at, text(), via)!!))
        repeat(9) { first++; Thread.sleep(1150) }
        Thread.sleep(1200)
        val l = relay.list(at.toString(), via)!!
        assertEquals("nothing falls out, only the broken part is missing", (100..111).filter { it != broken }, numbers(l))
        assertTrue(l, "#EXT-X-MEDIA-SEQUENCE:100\n" in l && "#EXT-X-DISCONTINUITY\n#EXTINF:1.0,\nx/http://tv.example/a/p107.ts" in l && "HOLD-BACK=12.0" in l)
        assertNotNull(relay.part("http://tv.example/a/p100.ts")); assertEquals("each part is fetched once", 1, asked["http://tv.example/a/p111.ts"])
        relay.close(); assertNull(relay.part("http://tv.example/a/p100.ts"))
    }

    @Test fun locksKeepTheirNumbers() {
        val text = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:7\n#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"\n#EXTINF:4,\np7.ts\n#EXTINF:4,\np8.ts\n#EXTINF:4,\np9.ts\n"
        val relay = LiveRelay { u -> LiveRelay.Answer(URL(u), if (u.endsWith("m3u8")) text.toByteArray() else ByteArray(10)) }
        val l = relay.follow(at.toString(), at, text) { "x/$it" }!!
        assertTrue(l, "URI=\"x/http://tv.example/a/k.bin\",IV=0x00000000000000000000000000000008" in l)
        assertNull("a finished video needs no help", relay.follow("b", at, text + "#EXT-X-ENDLIST\n") { it }); relay.close()
    }

    @Test fun picksWhatTheConnectionCarries() {
        val m = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nlow.m3u8\n#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=1,BANDWIDTH=6000000\nhigh.m3u8\n"
        assertFalse("high.m3u8" in HlsList.within(m, 3_000_000)); assertTrue("low.m3u8" in HlsList.within(m, 100)); assertEquals(m.trim(), HlsList.within(m, 9_000_000).trim())
    }
}
