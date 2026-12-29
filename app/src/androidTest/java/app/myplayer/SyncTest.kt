// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.myplayer.data.Media
import app.myplayer.data.Subtitles
import app.myplayer.player.dataSources
import app.myplayer.sync.AutoSync
import app.myplayer.sync.Ear
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fits a subtitle to a film on the phone and reports the shift of every part.
 * Run it with -e video <path> -e subtitle <path>, and optionally -e parts <number expected>.
 */
@RunWith(AndroidJUnit4::class)
class SyncTest {
    private val app = App.get(InstrumentationRegistry.getInstrumentation().targetContext)
    private val args = InstrumentationRegistry.getArguments()
    private val ear = Ear(app, dataSources(app, app.vault, DefaultHttpDataSource.Factory()), app.vault)
    private fun say(s: String) = Log.i("PlaybackTest", s)

    @Test fun fits() {
        val video = args.getString("video"); val subtitle = args.getString("subtitle")
        assumeTrue(video != null && subtitle != null)
        val lines = Subtitles.parse(File(subtitle!!).readBytes(), subtitle)
        val length = android.media.MediaMetadataRetriever().run { setDataSource(video); extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong().also { release() } }
        var top = 0f
        val began = SystemClock.elapsedRealtime()
        val levels = ear.listen(Uri.fromFile(File(video!!)), length, { false }) { assertTrue(it in 0f..1f); top = maxOf(top, it) }!!
        val heard = SystemClock.elapsedRealtime()
        val fit = AutoSync(app, ear).fit(levels, lines)
        say("${File(video).name}: ${length / 60_000} min heard in ${heard - began} ms, fitted in ${SystemClock.elapsedRealtime() - heard} ms, ${fit.parts} parts, ${fit.missing} of ${lines.size} lines hidden, progress reached $top")
        var last = Long.MIN_VALUE
        lines.forEachIndexed { i, l -> if (fit.times[i * 2] >= 0) { val d = fit.times[i * 2] - l.start; if (Math.abs(d - last) > 100) say("  from line ${i + 1} at ${l.start / 1000} s: $d ms"); last = d } }
        assertTrue(top > 0.9f)
        args.getString("parts")?.let { assertEquals(it.toInt(), fit.parts) }
    }

    @Test fun stops() {
        val video = args.getString("video")
        assumeTrue(video != null)
        val stop = AtomicBoolean()
        kotlin.concurrent.thread { SystemClock.sleep(1500); stop.set(true) }
        val began = SystemClock.elapsedRealtime()
        assertNull(ear.listen(Uri.fromFile(File(video!!)), 5_400_000, stop::get) {})
        assertTrue("took ${SystemClock.elapsedRealtime() - began} ms", SystemClock.elapsedRealtime() - began < 4000)
        assertTrue(app.cacheDir.listFiles().orEmpty().none { it.name.startsWith("listen-") })
    }

    // Through the player. Give it a copy of a film, because the subtitle choice for the video is reset at the end.

    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ui = ins.uiAutomation
    private fun <T> on(f: () -> T): T { var r: Result<T>? = null; ins.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun wait(what: String, ms: Long = 10_000, ok: () -> Boolean) { val end = SystemClock.uptimeMillis() + ms; while (SystemClock.uptimeMillis() < end) { if (on(ok)) return; SystemClock.sleep(50) }; fail(what + " message=" + on { app.hub.message } + " syncing=" + on { app.hub.syncing } + " external=" + on { app.hub.external?.name }) }
    private fun all(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { all(n.getChild(it)) }
    private fun find(s: String): AccessibilityNodeInfo? { ui.serviceInfo = ui.serviceInfo; return all(ui.rootInActiveWindow).lastOrNull { it.text?.toString()?.startsWith(s) == true || it.contentDescription?.toString() == s } }
    private fun tap(s: String) {
        val end = SystemClock.uptimeMillis() + 6000
        while (true) { val n = find(s); if (n != null) { val r = Rect().also(n::getBoundsInScreen); shell("input tap ${r.centerX()} ${r.centerY()}"); SystemClock.sleep(700); return }; if (SystemClock.uptimeMillis() > end) { shot("fail"); fail("no $s") }; SystemClock.sleep(150) }
    }
    private fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(c)).use { it.readBytes() }
    private fun shot(n: String) = shell("screencap -p /data/local/tmp/sync_$n.png")

    @Test fun drawer() {
        val video = args.getString("video"); val subtitle = args.getString("subtitle")
        assumeTrue(video != null && subtitle != null)
        val hub = on { app.hub }
        val known = app.db.allProgress().keys
        val f = File(video!!)
        val m = Media(Uri.fromFile(f), f.path, f.name, f.length(), 0, 0, false)
        fun open(): PlayerActivity {
            on { hub.play(listOf(m), 0) }
            val a = ins.startActivitySync(Intent(app, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as PlayerActivity
            on { if (!hub.muted) hub.toggleMute() }
            wait("plays", 25_000) { hub.position > 300 }
            return a
        }
        fun panel() { shell("input keyevent KEYCODE_WAKEUP"); if (find("Subtitle") == null) shell("input tap ${app.resources.displayMetrics.widthPixels / 2} ${app.resources.displayMetrics.heightPixels / 2}"); SystemClock.sleep(400); tap("Subtitle") }
        // Heard afresh, whatever an earlier run left behind.
        File(app.filesDir, "sync/" + java.util.UUID.nameUUIDFromBytes(m.key.toByteArray()) + ".speech").delete()
        val mine = File(app.filesDir, "sync").list().orEmpty().toSet()
        var screen = open()
        try {
            assertTrue(kotlinx.coroutines.runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { hub.loadSubtitle(Uri.fromFile(File(subtitle!!))) } })
            // An earlier run that broke off may have left its times.
            if (on { hub.external!!.timing } != null) { on { hub.undoSync() }; wait("starts clean") { hub.external!!.timing == null }; SystemClock.sleep(500) }
            val before = on { hub.external!!.lines }
            on { hub.setDelays(0, -5000) }
            panel(); shot("1_idle")
            tap("Auto-sync"); wait("starts") { (hub.syncing ?: 0f) > 0.1f || hub.external?.timing != null }; shot("2_busy")
            tap("Stop syncing"); wait("stops") { hub.syncing == null }; assertNull(on { hub.external!!.timing })
            val began = SystemClock.elapsedRealtime()
            tap("Auto-sync"); shell("input keyevent KEYCODE_BACK"); SystemClock.sleep(1500); shot("3_closed")
            val at = on { hub.position }
            val steps = StringBuilder(); var was = at
            while (on { hub.syncing } != null && SystemClock.elapsedRealtime() - began < 150_000) { SystemClock.sleep(1000); val now = on { hub.position }; steps.append(" ${now - was}${if (on { hub.buffering }) "b" else ""}"); was = now }
            say("moved each second:$steps")
            wait("syncs", 5000) { hub.external?.timing != null }
            say("synced while playing in ${SystemClock.elapsedRealtime() - began} ms, the video moved ${on { hub.position } - at} ms, playing=${on { hub.playing }}")
            assertTrue(on { hub.playing }); assertEquals(0L, on { hub.subtitleDelay })
            panel(); shot("4_done")
            val after = on { hub.external!!.lines }
            assertNotEquals(before, after)
            tap("Undo"); wait("undone") { hub.external!!.timing == null }
            assertEquals(before, on { hub.external!!.lines }); assertEquals(-5000L, on { hub.subtitleDelay })
            val again = SystemClock.elapsedRealtime()
            tap("Auto-sync"); wait("syncs again", 20_000) { hub.external?.timing != null }; say("again in ${SystemClock.elapsedRealtime() - again} ms")
            assertEquals(after, on { hub.external!!.lines })
            SystemClock.sleep(500)
            on { hub.stop(); screen.finish() }; SystemClock.sleep(800)
            screen = open(); wait("remembered") { hub.external?.timing != null }; assertEquals(after, on { hub.external!!.lines }); assertEquals(0L, on { hub.subtitleDelay })
            on { hub.pause(); hub.seekTo(after[300].start + 200) }; SystemClock.sleep(2500); shot("5_playing"); assertTrue(on { hub.externalLines.isNotEmpty() })
        } finally {
            on { hub.stop(); screen.finish() }; SystemClock.sleep(300)
            app.db.allProgress().keys.filter { it !in known }.forEach { app.db.removeProgress(it) }
            app.db.saveSubtitle(m.key, "x:gone", 0)
            File(app.filesDir, "sync").listFiles().orEmpty().filter { it.name !in mine }.forEach { it.delete() }
        }
    }
}
