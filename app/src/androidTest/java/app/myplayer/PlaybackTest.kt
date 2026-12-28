// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.myplayer.data.Subtitles
import app.myplayer.data.Thumbs
import app.myplayer.data.FoundSub
import app.myplayer.data.OnlineSubtitles
import app.myplayer.data.OpenSubtitles
import app.myplayer.data.SubSource
import app.myplayer.data.Unavailable
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Plays the clips in Movies/PlayerTest, through the real player screen. */
@RunWith(AndroidJUnit4::class)
class PlaybackTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val app = App.get(ins.targetContext)
    private val hub by lazy { on { app.hub } }
    private val dir = File("/sdcard/Movies/PlayerTest")
    private lateinit var screen: PlayerActivity

    private fun <T> on(f: () -> T): T { var r: Result<T>? = null; ins.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun wait(ms: Long, ok: () -> Boolean): Boolean { val end = SystemClock.uptimeMillis() + ms; while (SystemClock.uptimeMillis() < end) { if (on(ok)) return true; SystemClock.sleep(50) }; return false }
    private fun open(name: String) {
        val i = Intent(app, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.fromFile(File(dir, name))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        screen = ins.startActivitySync(i) as PlayerActivity
        on { if (!hub.muted) hub.toggleMute() }
    }
    private fun colours(b: Bitmap): Int { val s = HashSet<Int>(); for (x in 1..15) for (y in 1..15) s += b.getPixel(b.width * x / 16, b.height * y / 16); return s.size }
    private fun state() = on { "vlc=${hub.onVlc} sw=${hub.software} ${hub.videoWidth}x${hub.videoHeight} pos=${hub.position}/${hub.duration} audio=${hub.audioTracks.size} text=${hub.textTracks.size} err=${hub.error}" }

    @Before fun fresh() { hub; on { resume = app.prefs.resumeMode; app.prefs.resumeMode = 2; app.prefs.saveHistory = true }; known = app.db.allProgress().keys }
    private var known = emptySet<String>()
    private var resume = 0
    /** Leaves the owner's history as it was. */
    @After fun tidy() { SystemClock.sleep(100); app.db.allProgress().keys.filter { it !in known }.forEach { app.db.removeProgress(it) }; on { app.prefs.resumeMode = resume } }
    @After fun close() { if (::screen.isInitialized) on { hub.stop(); screen.finish() }; ins.waitForIdleSync(); SystemClock.sleep(300) }

    private fun plays(name: String, video: Boolean = true, seek: Boolean = true) {
        open(name)
        val started = SystemClock.uptimeMillis()
        val ok = wait(25_000) { hub.position > 700 || hub.error != null }
        Log.i("PlaybackTest", "$name after ${SystemClock.uptimeMillis() - started} ms: ${state()}")
        assertTrue("$name didn't play: ${state()}", ok && on { hub.error } == null)
        if (video) {
            var seen = 0
            wait(5000) { screen.host.capture()?.let { seen = colours(it) }; seen > 5 }
            assertTrue("$name shows no picture ($seen colours): ${state()}", seen > 5)
        }
        if (seek) {
            on { hub.seekTo(12_000) }
            assertTrue("$name didn't seek: ${state()}", wait(12_000) { hub.position in 12_300..16_000 })
            assertNull(on { hub.error })
        }
    }
    private fun failsCleanly(name: String) {
        open(name)
        assertTrue("$name gave no message: ${state()}", wait(40_000) { hub.error != null })
        Log.i("PlaybackTest", "$name: ${state()}")
    }

    @Test fun h264() = plays("01_h264_aac.mp4")
    @Test fun ac3() = plays("03_h264_ac3.mkv")
    @Test fun dts() = plays("04_h264_dts.mkv")
    @Test fun wmv() = plays("05_wmv.wmv")
    @Test fun xvid() = plays("06_xvid_mp3.avi")
    @Test fun flv() = plays("07_flv.flv")
    @Test fun vp9() = plays("08_vp9_opus.webm")
    @Test fun hevc10bit() = plays("09_hevc_10bit.mkv")
    @Test fun mpeg2() = plays("10_mpeg2.ts")
    @Test fun h264in422() = plays("11_h264_422.mp4")
    @Test fun portrait() = plays("12_portrait.mp4")
    @Test fun damagedMiddle() = plays("23_damaged_middle.mkv")
    @Test fun song() = plays("13_song.mp3", video = false)
    @Test fun empty() = failsCleanly("20_empty.mp4")
    @Test fun cutOff() = failsCleanly("21_cut.mp4")
    @Test fun noise() = failsCleanly("22_noise.mkv")
    @Test fun missing() = failsCleanly("no_such_file.mp4")

    @Test fun tracksAndSoftwareSwitch() {
        plays("02_hevc_multi.mkv")
        assertEquals(2, on { hub.audioTracks.size }); assertEquals(1, on { hub.textTracks.size })
        on { hub.selectAudio(hub.audioTracks[1].id) }
        assertTrue(wait(3000) { hub.audioTracks[1].selected })
        val before = on { hub.position }
        on { hub.setSoftware(true) }
        assertTrue("no switch: ${state()}", wait(15_000) { hub.onVlc && hub.software && hub.position > before })
        assertTrue("switch lost the place: ${state()}", on { hub.position } in before..before + 8000)
        Log.i("PlaybackTest", "software: ${state()}")
        assertEquals(2, on { hub.audioTracks.size })
    }

    /** Subtitles that other tests downloaded for the test clip. */
    private fun forgetDownloads() { File(app.filesDir, "subtitles/" + java.util.UUID.nameUUIDFromBytes("s${File(dir, "01_h264_aac.mp4").length()}".toByteArray())).deleteRecursively(); File(app.cacheDir, "other.srt").delete() }

    /** Run last, on its own: leaves nothing of the tests inside the app. */
    @Test fun thumbnailsAreMadeAheadAndStored() {
        kotlinx.coroutines.runBlocking { app.library.reload() }
        val videos = app.library.videos.value!!.distinctBy { it.key }
        fun stored() = File(app.cacheDir, "thumbs").list()?.count { it.endsWith(".jpg") } ?: 0
        val from = SystemClock.elapsedRealtime()
        assertTrue("only ${stored()} of ${videos.size}", wait(180_000) { stored() >= videos.size * 8 / 10 })
        Log.i("PlaybackTest", "thumbs: ${stored()} of ${videos.size} stored after ${SystemClock.elapsedRealtime() - from} ms")
        val read = SystemClock.elapsedRealtime()
        val shown = kotlinx.coroutines.runBlocking { videos.count { Thumbs.load(app, it) != null } }
        Log.i("PlaybackTest", "thumbs: $shown loaded in ${SystemClock.elapsedRealtime() - read} ms")
    }

    @Test fun zzLeavesTheAppTidy() { on { app.prefs.subPosition = 0.04f }; forgetDownloads(); File(app.getExternalFilesDir(null), "tour").deleteRecursively(); val mine = app.db.allProgress().values.filter { "/Movies/PlayerTest/" in it.uri || "/files/clips/" in it.uri }; mine.forEach { app.db.removeProgress(it.key) }; Log.i("PlaybackTest", "forgot ${mine.map { it.title }}, kept ${app.db.allProgress().values.map { it.title }}"); resume = 0; on { app.prefs.resumeMode = 0 } }

    @Test fun subtitleFileNextToVideoLoads() {
        // The file picked last time is gone, so the one beside the video is used.
        forgetDownloads()
        app.db.saveSubtitle("s${File(dir, "01_h264_aac.mp4").length()}", "file:///sdcard/not_there.srt", 0)
        plays("01_h264_aac.mp4", seek = false)
        assertTrue("subtitles: ${on { hub.external }}", wait(5000) { hub.externalLines.any { it.text == "Hello from the subtitle file" } })
        on { hub.seekTo(10_000) }
        assertTrue(wait(5000) { hub.externalLines.any { it.text == "Second line" } })
    }

    @Test fun findsSubtitlesOnline() {
        val found = OpenSubtitles(BuildConfig.OPENSUBTITLES_KEY).search("big buck bunny", listOf("en"), null)
        assertTrue("$found", found.size > 5 && found.all { it.fileId > 0 && it.language == "en" })
    }

    /** The film runs 1:58, and some subtitles online are for other cuts. */
    @Test fun closestLengthComesFirst() {
        val length = 7_080_000L
        val from = SystemClock.elapsedRealtime()
        val r = OnlineSubtitles(OpenSubtitles(BuildConfig.OPENSUBTITLES_KEY), SubSource(BuildConfig.SUBSOURCE_KEY)).search("Train to Busan 2016", listOf("en"), null, "Train.to.Busan.2016.1080p.BluRay.mkv", length)
        Log.i("PlaybackTest", "ranked in ${SystemClock.elapsedRealtime() - from} ms: " + r.list.take(12).joinToString(" | ") { "${it.name} left=${it.left} dl=${it.downloads}" })
        assertTrue("${r.list.take(3)}", r.list[0].fits(length) == true)
        val known = r.list.takeWhile { it.fits(length) == true }.map { it.left!! / 2000 }
        assertEquals(known.sorted(), known)
    }

    @Test fun subSourceTakesOver() {
        val refusing = OpenSubtitles("not-a-key"); val both = OnlineSubtitles(refusing, SubSource(BuildConfig.SUBSOURCE_KEY))
        try {
            val r = both.search("Train to Busan 2016", listOf("en", "tl"), null, "Train.to.Busan.2016.1080p.BluRay.mkv")
            assertTrue("${r.list.take(3)}", r.switched && r.list.any { it.language == "en" } && r.list.any { it.language == "tl" })
            assertTrue(Subtitles.parse(both.download(r.list[0]), "a.srt", "").size > 100)
            val show = both.search("Breaking Bad S02E03", listOf("en"), null, "Breaking.Bad.S02E03.1080p.BluRay.mkv").list
            assertTrue("${show.take(3)}", show.isNotEmpty() && show[0].name.contains(Regex("(?i)s02e03")))
            // A download that OpenSubtitles refuses must say so, so the list is searched again.
            assertTrue(runCatching { both.download(FoundSub(1, "x", "en", 0, false)) }.exceptionOrNull() is Unavailable)
        } finally { OnlineSubtitles.pausedUntil = 0 }
    }

    /** Broadcasts come and go, so several are tried and most must work. */
    @Test fun playsFreeChannels() {
        on { app.channels.load() }
        assertTrue("no channels", wait(30_000) { !app.channels.all.value.isNullOrEmpty() })
        val names = listOf("Al Jazeera", "DW English", "France 24 English", "NASA TV", "CGTN", "NHK World", "Bloomberg TV", "Euronews English", "Africanews", "TRT World", "Red Bull TV")
        val list = names.mapNotNull { n -> app.channels.all.value!!.firstOrNull { it.name.startsWith(n) } }.take(6)
        var ok = 0
        for (c in list) {
            on { hub.play(listOf(c.media()), 0) }
            if (!::screen.isInitialized) screen = ins.startActivitySync(Intent(app, PlayerActivity::class.java).setAction("return").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as PlayerActivity
            on { if (!hub.muted) hub.toggleMute() }
            val plays = wait(12_000) { hub.error != null || (hub.playing && hub.videoWidth > 0) } && on { hub.error } == null
            Log.i("PlaybackTest", "channel ${c.name}: $plays live=${on { hub.isLive() }} ${state()}")
            if (plays) ok++
        }
        assertTrue("$ok of ${list.size} played", list.size >= 4 && ok * 2 >= list.size)
    }

    @Test fun resumesWhereItStopped() {
        on { app.prefs.resumeMode = 0 }
        plays("03_h264_ac3.mkv")
        on { hub.stop(); screen.finish() }
        SystemClock.sleep(700)
        open("03_h264_ac3.mkv")
        assertTrue("didn't resume: ${state()}", wait(8000) { hub.position in 11_000..17_000 && hub.resumedFrom != null })
    }
}
