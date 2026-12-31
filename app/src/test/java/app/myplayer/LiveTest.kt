// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import app.myplayer.cast.HlsList
import app.myplayer.cast.LiveRelay
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

class LiveTest {
    private val at = URL("http://tv.example/a/list.m3u8")
    private val via = { u: String, ending: String -> "x/$u$ending" }
    private fun numbers(s: String) = Regex("p(\\d+)\\.ts").findAll(s).map { it.groupValues[1].toInt() }.toList()
    private fun part(size: Int = 2000) = ByteArray(size).also { it[0] = 0x47 }
    private fun until(what: String, ms: Long = 9000, f: () -> Boolean) { val end = System.nanoTime() + ms * 1_000_000; while (!f()) { if (System.nanoTime() > end) fail(what); Thread.sleep(40) } }

    @Before fun forget() { LiveRelay.known = 0 }

    /** A channel that lists only its last three seconds, like the ones that made the TV jump. */
    @Test fun keepsAShortWindowOpen() {
        var first = 100; val broken = 106; val asked = ConcurrentHashMap<String, Int>()
        fun text() = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$first\n" + (first until first + 3).joinToString("") { "#EXTINF:1.0,\np$it.ts\n" }
        val relay = LiveRelay(at.toString(), { u, _ -> asked.merge(u, 1, Int::plus); if (u.endsWith(".m3u8")) LiveRelay.Answer(at, text().toByteArray()) else if (u.endsWith("p$broken.ts")) throw IOException("gone") else { Thread.sleep(50); LiveRelay.Answer(URL(u), part(), "video/mp2t") } })
        assertEquals(listOf(100, 101, 102), numbers(relay.list(at.toString(), via)!!))
        repeat(9) { first++; Thread.sleep(1150) }
        Thread.sleep(1200)
        val l = relay.list(at.toString(), via)!!
        assertEquals("nothing falls out, only the broken part is missing", (100..111).filter { it != broken }, numbers(l))
        assertTrue(l, "#EXT-X-MEDIA-SEQUENCE:100\n" in l && "#EXT-X-DISCONTINUITY\n#EXTINF:1.0,\nx/http://tv.example/a/p107.ts.ts" in l)
        assertNotNull(relay.part("http://tv.example/a/p100.ts")); assertEquals("each part is fetched once", 1, asked["http://tv.example/a/p111.ts"])
        relay.close(); assertNull(relay.part("http://tv.example/a/p100.ts"))
    }

    @Test fun vttUsesPercentagePosition() {
        fun v(p: Float) = app.myplayer.cast.vtt(app.myplayer.cast.TvSubs(listOf(app.myplayer.data.SubLine(1000, 3000, "Hello")), 0, app.myplayer.cast.TvStyle(1f, -1, 1f, false, false, false, position = p)))
        assertTrue(v(0.5f), "line:44%" in v(0.5f)); assertEquals("tiny moves need no new text", v(0.5f), v(0.505f)); assertFalse("line" in v(0.04f))
    }

    @Test fun locksKeepTheirNumbers() {
        val text = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:7\n#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"\n#EXTINF:4,\np7.ts\n#EXTINF:4,\np8.ts\n#EXTINF:4,\np9.ts\n"
        val relay = LiveRelay(at.toString(), { u, _ -> LiveRelay.Answer(URL(u), if (u.endsWith("m3u8")) text.toByteArray() else ByteArray(10)) })
        val l = relay.list(at.toString(), via)!!
        assertTrue(l, "URI=\"x/http://tv.example/a/k.bin\",IV=0x00000000000000000000000000000008" in l); relay.close()
        val done = LiveRelay(at.toString(), { u, _ -> LiveRelay.Answer(URL(u), (text + "#EXT-X-ENDLIST\n").toByteArray()) })
        assertNull("a finished video needs no help", done.list(at.toString(), via)); done.close()
    }

    /** The TV sees one quality. The phone changes what is in it when the connection gets faster or slower. */
    @Test fun qualityFollowsTheConnection() {
        val from = System.nanoTime(); fun newest() = 10 + ((System.nanoTime() - from) / 1_000_000_000).toInt()
        val size = mapOf("low" to 60_000, "mid" to 200_000, "high" to 600_000); var delay = 5L; val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,CODECS=\"avc1.4d401f,mp4a.40.2\"\nhigh.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=500000,RESOLUTION=640x360,CODECS=\"avc1.4d401f,mp4a.40.2\"\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,CODECS=\"avc1.4d401f,mp4a.40.2\",CLOSED-CAPTIONS=NONE\nmid.m3u8\n"
        val relay = LiveRelay(at.toString(), { u, list -> val n = u.substringAfterLast('/')
            if (n == "list.m3u8") LiveRelay.Answer(at, master.toByteArray())
            else if (list) LiveRelay.Answer(URL(u), ("#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:${newest() - 3}\n" + (newest() - 3..newest()).joinToString("") { "#EXTINF:1.0,\n${n.substringBefore('.')}-p$it.ts\n" }).toByteArray())
            else { asked += n; Thread.sleep(delay); LiveRelay.Answer(URL(u), part(size.getValue(n.substringBefore('-')))) } })
        val m = relay.list(at.toString(), via)!!
        assertTrue(m, "RESOLUTION=1280x720" in m && "1920" !in m && "640" !in m && "CLOSED" !in m)
        val media = "http://tv.example/a/mid.m3u8"
        until("better when fast") { "high-p" in relay.list(media, via)!! }
        delay = 5000 // even four side by side are too slow for the best one
        until("smaller when slow", 25_000) { asked.last().startsWith("low") || asked.last().startsWith("mid") }
        val l = relay.list(media, via)!!; val all = numbers(l)
        assertEquals("no part is missing or doubled", (all.first()..all.last()).toList(), all); assertTrue(l, Regex("DISCONTINUITY\n#EXTINF:1.0,\nx/http://tv.example/a/high").containsMatchIn(l)); relay.close()
    }

    @Test fun deadChannelsAreNoticed() {
        val said = java.util.concurrent.atomic.AtomicInteger(); val from = System.nanoTime()
        val relay = LiveRelay(at.toString(), { _, _ -> throw IOException("404") }, { said.incrementAndGet() })
        until("dead") { said.get() == 1 }; assertNull(relay.list(at.toString(), via)); assertTrue((System.nanoTime() - from) / 1e9 < 5); relay.close()
        val plain = LiveRelay(at.toString(), { _, _ -> throw LiveRelay.NotAList() }, { said.incrementAndGet() })
        assertNull(plain.list(at.toString(), via)); assertEquals("a stream that isn't a playlist isn't dead", 1, said.get()); plain.close()
    }

    /** One broken quality doesn't take the channel down. */
    @Test fun brokenQualityIsSkipped() {
        val relay = LiveRelay(at.toString(), { u, list -> if (u.endsWith("list.m3u8")) LiveRelay.Answer(at, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2000000\nbad.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=900000\ngood.m3u8\n".toByteArray()) else if ("bad" in u) throw IOException("404") else LiveRelay.Answer(URL(u), if (list) "#EXTM3U\n#EXT-X-TARGETDURATION:9\n#EXTINF:9,\np1.ts\n".toByteArray() else part()) })
        assertTrue("good.m3u8" in relay.list(at.toString(), via)!!); relay.close()
    }

    @Test fun onlyUsefulQualities() {
        val m = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"\nsound.m3u8\n#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=1,BANDWIDTH=6000000,RESOLUTION=1920x1080,AUDIO=\"a\"\nhigh.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=20000000,RESOLUTION=3840x2160\nhuge.m3u8\n"
        assertEquals(listOf("low", "high"), HlsList.qualities(m, at).map { it.url.substringAfterLast('/').substringBefore('.') }); assertFalse("AUDIO" in HlsList.qualities(m, at)[1].tag)
        val one = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=12500000,RESOLUTION=2560x1440\nonly.m3u8\n"; assertEquals(1, HlsList.qualities(one, at).size)
    }

    /** Temporary low-signal drops that skip several segments must downgrade quality instead of killing the cast. */
    @Test fun lowSignalRecoversAcrossSequenceGap() {
        var seq = 100
        var stallHigh = false
        val killed = java.util.concurrent.atomic.AtomicInteger()
        val signals = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,CODECS=\"avc1.4d401f,mp4a.40.2\"\nhigh.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=600000,RESOLUTION=640x360,CODECS=\"avc1.4d401f,mp4a.40.2\"\nlow.m3u8\n"
        val relay = LiveRelay(
            at.toString(),
            { u, list ->
                val n = u.substringAfterLast('/')
                when {
                    n == "list.m3u8" -> LiveRelay.Answer(at, master.toByteArray())
                    list && n == "high.m3u8" && stallHigh -> {
                        seq += 3 // live broadcast moves ahead by >3 segments while high bitrate fails
                        throw IOException("timeout")
                    }
                    list -> {
                        val tag = n.substringBefore('.')
                        val body = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$seq\n" +
                            (seq until seq + 3).joinToString("") { "#EXTINF:1.0,\n$tag-p$it.ts\n" }
                        LiveRelay.Answer(URL(u), body.toByteArray())
                    }
                    else -> LiveRelay.Answer(URL(u), part(40_000))
                }
            },
            { killed.incrementAndGet() },
            { weak -> signals += weak },
        )
        val initialMaster = relay.list(at.toString(), via)!!
        assertTrue(initialMaster, "high.m3u8" in initialMaster)
        val mediaUrl = "http://tv.example/a/high.m3u8"
        assertTrue("high-p" in relay.list(mediaUrl, via)!!)
        stallHigh = true
        until("downgrades to low across sequence jump without dying", 15_000) {
            val pl = relay.list(mediaUrl, via)
            pl != null && "low-p" in pl
        }
        assertEquals("cast stream was never killed", 0, killed.get())
        assertTrue("discontinuity marks the recovery", "#EXT-X-DISCONTINUITY" in relay.list(mediaUrl, via)!!)
        relay.close()
    }

    @Test fun customLiveBufferControlsStartWindow() {
        val list = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:1\n" +
            (1..25).joinToString("") { "#EXTINF:2.0,\np$it.ts\n" }
        val fast = LiveRelay(at.toString(), { u, _ -> if (u.endsWith(".m3u8")) LiveRelay.Answer(at, list.toByteArray()) else LiveRelay.Answer(URL(u), part()) }, bufferSeconds = 5.0)
        val fastNums = numbers(fast.list(at.toString(), via)!!)
        fast.close()

        val stable = LiveRelay(at.toString(), { u, _ -> if (u.endsWith(".m3u8")) LiveRelay.Answer(at, list.toByteArray()) else LiveRelay.Answer(URL(u), part()) }, bufferSeconds = 30.0)
        val stableNums = numbers(stable.list(at.toString(), via)!!)
        stable.close()

        assertTrue("5s buffer starts near live edge ($fastNums)", fastNums.size in 3..6)
        assertTrue("30s buffer pre-fetches larger cushion ($stableNums)", stableNums.size >= 15 && stableNums.size >= fastNums.size + 9)
    }

    @Test fun infersHeightFromNameAndUrlWhenResolutionTagMissing() {
        val master = "#EXTM3U\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=3000000,NAME=\"720p\"\nstream_a.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=1500000\nchannel_480p.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=800000\nplain_low.m3u8\n"
        val q = HlsList.qualities(master, at)
        assertEquals(listOf(480, 720), q.map { it.height })
    }

    @Test fun dynamicQualitiesAutoDefaultAndPinnedFailSafe() {
        var seq = 50
        var break480 = false
        // Channel only has 480p and 240p (no 720p or 1080p)
        val master = "#EXTM3U\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=854x480,CODECS=\"avc1.4d401f,mp4a.40.2\"\nmid480.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=450000,RESOLUTION=426x240,CODECS=\"avc1.4d401f,mp4a.40.2\"\nlow240.m3u8\n"
        var detectedHeights = emptyList<Int>()
        var activeIdx = -1
        var fellBackToAuto = false
        val relay = LiveRelay(
            at.toString(),
            { u, list ->
                val n = u.substringAfterLast('/')
                when {
                    n == "list.m3u8" -> LiveRelay.Answer(at, master.toByteArray())
                    list && n == "mid480.m3u8" && break480 -> throw IOException("503")
                    list -> {
                        seq++
                        val tag = n.substringBefore('.')
                        val body = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$seq\n" +
                            (seq until seq + 3).joinToString("") { "#EXTINF:1.0,\n$tag-p$it.ts\n" }
                        LiveRelay.Answer(URL(u), body.toByteArray())
                    }
                    else -> LiveRelay.Answer(URL(u), part(50_000))
                }
            },
            onQualities = { q, idx, fallback ->
                detectedHeights = q.map { it.height }
                activeIdx = idx
                if (fallback) fellBackToAuto = true
            },
        )
        val m = relay.list(at.toString(), via)!!
        assertEquals("only exposes the channel's actual 240p and 480p tiers", listOf(240, 480), detectedHeights)
        val entryVariant = if ("mid480.m3u8" in m) "http://tv.example/a/mid480.m3u8" else "http://tv.example/a/low240.m3u8"
        assertNotNull(relay.list(entryVariant, via))

        // Pin to 240p (index 0)
        relay.setQuality(0)
        until("switches live to 240p", 10_000) { activeIdx == 0 && "low240-p" in relay.list(entryVariant, via)!! }

        // Pin to 480p (index 1), then simulate 480p breaking: must fail-safe back to Auto (240p) instead of dying
        relay.setQuality(1)
        until("switches live to 480p", 10_000) { activeIdx == 1 && "mid480-p" in relay.list(entryVariant, via)!! }
        break480 = true
        until("pinned tier failure auto-recovers to working 240p tier", 15_000) {
            fellBackToAuto && activeIdx == 0 && "low240-p" in relay.list(entryVariant, via)!!
        }
        relay.close()
    }
}
