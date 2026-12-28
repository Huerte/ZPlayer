// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.myplayer.data.Library
import app.myplayer.data.Media
import app.myplayer.ui.Screen.NowPlaying
import app.myplayer.data.Db
import app.myplayer.ui.arranged
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Presses the app's own buttons by name and saves a picture of every screen in the app's tour folder. */
@RunWith(AndroidJUnit4::class)
class TourTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ui = ins.uiAutomation
    private val app = App.get(ins.targetContext)
    private val out = File(app.getExternalFilesDir(null), "tour").apply { mkdirs() }
    private var screen: android.app.Activity? = null

    private fun <T> on(f: () -> T): T { var r: Result<T>? = null; ins.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun all(n: AccessibilityNodeInfo?): Sequence<AccessibilityNodeInfo> = if (n == null) emptySequence() else sequenceOf(n) + (0 until n.childCount).asSequence().flatMap { all(n.getChild(it)) }
    private fun nodes() = ui.run { serviceInfo = serviceInfo; rootInActiveWindow }?.takeIf { it.packageName == app.packageName }.let { all(it) }
    private fun AccessibilityNodeInfo.isCalled(s: String) = text?.toString() == s || contentDescription?.toString() == s || (s.endsWith("*") && (text ?: contentDescription ?: "").startsWith(s.dropLast(1)))
    private fun <T : Any> until(what: String, ms: Long = 6000, f: () -> T?): T { val end = SystemClock.uptimeMillis() + ms; while (true) { f()?.let { return it }; if (SystemClock.uptimeMillis() > end) { snap("failed"); fail("no $what; on screen: " + nodes().mapNotNull { it.text ?: it.contentDescription }.take(40).toList()) }; SystemClock.sleep(80) } }
    private fun see(s: String, ms: Long = 6000) = until("\"$s\"", ms) { nodes().firstOrNull { it.isCalled(s) } }
    private fun press(s: String, last: Boolean = false, ms: Long = 6000) {
        val begin = SystemClock.uptimeMillis()
        val n = until("\"$s\"", ms) { if (SystemClock.uptimeMillis() - begin > 3000 && nodes().none { it.isCalled(s) }) { nodes().filter { it.isScrollable }.let { all -> all.firstOrNull { val b = android.graphics.Rect(); it.getBoundsInScreen(b); b.width() > b.height() * 3 && it.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD) } ?: all.lastOrNull() }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); SystemClock.sleep(350) }; nodes().filter { it.isCalled(s) }.toList().let { if (last) it.lastOrNull() else it.firstOrNull() } }
        var c: AccessibilityNodeInfo? = n
        while (c != null && !c.isClickable) c = c.parent
        val target = c ?: n
        if (!target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            // Some rows sit half under the edge. A real tap in their middle works like a finger.
            target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id); SystemClock.sleep(400)
            val r = android.graphics.Rect(); until("\"$s\"") { nodes().firstOrNull { it.isCalled(s) } }.getBoundsInScreen(r)
            shell("input tap ${r.centerX()} ${r.centerY()}")
        }
        SystemClock.sleep(450)
    }
    private fun type(s: String) { until("text field") { nodes().firstOrNull { it.isEditable } }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, s) }); SystemClock.sleep(300) }
    private fun back() { ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK); SystemClock.sleep(500) }
    private fun snap(name: String) { SystemClock.sleep(350); shell("screencap -p /data/local/tmp/tour/$name.png") }
    private fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(c)).use { it.readBytes().decodeToString() }

    private var theme = 0; private var folders = false; private var layout = 0; private var turn = 0; private var place = 0f; private var order = 0 to true; private var known = emptySet<String>()
    @Before fun keep() { app.hub; shell("mkdir -p /data/local/tmp/tour"); known = app.db.allProgress().keys; theme = app.prefs.theme; folders = app.prefs.folderView; layout = app.prefs.layout; turn = app.prefs.rotation; place = app.prefs.subPosition; order = app.prefs.sort to app.prefs.sortDesc; on { app.prefs.rotation = 2; app.prefs.sort = 0; app.prefs.sortDesc = false } }
    @After fun close() { on { app.prefs.theme = theme; app.prefs.folderView = folders; app.prefs.layout = layout; app.prefs.rotation = turn; app.prefs.subPosition = place; app.prefs.sort = order.first; app.prefs.sortDesc = order.second; app.hub.stop(); screen?.finish() }; SystemClock.sleep(300); app.db.allProgress().keys.filter { it !in known }.forEach { app.db.removeProgress(it) } }

    private fun player(name: String = "01_h264_aac.mp4") {
        screen = ins.startActivitySync(Intent(app, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.fromFile(File("/sdcard/Movies/PlayerTest", name))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        SystemClock.sleep(2000)
        on { app.hub.pause(); app.hub.seekTo(3000) }
        if (nodes().none { it.isCalled("More tools") || it.isCalled("Fewer tools") }) { ins.sendPointerSync(tap(0)); ins.sendPointerSync(tap(1)) }
        SystemClock.sleep(900)
    }
    private fun showControls() { if (nodes().none { it.isCalled("More tools") || it.isCalled("Fewer tools") }) { ins.sendPointerSync(tap(0)); ins.sendPointerSync(tap(1)); SystemClock.sleep(700) } }
    private fun tap(a: Int) = SystemClock.uptimeMillis().let { android.view.MotionEvent.obtain(it, it, a, 700f, 330f, 0) }
    private fun home() { screen = ins.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); on { screen!!.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }; SystemClock.sleep(1500) }

    @Test fun playerPanels() {
        player(); snap("p01_controls"); press("More tools"); snap("p02_tools")
        press("Subtitle"); snap("p03_subtitle"); press("Subtitle style"); snap("p04_style"); back(); press("Current subtitle*"); snap("p05_select"); back(); press("Open file"); SystemClock.sleep(500); snap("p07_files"); see("Video's folder"); press("Close"); press("Online download"); see("Check video length"); snap("p07b_search"); press("Back", last = true); press("Subtitle delay*"); snap("p06_delay")
        fun late() = on { app.hub.subtitleDelay }
        val from = late()
        press("Subtitles later"); assertEquals("one tap is a tenth of a second", from + 100, late()); press("Subtitles sooner"); assertEquals(from, late())
        box("Subtitles later").let { touch(it.exactCenterX(), it.exactCenterY(), it.exactCenterX(), it.exactCenterY(), hold = 2500, steps = 1) }; assertTrue("holding adds quickly: ${late() - from}", late() - from in 1500..4500)
        box("Subtitles sooner").let { touch(it.exactCenterX(), it.exactCenterY(), it.exactCenterX(), it.exactCenterY(), hold = 1500, steps = 1) }; assertTrue(late() - from < 3000)
        box("Subtitle delay in seconds").let { shell("input tap ${it.centerX()} ${it.centerY()}") }; SystemClock.sleep(1500); snap("p06_typing"); shell("input text -1.5"); SystemClock.sleep(500); assertEquals("typed seconds count at once", -1500L, late()); touch(400f, 100f, 400f, 100f, steps = 1); SystemClock.sleep(700); see("Subtitles later"); snap("p06_typed")
        box("Subtitle delay in seconds").let { touch(it.exactCenterX(), it.exactCenterY(), it.exactCenterX(), it.exactCenterY(), steps = 1) }; SystemClock.sleep(1200); assertTrue("typing", nodes().none { it.isCalled("Subtitles later") }); back(); SystemClock.sleep(500); see("Subtitles later")
        type("0"); assertEquals(0L, late())
        box("Subtitles later").let { touch(it.exactCenterX(), it.top - 6f, it.exactCenterX(), it.top - 6f, steps = 1) }; SystemClock.sleep(500); see("Subtitles sooner") // a near miss
        touch(400f, 300f, 400f, 300f, steps = 1); SystemClock.sleep(700); assertTrue("closed", nodes().none { it.isCalled("Subtitles later") }); showControls(); press("Cast"); SystemClock.sleep(1500); snap("p08_cast"); press("Back", last = true)
    }
    @Test fun playerMore() {
        player(); press("More"); snap("m01_more")
        press("Audio Track"); snap("m02_audio"); back(); press("Timer"); snap("m03_timer"); back(); press("Equalizer"); snap("m04_eq"); back(); press("Bookmark"); snap("m05_bookmark"); back(); press("Ratio"); snap("m06_ratio"); press("16:9"); back(); press("Color Filter"); snap("m07_filter"); back(); press("Properties"); snap("m08_info"); back(); back()
    }
    @Test fun playerOther() {
        player(); press("Playing queue"); snap("o01_queue"); back()
        on { app.hub.pause() }; ins.sendPointerSync(tap(0)); ins.sendPointerSync(tap(1)); SystemClock.sleep(600)
        press("Speed", last = true); snap("o02_speed"); press("2x"); assertEquals(2f, on { app.hub.speed }); press("1x"); press("Advanced settings"); snap("o03_advanced"); back(); back()
    }
    @Test fun downloadsASubtitle() {
        player(); press("Subtitle"); press("Online download"); snap("d01_online"); type("big buck bunny"); press("Search")
        see("Download", 25_000); snap("d02_results"); press("Download")
        see("Downloaded", 20_000); snap("d03_done")
        assertTrue("${on { app.hub.external?.name }}", on { app.hub.external!!.lines.size > 0 && app.hub.external!!.uri.contains("subtitles/") })
        on { app.hub.selectText(null) }
    }
    @Test fun homeScreens() {
        on { app.prefs.folderView = false; app.prefs.layout = 0 }
        home(); snap("h01_home"); press("More"); snap("h02_menu"); back(); press("Sort"); snap("h03_sort"); press("CANCEL"); press("More about 01_h264_aac.mp4"); snap("h04_video_menu"); press("Properties"); snap("h05_info"); press("CLOSE")
        press("Change layout"); snap("h06_grid"); press("Change layout"); snap("h07_titles"); press("Change layout")
        press("All Folders"); snap("h08_folders"); press("More about PlayerTest"); snap("h09_folder_menu"); back(); press("PlayerTest"); snap("h10_folder"); back(); press("Browse files"); snap("h11_directories")
    }
    @Test fun musicAndSettings() {
        home(); press("Music"); snap("s01_music"); press("FOLDERS"); snap("s02_music_folders"); press("Playlist"); snap("s03_playlist"); press("Video"); press("More"); press("Settings"); snap("s04_settings")
        press("Video*"); snap("s05_video"); back(); press("Subtitle*"); snap("s06_subtitle"); back(); press("About*"); see("Buy me a coffee"); snap("s09_about"); back(); press("Theme*"); snap("s07_theme"); press("Light"); back(); back(); snap("s08_light")
    }
    /** The upright player and the cast panel, where room is tightest. */
    @Test fun uprightPlayer() {
        player(); press("Cast"); SystemClock.sleep(1500); snap("u01_cast"); back()
        on { screen!!.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }; SystemClock.sleep(2000); showControls(); snap("u02_upright")
        fun box(name: String) = android.graphics.Rect().also { see(name).getBoundsInScreen(it) }
        assertEquals("play is in the middle", 360f, box("Play").exactCenterX(), 6f)
        if (nodes().none { it.isCalled("Fewer tools") }) press("More tools"); snap("u03_tools"); press("Fewer tools"); press("Cast"); SystemClock.sleep(1500); snap("u04_cast"); back(); showControls(); press("Subtitle"); snap("u05_subtitle")
    }

    /** Every main screen with very large text. The pictures show whether anything is cut off or overlaps. */
    @Test fun largeText() {
        App.textScale = 1.5f; on { app.prefs.folderView = false; app.prefs.layout = 0 }
        try {
            home(); snap("l01_home"); press("More about 01_h264_aac.mp4"); snap("l02_menu"); back(); press("All Folders"); snap("l03_folders"); press("All Videos"); press("Network Stream"); see("Everything", 25_000); SystemClock.sleep(3000); snap("l04_channels"); back()
            press("Music"); snap("l05_music"); press("Bitiw"); SystemClock.sleep(800); see("Playing queue"); snap("l06_now"); press("Playing queue"); snap("l07_queue"); back(); back(); press("Stop"); press("Playlist"); snap("l08_playlist"); press("Video"); press("More"); press("Settings"); snap("l09_settings"); press("Video*"); snap("l10_video"); back(); back()
            on { app.hub.stop() }; screen?.finish(); player(); snap("l11_player"); press("More tools"); snap("l12_tools"); press("More"); snap("l13_more"); back(); showControls(); press("Subtitle"); snap("l14_subtitle"); press("Subtitle style"); snap("l15_style")
        } finally { App.textScale = 0f }
    }
    @Test fun channels() {
        val order = on { app.prefs.streamSort }
        home(); press("Network Stream"); see("Everything", 25_000); SystemClock.sleep(3500); snap("c01_channels")
        press("Sort"); snap("c02_order"); press("Country"); SystemClock.sleep(2500); snap("c03_by_country"); press("All countries"); snap("c04_countries"); type("phil"); SystemClock.sleep(500); press("Philippines"); SystemClock.sleep(1500); snap("c05_country"); press("News"); SystemClock.sleep(1000); snap("c05b_both"); press("Clear"); see("All countries"); press("RECENT"); SystemClock.sleep(1200); snap("c08_recent"); press("FAVORITES"); SystemClock.sleep(1200); snap("c09_favorites"); press("ALL")
        press("Search channels"); type("al jazeera"); SystemClock.sleep(1500); snap("c06_search"); press("Al Jazeera*"); SystemClock.sleep(6000); snap("c07_playing")
        on { app.prefs.streamSort = order }
    }
    @Test fun ownPlaylist() {
        home(); press("Network Stream"); see("Everything", 25_000); press("MINE"); SystemClock.sleep(800); snap("c10_mine"); press(if (on { app.channels.lists.isEmpty() }) "Add my channels" else "+ Add"); snap("c10_add"); press("With a login"); snap("c11_login"); press("CANCEL"); press("More"); press("Open a link"); snap("c12_url")
    }

    // Touches, done with a real finger path
    private fun touch(x: Float, y: Float, toX: Float, toY: Float, hold: Long = 0, steps: Int = 24, before: Long = 0) {
        val t = SystemClock.uptimeMillis()
        fun e(a: Int, px: Float, py: Float) { val sent = ui.injectInputEvent(android.view.MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, px, py, 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }, true) }
        e(0, x, y); SystemClock.sleep(before)
        for (i in 1..steps) { e(2, x + (toX - x) * i / steps, y + (toY - y) * i / steps); SystemClock.sleep(12) }
        SystemClock.sleep(hold); e(1, toX, toY); SystemClock.sleep(350)
    }
    private fun box(s: String) = android.graphics.Rect().also { see(s).getBoundsInScreen(it) }

    private fun songs() = on { app.library.music.value.orEmpty() }.filter { it.duration > 0 }.take(5)
    @Test fun musicQueueAndLyrics() {
        home(); until("songs", 15_000) { songs().ifEmpty { null } }
        val list = songs(); val loud = app.getSystemService(android.media.AudioManager::class.java); val was = loud.getStreamVolume(3)
        val eq = on { Triple(app.prefs.eqOn, app.prefs.reverb, app.prefs.repeat) }
        try {
            loud.setStreamVolume(3, 0, 0)
            on { app.hub.play(list, 0); (screen as MainActivity).nav.go(NowPlaying) }; SystemClock.sleep(1200); snap("q01_now")
            press("Playing queue"); snap("q02_queue")
            val names = { on { app.hub.queue.map { it.title } } }
            val a = box("Move ${list[1].title}"); val c = box("Move ${list[3].title}")
            touch(a.exactCenterX(), a.exactCenterY(), a.exactCenterX(), c.exactCenterY() + 6); snap("q03_dragged")
            assertEquals("drag down", list[1].title, names()[3]); assertEquals("still playing the first", list[0].title, on { app.hub.current!!.title })
            val d = box("Move ${list[1].title}"); val top = box("Move ${list[0].title}")
            touch(d.exactCenterX(), d.exactCenterY(), d.exactCenterX(), top.exactCenterY() - 6); assertEquals("drag up", list[1].title, names()[0]); assertEquals(1, on { app.hub.index })
            press("Sort queue"); press("Z to A"); assertEquals(names().sortedWith { x, y -> Library.natural(y, x) }, names()); press("Sort queue"); press("A to Z"); press("Sort queue"); press("Mix"); assertEquals(list.map { it.title }.toSet(), names().toSet()); back()
            on { app.prefs.eqOn = true; app.prefs.reverb = 5; app.hub.effects.apply() }; val f = app.hub.effects.room.frames; SystemClock.sleep(1500); assertTrue("the song runs through the reverb", app.hub.effects.room.frames > f + 20_000 && app.hub.effects.room.preset == 5)
            press("Lyrics"); snap("q04_no_lyrics")
            if (nodes().any { it.isCalled("Find lyrics") }) { press("Find lyrics"); until("results", 30_000) { nodes().firstOrNull { it.text?.contains("Follows the song") == true || it.text?.contains("Text only") == true || it.isCalled("Nothing found*") } }; snap("q05_choose") }
        } finally { on { app.prefs.eqOn = eq.first; app.prefs.reverb = eq.second; app.prefs.repeat = eq.third; app.hub.effects.apply() }; loud.setStreamVolume(3, was, 0) }
    }

    @Test fun karaoke() {
        home(); until("songs", 15_000) { songs().ifEmpty { null } }
        val m = on { app.library.music.value.orEmpty() }.first { x -> listOf("Imagine", "Creep", "Surprises", "Somewhere").any { it in x.title } && app.lyrics.saved(x) == null }
        val full = app.prefs.lyrAll; on { app.prefs.lyrAll = false }
        org.junit.Assume.assumeTrue("the owner already chose lyrics", app.lyrics.saved(m) == null)
        val loud = app.getSystemService(android.media.AudioManager::class.java); val was = loud.getStreamVolume(3)
        try {
            loud.setStreamVolume(3, 0, 0)
            on { app.hub.play(listOf(m), 0); (screen as MainActivity).nav.go(NowPlaying) }; SystemClock.sleep(800)
            press("Lyrics"); press("Find lyrics"); press("Close panel"); assertTrue("the arrow closes it", nodes().none { it.isCalled("Choose lyrics") })
            fun results() { until("results", 40_000) { nodes().firstOrNull { it.text?.contains("Follows the song") == true } }; SystemClock.sleep(700) }
            press("Find lyrics"); results(); touch(300f, 950f, 300f, 1500f, steps = 12); SystemClock.sleep(600); assertTrue("pulling the results down closes it", nodes().none { it.isCalled("Choose lyrics") })
            press("Find lyrics"); results(); val head = box("Choose lyrics"); touch(300f, head.exactCenterY(), 300f, head.exactCenterY() + 900, steps = 14); SystemClock.sleep(500); snap("k00_pulled"); assertTrue("pulling down closes it", nodes().none { it.isCalled("Choose lyrics") })
            press("Find lyrics"); until("timed lyrics", 40_000) { nodes().firstOrNull { it.text?.contains("Follows the song") == true } }; snap("k01_choose")
            val row = until("row") { nodes().firstOrNull { it.text?.contains("Follows the song") == true } }; val r = android.graphics.Rect().also(row::getBoundsInScreen); shell("input tap ${r.centerX()} ${r.centerY()}"); SystemClock.sleep(900)
            val l = app.lyrics.saved(m)!!; assertTrue(l.synced); val i = l.lines.indexOfFirst { it.text.isNotEmpty() } + 2
            snap("k02_start"); on { app.hub.seekTo(l.lines[i].at + 300) }; SystemClock.sleep(900); see(l.lines[i].text); snap("k03_line")
            press(l.lines[i + 1].text.ifEmpty { l.lines[i + 2].text }); assertTrue("tapping a line jumps to it", on { app.hub.position } >= l.lines[i + 1].at - 50); snap("k04_next")
            press("Lyrics options"); repeat(3) { press("Lyrics later") }; press("Lyrics sooner"); assertEquals(400L, app.lyrics.saved(m)!!.shift); see("+0.4s"); snap("k05_options"); press("+0.4s"); assertEquals(0L, app.lyrics.saved(m)!!.shift)
            press("All lines"); assertTrue(on { app.prefs.lyrAll }); back(); SystemClock.sleep(900); snap("k06_all")
            press("Hide player buttons"); snap("k07_small"); val gone = nodes().toList(); assertTrue("buttons are away, words stay", gone.none { it.isCalled("Next") } && gone.any { it.isCalled(l.lines[i + 2].text) || it.isCalled(l.lines[i + 1].text) }); press("Pause"); assertFalse(on { app.hub.wantsPlay }); press("Play"); press("Show player buttons"); see("Next")
            press("Lyrics options"); press("One line at a time"); touch(300f, 1450f, 300f, 1450f); assertTrue("a tap beside the menu closes it", nodes().none { it.isCalled("All lines") }); see("Next"); touch(360f, 330f, 360f, 640f); snap("k08_small"); assertTrue("pulling down puts the buttons away", nodes().none { it.isCalled("Next") }); touch(360f, 800f, 360f, 480f); see("Next"); press("Hide player buttons"); back(); see("Next")
            fun line() = box("Hide player buttons").let { it.exactCenterX() to it.exactCenterY() }
            line().let { (x, y) -> touch(x, y, x, y + 60, steps = 20) }; SystemClock.sleep(600); see("Next"); see("Hide player buttons")
            line().let { (x, y) -> touch(x, y, x, y + 420, steps = 20) }; SystemClock.sleep(700); assertTrue("dragging the line down puts the buttons away", nodes().none { it.isCalled("Next") }); snap("k10_dragged")
            box("Pause").let { touch(200f, it.exactCenterY(), 200f, it.exactCenterY() - 420, steps = 20) }; SystemClock.sleep(700); see("Next"); snap("k11_back")
            press("Lyrics options"); press("Color, size and font"); snap("k09_style"); press("Back to lyrics options"); press("Wrong lyrics? Choose others"); see("Choose lyrics"); press("Close panel"); see("Lyrics options"); press("Lyrics"); assertTrue(nodes().none { it.isCalled("Lyrics options") })
        } finally { on { app.prefs.lyrAll = full }; app.lyrics.remove(m); loud.setStreamVolume(3, was, 0) }
    }

    @Test fun movies() {
        val yes = app.prefs.movieYes; val no = app.prefs.movieNo
        try {
            on { app.prefs.folderView = false; app.prefs.layout = 0 }; home(); snap("v01_home"); press("Movies"); snap("v02_movies")
            val names = nodes().mapNotNull { it.text?.toString() }.toList(); android.util.Log.i("PlaybackTest", "movies: ${names.drop(1)}")
            assertTrue(names.none { it.startsWith("01_h264") }); back()
            press("More about 01_h264_aac.mp4"); snap("v03_menu"); press("Add to Movies"); press("Movies"); see("01_h264_aac.mp4"); press("More about 01_h264_aac.mp4"); press("Remove from Movies"); SystemClock.sleep(500)
            assertTrue(nodes().none { it.isCalled("01_h264_aac.mp4") })
        } finally { on { app.prefs.movieYes = yes; app.prefs.movieNo = no } }
    }

    // Trash and the private folder, only ever with a copy of the test clip
    private val dir = File("/sdcard/Movies/PlayerTest")
    private fun copyOfClip(name: String) = File(dir, name).also { it.writeBytes(File(dir, "01_h264_aac.mp4").readBytes() + byteArrayOf(0, 0, 0, 9, 'f'.code.toByte(), 'r'.code.toByte(), 'e'.code.toByte(), 'e'.code.toByte(), 1)) }
    private fun hash(f: File) = java.security.MessageDigest.getInstance("SHA-256").digest(f.readBytes()).toList()
    private fun asMedia(f: File) = Media(Uri.fromFile(f), f.path, f.name, f.length(), 20_000, f.lastModified(), false)

    @Test fun favorites() {
        val db = app.db; val had = db.playlistPaths(Db.FAVORITES).toSet(); val sort = on { app.prefs.listSort to app.prefs.listDesc }; home(); until("library", 15_000) { app.library.music.value?.ifEmpty { null } }
        val v = app.library.videos.value!!.filter { it.path !in had && it.duration > 0 }.take(3); val m = app.library.music.value!!.filter { it.path !in had }.take(3); val mine = v + m
        try {
            db.addToPlaylist(Db.FAVORITES, mine.map { it.path }); on { app.prefs.layout = 0; app.prefs.listSort = 0; app.prefs.listDesc = true }
            press("Playlist"); press("My Favorites"); snap("f01_all"); see(m.last().label)
            press("Music *"); SystemClock.sleep(300); assertTrue(nodes().none { it.isCalled(v.last().name) }); see(m.last().label); snap("f02_music"); press("Videos *"); see(v.last().name); assertTrue(nodes().none { it.isCalled(m.last().label) }); press("All *")
            press("Search this list"); type(m[0].title.take(12)); SystemClock.sleep(500); see(m[0].label); assertTrue(nodes().none { it.isCalled(v.last().name) }); snap("f03_search"); type("zzzzqq"); see("Nothing here matches."); press("Search this list")
            press("Date added"); press("Size"); press("OK"); assertEquals(3, on { app.prefs.listSort }); snap("f04_size"); on { app.prefs.layout = 1 }; snap("f05_grid"); on { app.prefs.layout = 2 }; snap("f06_text")
            val l = arranged(mine, 3, true); assertEquals(mine.map { it.size }.sortedDescending(), l.map { it.size }); assertEquals(mine.reversed(), arranged(mine, 0, true))
        } finally { db.removeFromPlaylist(Db.FAVORITES, mine.map { it.path }); on { app.prefs.listSort = sort.first; app.prefs.listDesc = sort.second } }
    }
    @Test fun trashAndRename() {
        val f = copyOfClip("zz_trash_test.mp4"); val h = hash(f); val before = app.db.trash().map { it.id }.toSet()
        try {
            assertNull(app.files.rename(asMedia(f), "zz_renamed_test")); val g = File(dir, "zz_renamed_test.mp4"); assertTrue(g.exists() && !f.exists() && hash(g) == h)
            assertNotNull("a taken name is refused", app.files.rename(asMedia(g), "01_h264_aac").also { assertTrue(File(dir, "01_h264_aac.mp4").exists() && g.exists()) })
            assertNull(app.files.trash(listOf(asMedia(g)))); assertFalse(g.exists()); val t = app.db.trash().single { it.id !in before }; assertTrue(File(t.path).exists())
            home(); press("Trash"); see("zz_renamed_test.mp4"); snap("t01_trash"); back()
            copyOfClip("zz_renamed_test.mp4") // the old name is in use again by the time it's restored
            assertNull(app.files.restore(t)); val back = dir.listFiles()!!.filter { it.name.startsWith("zz_renamed_test") }; assertEquals("nothing was overwritten: $back", 2, back.size); assertTrue(back.all { hash(it) == h })
            back.forEach { it.delete() }; copyOfClip("zz_trash_test.mp4"); assertNull(app.files.trash(listOf(asMedia(f)))); val t2 = app.db.trash().single { it.id !in before }; assertNull(app.files.deleteForever(t2)); assertFalse(File(t2.path).exists())
        } finally { app.db.trash().filter { it.id !in before }.forEach { app.files.deleteForever(it) }; dir.listFiles()!!.filter { it.name.startsWith("zz_") }.forEach { it.delete() } }
    }

    @Test fun privateFolder() {
        val v = app.vault; val own = v.hasPin; val home = File("/sdcard/.MyPlayerVault"); val had = home.exists()
        org.junit.Assume.assumeTrue("an older private folder waits for its recovery code", own || !v.needsRecovery)
        val f = copyOfClip("zz_private_test.mp4"); val h = hash(f); val before = home.list().orEmpty().toSet()
        val keys = listOf("vaultKey", "pinHash", "pinSalt", "pinFails", "pinLockedUntil")
        try {
            var code = ""
            if (!own) { code = v.create("2580"); assertFalse(v.checkPin("1111")); assertTrue(v.checkPin("2580")) }
            assertNull(v.lock(asMedia(f)) {}); assertFalse("the original is gone", f.exists())
            val locked = File(home, home.list()!!.single { it !in before && it.endsWith(".mpv") }); assertFalse("it isn't readable as a video", String(locked.readBytes().copyOf(4096), Charsets.ISO_8859_1).contains("ftyp"))
            val m = v.list().single { it.name == "zz_private_test.mp4" }
            on { app.hub.play(listOf(m), 0) }; until("private video plays") { if (on { app.hub.playing && app.hub.position > 500 }) true else null }; on { app.hub.seekTo(12_000) }; until("seeks") { if (on { app.hub.playing && app.hub.position > 12_000 }) true else null }; on { app.hub.stop() }
            if (!own) { assertFalse(v.recover("AAAAA-AAAAA-AAAAA-AAAAA", "1")); assertTrue(v.recover(code.lowercase(), "1357")); assertTrue(v.checkPin("1357")); home(); press("Private"); snap("t02_pin"); back() }
            assertNull(v.unlock(m) {}); assertTrue("comes back unchanged", f.exists() && hash(f) == h); assertFalse(locked.exists())
        } finally {
            f.delete()
            if (!own) { app.prefs.sp.edit().apply { keys.forEach { remove(it) } }.commit(); home.listFiles().orEmpty().filter { it.name !in before }.forEach { it.delete() }; if (!had) home.delete() }
        }
    }

    @Test fun backShrinksThePlayer() {
        home(); val m = Media(Uri.fromFile(File("/sdcard/Movies/PlayerTest/01_h264_aac.mp4")), "/sdcard/Movies/PlayerTest/01_h264_aac.mp4", "01_h264_aac.mp4", 1, 20_000, 0, false)
        on { (screen as MainActivity).playVideo(listOf(m), 0) }; until("playing") { if (on { app.hub.playing }) true else null }; SystemClock.sleep(1500); back(); SystemClock.sleep(1800); snap("b01_floating")
        assertTrue("still playing", on { app.hub.playing && app.hub.floating }); see("Music", 3000)
    }

    /** Closing the floating window ends the video. Nothing of it may stay above the bottom buttons. */
    @Test fun closedWindowLeavesNothing() {
        home(); val m = Media(Uri.fromFile(File("/sdcard/Movies/PlayerTest/01_h264_aac.mp4")), "/sdcard/Movies/PlayerTest/01_h264_aac.mp4", "01_h264_aac.mp4", 1, 20_000, 0, false)
        on { (screen as MainActivity).playVideo(listOf(m), 0) }; until("playing") { if (on { app.hub.playing }) true else null }; SystemClock.sleep(1500); back(); SystemClock.sleep(2000)
        assertTrue("floating", on { app.hub.floating })
        ins.uiAutomation.serviceInfo = ins.uiAutomation.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        SystemClock.sleep(1500) // it glides to its place first
        val r = android.graphics.Rect(); until("the window") { ins.uiAutomation.windows.firstOrNull { it.isInPictureInPictureMode }?.also { it.getBoundsInScreen(r) } }
        // The app's own metrics describe the small window now, so the whole display is asked.
        val d = android.graphics.Point().also { app.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(0).getRealSize(it) }
        shell("input swipe ${r.centerX()} ${r.centerY()} ${d.x / 2} ${d.y * 9 / 10} 1800")
        until("ended for good") { if (on { app.hub.current == null && !app.hub.floating }) true else null }
        SystemClock.sleep(800); snap("b02_closed"); assertTrue("no bar left", nodes().none { it.isCalled("Stop") })
    }

    @Test fun directionIsRemembered() {
        val was = on { app.prefs.rotation }
        try {
            fun lying() = on { screen!!.resources.configuration.orientation } == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            player(); if (!lying()) { showControls(); press("Landscape"); SystemClock.sleep(1500) }
            snap("r01_lying"); showControls(); press("Portrait"); SystemClock.sleep(1500); assertTrue("upright", !lying()); showControls(); snap("r02_upright")
            on { screen!!.finish() }; SystemClock.sleep(1000); player("02_hevc_multi.mkv"); SystemClock.sleep(1500); assertTrue("the next video stays upright", !lying())
            showControls(); press("Landscape"); SystemClock.sleep(1500); assertTrue("lying", lying())
            on { screen!!.finish() }; SystemClock.sleep(1000); player(); SystemClock.sleep(1500); assertTrue("the next video stays lying", lying())
        } finally { on { app.prefs.rotation = was } }
    }

    @Test fun pullingRefreshes() {
        home(); val w = app.resources.displayMetrics.widthPixels / 2f; val h = app.resources.displayMetrics.heightPixels.toFloat()
        fun pull(what: String) { Thread { SystemClock.sleep(1100); snap("f_$what") }.start(); val before = app.library.loads.value; touch(w, h * .4f, w, h * .8f, hold = 300); until("$what reloaded") { if (app.library.loads.value > before) true else null }; SystemClock.sleep(2200) }
        pull("video"); press("Music"); pull("music"); press("Playlist"); pull("playlist"); press("My Favorites"); pull("favorites"); back(); press("Video")
    }

    /** Pictures for the README, with a video drawn for it. Skipped when that isn't on the phone. */
    @Test fun readmePictures() {
        org.junit.Assume.assumeTrue(File("/sdcard/Movies/PlayerTest/Evening at the lake.mp4").exists())
        val was = on { app.prefs.rotation }; on { app.prefs.rotation = 2 }
        try {
            player("Evening at the lake.mp4"); on { app.hub.pause(); app.hub.seekTo(24_000) }; SystemClock.sleep(1500); showControls(); snap("m1_player")
            press("Subtitle"); press("Subtitle delay*"); press("Subtitles later"); press("Subtitles later"); press("Subtitles later"); SystemClock.sleep(900); snap("m2_sync"); on { app.hub.setDelays(0, 0) }; touch(400f, 300f, 400f, 300f, steps = 1); SystemClock.sleep(500)
        } finally { on { app.prefs.rotation = was } }
    }

    @Test fun gestures() {
        player(); on { app.hub.seekTo(2000) }; val w = ins.targetContext.resources.displayMetrics; val wide = maxOf(w.widthPixels, w.heightPixels).toFloat(); val high = minOf(w.widthPixels, w.heightPixels).toFloat()
        val audio = app.getSystemService(android.media.AudioManager::class.java); val was = audio.getStreamVolume(3); val bright = on { app.prefs.brightness }
        try {
            SystemClock.sleep(800); touch(wide * .3f, high * .5f, wide * .6f, high * .5f); assertTrue("swipe seeks: ${on { app.hub.position }}", on { app.hub.position > 5000 })
            audio.setStreamVolume(3, 2, 0); Thread { SystemClock.sleep(900); snap("g01_volume") }.start(); touch(wide * .75f, high * .85f, wide * .75f, high * .12f, hold = 1200); assertTrue("volume went past the maximum: ${on { app.hub.boost }}", on { app.hub.boost > 0 } && audio.getStreamVolume(3) == audio.getStreamMaxVolume(3))
            snap("g01b_after"); touch(wide * .8f, high * .5f, wide * .8f, high * .98f); snap("g01c_down"); touch(wide * .8f, high * .5f, wide * .8f, high * .75f); assertEquals(0, on { app.hub.boost }); assertTrue(audio.getStreamVolume(3) < audio.getStreamMaxVolume(3)); audio.setStreamVolume(3, 0, 0)
            Thread { SystemClock.sleep(600); snap("g02_bright") }.start(); touch(wide * .25f, high * .3f, wide * .25f, high * .6f, hold = 700)
            on { app.hub.seekTo(1000); app.hub.play() }; SystemClock.sleep(700); touch(wide * .5f, high * .5f, wide * .5f, high * .5f, hold = 900, steps = 1); Thread.sleep(200); assertEquals(1f, on { app.hub.player.playbackParameters.speed })
            on { app.hub.pause(); app.hub.seekTo(15_000) }; SystemClock.sleep(500); repeat(2) { touch(wide * .15f, high * .5f, wide * .15f, high * .5f, steps = 1).also { } }
        } finally { audio.setStreamVolume(3, was, 0); on { app.hub.setBoost(0); app.prefs.brightness = bright } }
    }
}
