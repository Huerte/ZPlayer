// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import app.myplayer.data.EpgParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.TimeZone
import java.util.zip.GZIPOutputStream

class EpgTest {
    @Test fun extractsSingleAndMultipleEpgUrlsFromExtM3uHeader() {
        val header = """#EXTM3U x-tvg-url="https://a.example/guide.xml.gz, https://b.example/epg.xml" url-tvg="http://c.example/list.xml""""
        val urls = EpgParser.extractEpgUrls(header)
        assertEquals(
            listOf("https://a.example/guide.xml.gz", "https://b.example/epg.xml", "http://c.example/list.xml"),
            urls,
        )
        assertTrue(EpgParser.extractEpgUrls("#EXTINF:-1,Some Channel").isEmpty())
    }

    @Test fun parsesXmltvTimestampsWithOffsetsAndRejectsGarbage() {
        val utc = EpgParser.parseTime("20270102100000 +0000")
        val manila = EpgParser.parseTime("20270102180000 +0800")
        val zulu = EpgParser.parseTime("20270102100000 Z")
        val noSec = EpgParser.parseTime("202701021000 +0000")
        assertNotNull(utc)
        assertEquals(utc, manila)
        assertEquals(utc, zulu)
        assertEquals(utc, noSec)
        assertNull(EpgParser.parseTime("not-a-date"))
        assertNull(EpgParser.parseTime("20271301100000 +0000"))
    }

    @Test fun formatsTimeRangesInLocalAndGmtZones() {
        val start = EpgParser.parseTime("20270102100000 +0000")!!
        val end = EpgParser.parseTime("20270102113000 +0000")!!
        assertEquals("10:00 - 11:30", EpgParser.formatTimeRange(start, end, useGmt = true))
        assertEquals("GMT", EpgParser.zoneLabel(useGmt = true))
        assertEquals(
            "18:00 - 19:30",
            EpgParser.formatTimeRange(start, end, useGmt = false, tz = TimeZone.getTimeZone("GMT+8")),
        )
        assertEquals("GMT+8", EpgParser.zoneLabel(useGmt = false, tz = TimeZone.getTimeZone("GMT+8")))
    }

    @Test fun parsesXmltvAndGzipFilteringWantedChannelsAndTimeWindow() {
        val now = EpgParser.parseTime("20270102101500 +0000")!!
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <programme start="20270102100000 +0000" stop="20270102110000 +0000" channel="BBC.uk">
                <title>News &amp; Weather</title>
                <desc>Live coverage.</desc>
              </programme>
              <programme start="20270102110000 +0000" stop="20270102120000 +0000" channel="BBC.uk">
                <title>World Report</title>
              </programme>
              <programme start="20270101010000 +0000" stop="20270101020000 +0000" channel="BBC.uk">
                <title>Old Expired Show</title>
              </programme>
              <programme start="20270102100000 +0000" stop="20270102110000 +0000" channel="OTHER.tv">
                <title>Should Be Filtered Out</title>
              </programme>
            </tv>
        """.trimIndent()

        val gzBytes = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(xml.toByteArray(Charsets.UTF_8)) }
        }.toByteArray()

        val parsed = EpgParser.parse(gzBytes.inputStream(), wantedIds = setOf("bbc.uk"), nowMs = now)
        assertEquals(listOf("bbc.uk"), parsed.keys.toList())
        val shows = parsed["bbc.uk"]!!
        assertEquals(listOf("News & Weather", "World Report"), shows.map { it.title })
        assertTrue(shows[0].isLiveAt(now))
        assertEquals(0.25f, shows[0].progressAt(now), 0.01f)
        assertEquals(45L, shows[0].remainingMinutesAt(now))
    }

    @Test fun survivesMalformedXmlWithoutCrashing() {
        val now = EpgParser.parseTime("20270102101500 +0000")!!
        val broken = """<tv><programme start="20270102100000 +0000" stop="20270102110000 +0000" channel="a.tv"><title>Good</title></programme><broken"""
        val parsed = EpgParser.parse(broken.byteInputStream(), nowMs = now)
        assertEquals("Good", parsed["a.tv"]?.singleOrNull()?.title)
    }
}

