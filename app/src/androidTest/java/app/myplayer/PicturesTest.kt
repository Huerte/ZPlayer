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
import app.myplayer.data.Progress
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

    private companion object {
        const val HERO = "Spider-Man Brand New Day (2026)"
        const val AT = 6_900_000L
        /** Seconds into each film. */
        val WATCHED = mapOf("Dune" to 8100, "Pirates" to 2590, "Blade Runner" to 5400, "Oppenheimer" to 6720, "Batman" to 2100, "Doomsday" to 277)
    }

    @Test fun takePictures() {
        val dir = File("/sdcard/Movies/ZDemo")
        Assume.assumeTrue(File(dir, "$HERO.mp4").exists())
        shell("mkdir -p /data/local/tmp/tour")
        app.library.refresh()
        fun demo(n: String) = (app.library.videos.value.orEmpty() + app.library.music.value.orEmpty()).firstOrNull { it.path.endsWith("/ZDemo/$n") }
        fun song(t: String) = demo("Songs/$t.mp3")
        until("demo in library", 60_000) { demo("$HERO.mp4") != null && song("John Newton - Amazing Grace") != null && song("Queen - Bohemian Rhapsody") != null }
        val known = app.db.allProgress().keys
        val turn = app.prefs.rotation; val resume = app.prefs.resumeMode; val every = app.prefs.lyrAll; val ask = app.prefs.askSleep; val sort = app.prefs.listSort to app.prefs.listDesc; val layout = app.prefs.layout
        val had = app.db.playlistPaths(Db.FAVORITES).toSet()
        // Only the demo files show: the owner's favorites, films and songs are put aside and brought back afterwards.
        fun films() = app.library.videos.value.orEmpty().filter { "/ZDemo/films/" in it.path }.sortedBy { it.name }
        until("demo films") { films().size == 6 }
        val favorites = app.db.playlistPaths(Db.FAVORITES)
        val added = (films().filter { "Dune" in it.name || "Pirates" in it.name || "Doomsday" in it.name }.map { it.path } + listOf("John Newton - Amazing Grace", "Eagles - Hotel California", "The Beatles - Here Comes the Sun", "Queen - Bohemian Rhapsody").map { song(it)!!.path })
        val yes = app.prefs.movieYes; val no = app.prefs.movieNo
        val hide = app.library.music.value.orEmpty().filter { "/ZDemo/" !in it.path }.map { it.folder }.toSet() - app.db.hidden()
        val by = app.prefs.sort to app.prefs.sortDesc
        // A stray touch during a run can move or resize the subtitle, so the pictures use the usual ones.
        val sub = app.prefs.subSize to app.prefs.subPosition; val ratio = app.prefs.ratio; val remember = app.prefs.rememberRatio
        android.util.Log.i("PlaybackTest", "subtitle size ${sub.first}, position ${sub.second}, ratio $ratio, remember $remember")
        var tv: FakeTv? = null; var screen: android.app.Activity? = null
        try {
            on { app.prefs.resumeMode = 2; app.prefs.askSleep = false; app.prefs.lyrAll = true; app.prefs.layout = 0; app.prefs.listSort = 2; app.prefs.listDesc = true; app.prefs.sort = 1; app.prefs.sortDesc = true }

            on { app.prefs.subSize = 20f; app.prefs.subPosition = 0.04f; app.prefs.rememberRatio = true }

            // The video, wide and then upright, at the moment the Hulk stands up to Spider-Man.
            for ((turned, name) in listOf(2 to "r_player", 3 to "r_portrait")) {
                on { app.prefs.rotation = turned; app.prefs.ratio = if (turned == 2) 1 else 0; hub.play(listOf(demo("$HERO.mp4")!!), 0) }; screen = open(PlayerActivity::class.java)
                until("subtitle") { hub.external != null }; on { hub.pause(); hub.seekTo(AT) }; SystemClock.sleep(6000)
                if (find("Lock controls") == null) { val size = app.resources.displayMetrics; shell("input tap ${if (turned == 2) size.heightPixels.coerceAtLeast(size.widthPixels) / 2 else size.widthPixels.coerceAtMost(size.heightPixels) / 2} 500"); SystemClock.sleep(800) }
                snap(name); screen.finish(); on { hub.stop() }; SystemClock.sleep(800)
            }
            on { app.prefs.rotation = turn }

            val fake = FakeTv(ins.context.assets.open("tv.p12")); tv = fake; fake.duration = 8700.0
            on { hub.play(listOf(demo("cast/$HERO.mp4")!!), 0) }; screen = open(PlayerActivity::class.java)
            on { hub.castTo(Device("t", "Living Room TV", "", "127.0.0.1", fake.port)) }
            until("casting") { fake.state == "PLAYING" }; on { hub.seekTo(AT) }; SystemClock.sleep(2500); snap("r_cast")
            on { hub.stopCasting() }; screen.finish(); on { hub.stop() }

            screen = open(MainActivity::class.java); on { (screen as MainActivity).nav.go(Screen.Channels) }; until("channels") { find("Everything") != null }; SystemClock.sleep(6000); snap("r_stream"); screen.finish()

            on { app.prefs.movieYes = films().joinToString("\n") { it.key }; app.prefs.movieNo = app.library.videos.value.orEmpty().filter { "/ZDemo/films/" !in it.path }.joinToString("\n") { it.key } }
            // How far each film was watched, up to the moment of its still.
            films().forEach { m ->
                val at = WATCHED.entries.first { it.key in m.name }.value * 1000L
                app.db.saveProgress(Progress(m.key, m.uri.toString(), m.title, at, m.duration, System.currentTimeMillis(), false))
            }
            screen = open(MainActivity::class.java); on { (screen as MainActivity).nav.go(Screen.Movies) }; SystemClock.sleep(3500); snap("r_movies"); screen.finish()

            hide.forEach { app.db.setHidden(it, true) }
            screen = open(MainActivity::class.java); press("Music"); on { hub.play(listOf(song("Queen - Bohemian Rhapsody")!!), 0) }; SystemClock.sleep(1500); on { hub.seekTo(61_000); hub.pause() }; SystemClock.sleep(2000); snap("r_music"); on { hub.stop() }; screen.finish()

            app.db.removeFromPlaylist(Db.FAVORITES, favorites); app.db.addToPlaylist(Db.FAVORITES, added)
            screen = open(MainActivity::class.java); press("Playlist"); press("My Favorites"); SystemClock.sleep(2500); snap("r_favorites")
            on { hub.play(listOf(song("John Newton - Amazing Grace")!!), 0); (screen as MainActivity).nav.go(Screen.NowPlaying) }; SystemClock.sleep(1500)
            if (find("Lyrics options") == null) press("Lyrics")
            on { hub.seekTo(44_500) }; SystemClock.sleep(1200); snap("r_lyrics")
        } finally {
            on { app.prefs.subSize = sub.first; app.prefs.subPosition = sub.second; app.prefs.ratio = ratio; app.prefs.rememberRatio = remember }
            app.db.removeFromPlaylist(Db.FAVORITES, added); app.db.removeFromPlaylist(Db.FAVORITES, favorites); app.db.addToPlaylist(Db.FAVORITES, favorites)
            on { app.prefs.movieYes = yes; app.prefs.movieNo = no; app.prefs.sort = by.first; app.prefs.sortDesc = by.second }
            hide.forEach { app.db.setHidden(it, false) }
            on { hub.stop(); app.prefs.rotation = turn; app.prefs.resumeMode = resume; app.prefs.lyrAll = every; app.prefs.askSleep = ask; app.prefs.listSort = sort.first; app.prefs.listDesc = sort.second; app.prefs.layout = layout; screen?.finish() }
            tv?.close(); SystemClock.sleep(300); app.db.allProgress().keys.filter { it !in known }.forEach { app.db.removeProgress(it) }
        }
    }
}
