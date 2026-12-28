// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.myplayer.cast.Device
import app.myplayer.data.Db
import app.myplayer.ui.Screen
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Takes the README's pictures. Skipped unless the demo videos and songs are in Movies/ZDemo. */
@RunWith(AndroidJUnit4::class)
class PicturesTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val app = App.get(ins.targetContext)
    private val ui = ins.uiAutomation
    private val hub get() = app.hub

    private fun <T> on(f: () -> T): T { var r: Result<T>? = null; ins.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(c)).use { it.readBytes() }
    private fun all(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { all(n.getChild(it)) }
    private fun find(s: String): AccessibilityNodeInfo? { ui.serviceInfo = ui.serviceInfo; return all(ui.rootInActiveWindow).firstOrNull { it.text?.toString() == s || it.contentDescription?.toString() == s } }
    private fun until(what: String, ms: Long = 25_000, f: () -> Boolean) { val end = SystemClock.uptimeMillis() + ms; while (!f()) { check(SystemClock.uptimeMillis() < end) { snap("r_fail"); "no $what among " + all(ui.rootInActiveWindow).mapNotNull { it.text ?: it.contentDescription }.take(30) }; SystemClock.sleep(150) } }
    private fun press(s: String) { until(s) { find(s) != null }; var n = find(s); while (n != null && !n.isClickable) n = n.parent; n!!.performAction(AccessibilityNodeInfo.ACTION_CLICK); SystemClock.sleep(900) }
    private fun snap(n: String) { SystemClock.sleep(600); shell("screencap -p /data/local/tmp/tour/$n.png") }
    private fun open(c: Class<*>) = ins.startActivitySync(Intent(app, c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).also { SystemClock.sleep(1500) }

    @Test fun takePictures() {
        val dir = File("/sdcard/Movies/ZDemo")
        Assume.assumeTrue(File(dir, "Evening at the lake.mp4").exists())
        shell("mkdir -p /data/local/tmp/tour")
        app.library.refresh()
        fun demo(n: String) = (app.library.videos.value.orEmpty() + app.library.music.value.orEmpty()).firstOrNull { it.path.endsWith("/ZDemo/$n") }
        until("demo in library") { demo("Evening at the lake.mp4") != null && demo("John Newton - Amazing Grace.mp3") != null }
        val known = app.db.allProgress().keys
        val turn = app.prefs.rotation; val resume = app.prefs.resumeMode; val every = app.prefs.lyrAll; val ask = app.prefs.askSleep; val sort = app.prefs.listSort to app.prefs.listDesc; val layout = app.prefs.layout
        val had = app.db.playlistPaths(Db.FAVORITES).toSet()
        // Only the made-up titles show: the owner's favorites and films are put aside and brought back afterwards.
        fun films() = app.library.videos.value.orEmpty().filter { "/ZDemo/films/" in it.path }.sortedBy { it.name }
        until("demo films") { films().size == 5 }
        val favorites = app.db.playlistPaths(Db.FAVORITES)
        val added = (films().take(3).map { it.path } + listOf("Amazing Grace", "Bohemian Rhapsody", "Here Comes the Sun", "Hotel California").map { t -> app.library.music.value!!.first { "/ZDemo/" in it.path && t in it.name }.path })
        val yes = app.prefs.movieYes; val no = app.prefs.movieNo
        var tv: FakeTv? = null; var screen: android.app.Activity? = null
        try {
            on { app.prefs.resumeMode = 2; app.prefs.askSleep = false; app.prefs.lyrAll = true; app.prefs.layout = 0; app.prefs.listSort = 0; app.prefs.listDesc = true; app.prefs.rotation = 2 }

            on { hub.play(listOf(demo("Evening at the lake.mp4")!!), 0) }; screen = open(PlayerActivity::class.java)
            until("subtitle") { hub.external != null }; on { hub.pause(); hub.seekTo(24_000) }; SystemClock.sleep(1500)
            if (find("Lock controls") == null) { shell("input tap 800 250"); SystemClock.sleep(800) }
            snap("r_player"); screen.finish(); on { hub.stop(); app.prefs.rotation = turn }

            val fake = FakeTv(ins.context.assets.open("tv.p12")); tv = fake
            on { hub.play(listOf(demo("Evening at the lake.mp4")!!), 0) }; screen = open(PlayerActivity::class.java)
            on { hub.castTo(Device("t", "Living Room TV", "", "127.0.0.1", fake.port)) }
            until("casting") { fake.state == "PLAYING" }; on { hub.seekTo(8_000) }; SystemClock.sleep(2500); snap("r_cast")
            on { hub.stopCasting() }; screen.finish(); on { hub.stop() }

            screen = open(MainActivity::class.java); on { (screen as MainActivity).nav.go(Screen.Channels) }; until("channels") { find("Everything") != null }; SystemClock.sleep(6000); snap("r_stream"); screen.finish()

            on { app.prefs.movieYes = films().joinToString("\n") { it.key }; app.prefs.movieNo = app.library.videos.value.orEmpty().filter { "/ZDemo/films/" !in it.path }.joinToString("\n") { it.key } }
            screen = open(MainActivity::class.java); on { (screen as MainActivity).nav.go(Screen.Movies) }; SystemClock.sleep(3500); snap("r_movies"); screen.finish()

            app.db.removeFromPlaylist(Db.FAVORITES, favorites); app.db.addToPlaylist(Db.FAVORITES, added)
            screen = open(MainActivity::class.java); press("Playlist"); press("My Favorites"); SystemClock.sleep(2500); snap("r_favorites")
            on { hub.play(listOf(demo("John Newton - Amazing Grace.mp3")!!), 0); (screen as MainActivity).nav.go(Screen.NowPlaying) }; SystemClock.sleep(1500)
            if (find("Lyrics options") == null) press("Lyrics")
            on { hub.seekTo(44_500) }; SystemClock.sleep(1200); snap("r_lyrics")
        } finally {
            app.db.removeFromPlaylist(Db.FAVORITES, added); app.db.removeFromPlaylist(Db.FAVORITES, favorites); app.db.addToPlaylist(Db.FAVORITES, favorites)
            on { app.prefs.movieYes = yes; app.prefs.movieNo = no }
            on { hub.stop(); app.prefs.rotation = turn; app.prefs.resumeMode = resume; app.prefs.lyrAll = every; app.prefs.askSleep = ask; app.prefs.listSort = sort.first; app.prefs.listDesc = sort.second; app.prefs.layout = layout; screen?.finish() }
            tv?.close(); SystemClock.sleep(300); app.db.allProgress().keys.filter { it !in known }.forEach { app.db.removeProgress(it) }
        }
    }
}
