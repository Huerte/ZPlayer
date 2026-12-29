// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.myplayer.cast.Device
import app.myplayer.data.Media
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket

/** Casts to a simulated TV and checks that nothing the user does, and no trouble on the network, restarts the video. */
@RunWith(AndroidJUnit4::class)
class CastTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val app = App.get(ins.targetContext)
    private val hub get() = app.hub
    private lateinit var tv: FakeTv
    private val dir = File("/sdcard/Movies/PlayerTest")

    private fun <T> on(f: () -> T): T { var r: Result<T>? = null; ins.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun until(what: String, ms: Long = 8000, f: () -> Boolean) { val end = SystemClock.uptimeMillis() + ms; while (!on(f)) { if (SystemClock.uptimeMillis() > end) fail("$what; tv=${tv.state} ${tv.position()} loads=${tv.loads.size} seen=${tv.seen} active=${tv.active} hub playing=${on { hub.playing }} pos=${on { hub.position }} error=${on { hub.error }} msg=${on { hub.message }}"); SystemClock.sleep(50) } }
    private fun media(n: String) = File(dir, n).let { Media(Uri.fromFile(it), it.path, it.name, it.length(), 0, it.lastModified(), false) }
    private fun clip(vararg n: String) = on { hub.play(n.map(::media), 0) }
    private fun cast() { on { hub.castTo(Device("t", "Test TV", "", "127.0.0.1", tv.port)) }; until("connected") { hub.tv != null } ; if (!tv.rejectLoads) until("playing on tv") { tv.state == "PLAYING" && hub.playing } }

    private var known = emptySet<String>()
    private var look = 0.04f to 20f // the user's subtitle place and size
    private var resume = 0
    private var repeat = 0
    private var next = true
    @Before fun start() { look = app.prefs.subPosition to app.prefs.subSize; app.db.saveSubtitle(media("01_h264_aac.mp4").key, "file:///gone", 0) // forgets a choice made by another test
        known = app.db.allProgress().keys; on { resume = app.prefs.resumeMode; app.prefs.resumeMode = 2; repeat = app.prefs.repeat; app.prefs.repeat = 0; next = app.prefs.autoNext; app.prefs.autoNext = true }; tv = FakeTv(ins.context.assets.open("tv.p12")); on { hub.message = null; if (!hub.muted) hub.toggleMute() } }
    @After fun stop() { on { hub.stop(); if (hub.muted) hub.toggleMute(); app.prefs.subPosition = look.first; app.prefs.subSize = look.second }; tv.close(); SystemClock.sleep(150); app.db.allProgress().keys.filter { it !in known }.forEach { app.db.removeProgress(it) }; on { app.prefs.resumeMode = resume; app.prefs.repeat = repeat; app.prefs.autoNext = next }
        app.getSharedPreferences("settings", 0).edit().commit() } // written before the test process ends

    /** The TV's volume sits with the other TV controls, one tap away. */
    @Test fun volumeIsInTheCastPanel() {
        val ui = ins.uiAutomation
        fun all(n: android.view.accessibility.AccessibilityNodeInfo?): List<android.view.accessibility.AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { all(n.getChild(it)) }
        fun find(s: String): android.view.accessibility.AccessibilityNodeInfo? { ui.serviceInfo = ui.serviceInfo; return all(ui.rootInActiveWindow).firstOrNull { it.text?.toString() == s || it.contentDescription?.toString() == s } }
        fun press(s: String) { until(s) { find(s) != null }; var n = find(s); while (n != null && !n.isClickable) n = n.parent; n!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK); SystemClock.sleep(900) }
        fun snap(n: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("screencap -p /data/local/tmp/tour/$n.png")).use { it.readBytes() }
        clip("01_h264_aac.mp4"); until("local") { hub.playing }; val ask = on { app.prefs.askSleep }; on { app.prefs.askSleep = false }; val screen = ins.startActivitySync(android.content.Intent(app, PlayerActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); cast(); SystemClock.sleep(1500);
        try {
        snap("k01_cast"); assertNull("nothing about volume here", find("Mute TV")); press("Playing on Test TV"); snap("k02_panel")
        on { hub.setTvLevel(0.5f) }; until("level shown") { find("50%") != null }; press("Mute TV"); until("muted") { hub.muted }; until("0%") { find("0%") != null }; press("Unmute TV"); until("loud again") { !hub.muted }
        press("Mute TV"); until("muted again") { hub.muted }; on { screen.onKeyDown(android.view.KeyEvent.KEYCODE_VOLUME_UP, null) }; until("a volume key ends mute") { !hub.muted && hub.tv!!.volumeLevel > 0f }; snap("k03_level")
        } finally { on { app.prefs.askSleep = ask; screen.finish() } }
    }
    @Test fun subtitlesChangeWithoutRestart() {
        clip("01_h264_aac.mp4"); until("local") { hub.playing }; SystemClock.sleep(400); load(dir.listFiles()!!.first { it.name.endsWith(".srt") })
        on { hub.seekTo(5000) }; SystemClock.sleep(500); cast()
        assertEquals(1, tv.loads.size)
        assertTrue("starts at ${tv.loads[0]}", tv.loads[0].getDouble("currentTime") in 4.5..8.0)
        assertEquals(File(dir, "01_h264_aac.mp4").length(), tv.bytes); assertEquals("video/mp4", tv.type)
        until("words") { "Hello from the subtitle file" in tv.words }
        val before = tv.words
        on { hub.setDelays(0, 700); hub.setDelays(0, 1500) }
        until("moved words") { "Hello" in tv.words && stamp(tv.words) - stamp(before) == 1500 }
        assertTrue("fast taps cost at most one slot each: ${tv.active}", tv.active.single() in 2..3)
        val at = on { app.prefs.subPosition }; on { app.prefs.subPosition = 0.5f; hub.pushSubtitles() }; until("position") { "line:44%" in tv.words }; on { app.prefs.subPosition = 0.04f; hub.pushSubtitles() }; until("usual position") { "line:" !in tv.words }
        // A finger that keeps moving: the TV follows on the way, and places it had before cost nothing.
        val seen = HashSet<String>(); repeat(2) { for (p in (10..70) + (70 downTo 10)) { on { app.prefs.subPosition = p / 100f; hub.pushSubtitles() }; SystemClock.sleep(30); Regex("line:\\d+%").find(tv.words)?.let { seen += it.value } } }
        assertTrue("moves live: $seen", seen.size > 8); assertEquals("never reloaded", 1, tv.loads.size)
        on { app.prefs.subPosition = 0.04f; hub.pushSubtitles() }; until("usual position again") { "line:" !in tv.words }; // The usual place stays while the size changes, as a raised subtitle also moves with its size.
        SystemClock.sleep(1500); val slot = tv.active
        on { app.prefs.subSize = 30f; hub.pushSubtitles() }
        until("size") { tv.style.optDouble("fontScale") == 1.5 }; assertEquals(slot, tv.active); on { app.prefs.subSize = 20f }
        on { hub.selectText(null) }; until("off") { tv.active.isEmpty() }
        val other = File(app.cacheDir, "other.srt").apply { writeText("1\n00:00:01,000 --> 00:00:19,000\nA new <b>file</b> & more\n") }
        load(other)
        until("new file") { "A new file &amp; more" in tv.words }
        assertEquals("the video was never reloaded", 1, tv.loads.size); assertEquals("PLAYING", tv.state)
        on { hub.setDelays(0, 0) }
    }
    private fun load(f: File) = assertTrue(kotlinx.coroutines.runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { hub.loadSubtitle(Uri.fromFile(f), remember = false) } })
    private fun stamp(v: String) = Regex("""(\d+):(\d+):(\d+)\.(\d+) -->""").find(v)!!.destructured.let { (h, m, s, f) -> ((h.toInt() * 60 + m.toInt()) * 60 + s.toInt()) * 1000 + f.toInt() }

    @Test fun subtitlesInsideTheFile() {
        clip("02_hevc_multi.mkv"); until("local") { hub.playing && hub.textTracks.isNotEmpty() }; cast()
        until("listed") { hub.textTracks.isNotEmpty() && hub.textTracks.any { it.selected } }
        until("shown") { "-->" in tv.words }
        val first = tv.words
        if (on { hub.textTracks.size } > 1) { on { hub.selectText(hub.textTracks.first { !it.selected }.id) }; until("other") { tv.words != first && "-->" in tv.words } }
        assertEquals(1, tv.loads.size)
    }
    @Test fun shortDropIsRepaired() {
        clip("01_h264_aac.mp4"); cast(); tv.cut()
        until("noticed") { !hub.tvLinked }; on { hub.pause() }
        until("back", 12_000) { hub.tvLinked }; until("pause arrived") { tv.state == "PAUSED" && !hub.wantsPlay }
        assertEquals(1, tv.loads.size)
        tv.cut(); until("noticed") { !hub.tvLinked }; on { hub.setDelays(0, 400) }; until("back", 12_000) { hub.tvLinked }
        until("subtitle change arrived") { tv.active.isNotEmpty() && tv.active[0] > 1 }; assertEquals(1, tv.loads.size); on { hub.setDelays(0, 0) }
    }
    @Test fun longDropContinuesAtTheSameSpot() {
        clip("01_h264_aac.mp4"); cast(); on { hub.seekTo(8000) }; until("seek") { tv.position() > 8 && hub.playing }
        tv.refuse = true; tv.cut(); until("noticed") { !hub.tvLinked }; tv.media = 0; tv.state = "IDLE"
        SystemClock.sleep(2500); tv.refuse = false
        until("loaded again", 15_000) { tv.loads.size == 2 && tv.state == "PLAYING" }
        assertTrue("${tv.loads[1].getDouble("currentTime")}", tv.loads[1].getDouble("currentTime") in 7.9..10.5)
    }
    @Test fun remoteControlAndSeek() {
        clip("01_h264_aac.mp4"); cast()
        tv.remote("PAUSED"); until("remote pause") { !hub.wantsPlay }; assertTrue(on { serviceIsForeground() })
        on { hub.play() }; until("play") { tv.state == "PLAYING" && hub.playing }
        on { hub.seekTo(12_000) }; until("seek") { tv.position() >= 12 }; SystemClock.sleep(300); assertTrue(on { hub.position in 11_900..13_500 })
        on { hub.pause(); hub.seekTo(4000) }; until("paused seek") { tv.state == "PAUSED" && tv.position() in 3.9..4.1 }
        on { hub.chooseSpeed(1.5f) }; until("speed") { tv.rate == 1.5 }; on { hub.chooseSpeed(1f) }
        on { hub.tv!!.setLevel(0.8f) }; until("volume") { kotlin.math.abs(tv.volume - 0.8) < 0.01 }
        assertEquals(1, tv.loads.size)
    }
    @Suppress("DEPRECATION")
    private fun serviceIsForeground() = app.getSystemService(android.app.ActivityManager::class.java).getRunningServices(50).any { it.service.className.endsWith("PlaybackService") && it.foreground }

    @Test fun nextVideoAndEnd() {
        clip("01_h264_aac.mp4", "02_hevc_multi.mkv"); cast(); tv.finish()
        until("second", 12_000) { tv.loads.size == 2 && hub.index == 1 && tv.state == "PLAYING" }
        assertEquals("video/x-matroska", tv.type); tv.finish(); until("end") { hub.ended && !hub.playing }; assertNotNull(on { hub.tv })
        on { hub.play() }; until("again") { tv.loads.size == 3 && tv.state == "PLAYING" }
    }
    @Test fun chooseTheTvFirst() {
        on { hub.stop() }; on { hub.castTo(Device("t", "Test TV", "", "127.0.0.1", tv.port)) }; until("connected") { hub.tv != null }; SystemClock.sleep(500); assertEquals(0, tv.loads.size); assertNull(on { hub.error }); until("the app's picture") { tv.pictures == 1 }
        clip("01_h264_aac.mp4"); until("plays on the TV") { tv.state == "PLAYING" && hub.playing }; assertEquals(1, tv.loads.size)
    }
    @Test fun stopReturnsToThePhone() {
        clip("01_h264_aac.mp4"); cast(); on { hub.seekTo(9000) }; until("seek") { tv.position() > 9 }
        on { hub.stopCasting() }; until("tv closed") { !tv.running }; until("phone") { hub.tv == null && !hub.wantsPlay && hub.position in 8900..11_500 && hub.error == null }
        on { hub.play() }; until("plays here") { hub.playing }
    }
    @Test fun tvClosedOrTaken() {
        clip("01_h264_aac.mp4"); cast(); tv.closeApp(); until("home") { hub.tv == null && !hub.wantsPlay }; assertTrue(on { hub.message!!.contains("stopped") })
        cast(); tv.takeOver(); until("home") { hub.tv == null }; assertTrue(on { hub.message!!.contains("took over") })
        cast(); tv.otherVideo(); until("home") { hub.tv == null }; assertTrue(on { hub.message!!.contains("Another device") })
    }
    @Test fun quickSkipping() {
        clip("01_h264_aac.mp4", "02_hevc_multi.mkv", "01_h264_aac.mp4".let { "02_hevc_multi.mkv" }); cast()
        repeat(6) { on { hub.jump(1 - hub.index.coerceAtMost(1)) }; SystemClock.sleep(60) }
        SystemClock.sleep(1500); until("settled") { hub.tv != null && hub.error == null && hub.playing && tv.state == "PLAYING" && hub.index == 0 }
        assertEquals("video/mp4", tv.type); on { hub.pause() }; until("still in control") { tv.state == "PAUSED" }
    }
    @Test fun unsupportedFileSaysSo() {
        tv.rejectLoads = true; clip("01_h264_aac.mp4", "02_hevc_multi.mkv"); cast()
        until("error") { hub.error?.contains("doesn't support") == true }
        tv.rejectLoads = false; on { hub.next() }; until("next works") { hub.error == null && tv.state == "PLAYING" }
    }
    @Test fun unreachableTvLeavesThePhonePlaying() {
        clip("01_h264_aac.mp4"); until("local") { hub.playing }; val port = tv.port; tv.close()
        on { hub.castTo(Device("t", "Test TV", "", "127.0.0.1", port)) }; until("message", 15_000) { hub.connecting == null && hub.message?.contains("Couldn't connect") == true }
        assertNull(on { hub.tv }); assertTrue(on { hub.position > 0 && hub.wantsPlay })
    }
    @Test fun stubbornTvStillGetsSubtitles() {
        clip("01_h264_aac.mp4"); cast(); tv.ignoreSubtitles = true; SystemClock.sleep(2500); val at = tv.position(); on { hub.setDelays(0, 900) }
        until("falls back", 12_000) { tv.loads.size == 2 }
        assertTrue(tv.loads[1].getDouble("currentTime") >= at); on { hub.setDelays(0, 0) }
    }
    @Test fun hundredsOfSubtitleChanges() {
        clip("01_h264_aac.mp4"); cast(); until("words") { tv.active.isNotEmpty() }
        for (i in 1..110) { on { hub.setDelays(0, i * 10L); hub.tv!!.refreshSubtitles() }; SystemClock.sleep(15) }
        // The same timing sent again while the TV still loads must not hide that it has an older one.
        repeat(4) { on { hub.tv!!.refreshSubtitles() }; SystemClock.sleep(30) }
        until("last one", 15_000) { tv.state == "PLAYING" && "-->" in tv.words && stamp(tv.words).toLong() == hub.external!!.lines.first().start + 1100 }
        assertTrue("${tv.loads.size}", tv.loads.size <= 3); on { hub.setDelays(0, 0) }
    }
    private fun channels(asked: MutableList<String>): ServerSocket {
        val web = ServerSocket(0)
        Thread { while (true) { val s = runCatching { web.accept() }.getOrNull() ?: break; Thread { s.use { val lines = generateSequence { s.getInputStream().let { i -> val b = StringBuilder(); while (true) { val c = i.read(); if (c < 0 || c == 10) break; if (c != 13) b.append(c.toChar()) }; b.toString() }.ifEmpty { null } }.toList(); asked += lines.joinToString("|")
            val path = (lines.firstOrNull() ?: return@use).split(' ')[1] // a connection may close without asking for anything
            val (code, body, more) = when { path == "/old.m3u8" -> Triple("302 Found", "", "Location: /tv/live.m3u8\r\n"); path.endsWith(".m3u8") -> Triple("200 OK", "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:4,\nseg1.ts\n", ""); else -> Triple("200 OK", "segment!", "") }
            s.getOutputStream().write("HTTP/1.1 $code\r\nContent-Length: ${body.length}\r\nConnection: close\r\n$more\r\n$body".toByteArray()) } }.start() } }.start()
        return web
    }
    private fun channel(web: ServerSocket, n: String) = Media(Uri.parse("http://127.0.0.1:${web.localPort}/$n.m3u8"), "", "Channel $n", 0, 0, 0, false, live = true)

    @Test fun switchingChannelsKeepsTheConnection() {
        val web = channels(java.util.concurrent.CopyOnWriteArrayList()); val list = listOf("one", "two", "three", "gone").map { channel(web, it) }
        on { hub.stop(); hub.castTo(Device("t", "Test TV", "", "127.0.0.1", tv.port)) }; until("connected") { hub.tv != null }
        listOf(0, 2, 1, 0).forEachIndexed { i, n -> on { hub.play(list, n) }; until("channel $n") { tv.loads.size == i + 1 && tv.state == "PLAYING" && hub.playing && hub.index == n } }
        // Zapping quickly ends on the last one
        for (n in listOf(1, 2, 0, 1, 2)) { on { hub.play(list, n) }; SystemClock.sleep(40) }
        SystemClock.sleep(1200); until("settled") { tv.state == "PLAYING" && hub.playing && hub.index == 2 && hub.error == null }
        tv.rejectLoads = true; on { hub.play(list, 3) }; until("a dead channel says so") { hub.error != null }; assertNotNull("still connected", on { hub.tv }); tv.rejectLoads = false
        on { hub.play(list, 1) }; until("the next one works") { tv.state == "PLAYING" && hub.playing && hub.error == null }
        assertEquals("one single connection", 1, tv.seen.count { it == "LAUNCH" }); assertEquals(0, tv.seen.count { it == "STOP" && tv.running.not() }); web.close()
    }
    @Test fun channelGoesThroughThePhone() {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val web = channels(asked)
        on { hub.play(listOf(Media(Uri.parse("http://127.0.0.1:${web.localPort}/old.m3u8"), "", "Test channel", 0, 0, 0, false, live = true, headers = mapOf("Referer" to "http://example.org/"))), 0) }
        cast()
        assertEquals("LIVE", tv.loads[0].getJSONObject("media").getString("streamType")); assertFalse(tv.loads[0].has("currentTime"))
        assertTrue("$asked", asked.any { "GET /tv/seg1.ts" in it && "Referer: http://example.org/" in it }); assertEquals(8, tv.bytes)
        web.close()
    }
}
