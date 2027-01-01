// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.myplayer.ui.Nav
import app.myplayer.ui.Screen
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Back from the player must land where the channel was picked: same tab, same filter, same spot in the list. */
@RunWith(AndroidJUnit4::class)
class BackTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val app = App.get(ins.targetContext)
    private val ui = ins.uiAutomation
    private val name = "Back test"
    private lateinit var lists: String
    private lateinit var known: Set<String>
    private var keep = true; private var pip = false; private var sort = 4

    private fun <T> on(f: () -> T): T { var r: Result<T>? = null; ins.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(c)).use { it.readBytes().decodeToString() }
    private fun all(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { all(n.getChild(it)) }
    private fun nodes(): List<AccessibilityNodeInfo> { ui.serviceInfo = ui.serviceInfo; return all(ui.rootInActiveWindow) }
    private fun words() = nodes().mapNotNull { (it.text ?: it.contentDescription)?.toString() }
    private fun until(what: String, ms: Long = 15_000, f: () -> Boolean) { val end = SystemClock.uptimeMillis() + ms; while (!f()) { if (SystemClock.uptimeMillis() > end) { snap("failed"); fail("no $what among ${words().take(50)}") }; SystemClock.sleep(150) } }
    private fun see(s: String) = until("\"$s\"") { s in words() }
    private fun press(s: String) { see(s); var n: AccessibilityNodeInfo? = nodes().first { it.text?.toString() == s || it.contentDescription?.toString() == s }; while (n != null && !n.isClickable) n = n.parent; n!!.performAction(AccessibilityNodeInfo.ACTION_CLICK); SystemClock.sleep(600) }
    private fun back() { ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK); SystemClock.sleep(600) }
    private fun snap(n: String) { shell("screencap -p /data/local/tmp/tour/back_$n.png") }
    private fun swipeUp() { val m = app.resources.displayMetrics; shell("input swipe ${m.widthPixels / 2} ${m.heightPixels * 3 / 4} ${m.widthPixels / 2} ${m.heightPixels * 2 / 5} 300"); SystemClock.sleep(1200) }
    private fun library() = MainActivity.alive()!!
    private fun rows() = words().filter { (it.startsWith("Toon ") || it.startsWith("Talk ")) && !it.endsWith(".mp4") }

    @Before fun prepare() {
        shell("mkdir -p /data/local/tmp/tour")
        lists = app.prefs.streamLists; known = app.db.allProgress().keys; keep = app.prefs.keepPlaying; pip = app.prefs.autoPip; sort = app.prefs.ownStreamSort
        val film = File("/sdcard/Movies/PlayerTest/01_h264_aac.mp4").takeIf { it.exists() } ?: error("PlayerTest videos are missing")
        val m3u = File(app.cacheDir, "back.m3u")
        m3u.writeText("#EXTM3U\n" + (1..120).joinToString("\n") { i -> val kind = if (i % 2 == 0) "Animation" else "News"; "#EXTINF:-1 group-title=\"$kind\",${if (i % 2 == 0) "Toon" else "Talk"} $i\nfile://$film?$i" })
        on { app.prefs.keepPlaying = true; app.prefs.autoPip = false; app.prefs.ownStreamSort = 4 }
        assertNull(kotlinx.coroutines.runBlocking { app.channels.add(name, "file://$m3u") })
    }

    @After fun putBack() {
        on {
            app.hub.stop()
            app.channels.lists.find { it.name == name }?.let(app.channels::remove)
            app.prefs.streamLists = lists; app.prefs.keepPlaying = keep; app.prefs.autoPip = pip; app.prefs.ownStreamSort = sort
            (app.db.allProgress().keys - known).forEach(app.db::removeProgress)
            MainActivity.alive()?.finish()
        }
        // Settings are written in the background, which the end of the process would cut off.
        SystemClock.sleep(1000)
    }

    private fun openFiltered(): List<String> {
        ins.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); SystemClock.sleep(1500)
        on { library().nav.stack.clear(); library().nav.stack.addAll(listOf(Screen.Home, Screen.Channels)) }
        press("MINE")
        if (on { app.channels.lists.size } > 3) { press("All lists (${on { app.channels.lists.size }})"); press(name) } else if (on { app.channels.lists.size } > 1) press(name)
        press("Animation"); until("only Animation") { rows().let { r -> r.isNotEmpty() && r.all { it.startsWith("Toon") } } }
        snap("filtered"); swipeUp()
        return rows().also { assertFalse("scrolled: $it", "Toon 2" in it) }
    }

    private fun sameAs(before: List<String>, step: String) {
        until("the library") { rows().isNotEmpty() }; SystemClock.sleep(800); snap(step)
        // The bar of the player may cover the last rows.
        assertEquals(step, before.take(6), rows().take(6))
    }

    private fun watch(channel: String) { press(channel); until("playing", 25_000) { on { app.hub.hasPlayed && app.hub.current?.name?.startsWith(channel) == true } }; SystemClock.sleep(1500) }

    @Test fun backKeepsFilterAndPlace() {
        val before = openFiltered(); val first = library()
        watch(before[2]); back(); SystemClock.sleep(1500)
        sameAs(before, "floating")
        // Opening the floating window up again puts the library away. Back has to bring it back as it was.
        app.startActivity(Intent(app, PlayerActivity::class.java).setAction("return").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); SystemClock.sleep(3000)
        back(); SystemClock.sleep(2500)
        sameAs(before, "reopened"); println("new library: ${library() !== first}")
        on { app.hub.stop() }
    }

    @Test fun backKeepsPlaceWithoutFloating() {
        on { app.prefs.keepPlaying = false }
        val before = openFiltered(); watch(before[1]); back(); SystemClock.sleep(1000); sameAs(before, "closed")
    }

    @Test fun recreatedLibraryKeepsPlace() {
        val before = openFiltered(); on { library().recreate() }; SystemClock.sleep(2000); sameAs(before, "recreated")
    }

    @Test fun topicInAllIsKept() {
        ins.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); SystemClock.sleep(1500)
        on { library().nav.stack.clear(); library().nav.stack.addAll(listOf(Screen.Home, Screen.Channels)) }
        press("Categories"); until("a text field") { nodes().any { it.isEditable } }
        nodes().first { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "anim") })
        press("Animation"); SystemClock.sleep(1500); swipeUp(); swipeUp()
        fun hearts() = words().filter { it.startsWith("Add to favorites") || it.startsWith("Add ") || it.startsWith("Remove ") }
        val before = hearts(); assertTrue("channels", before.size > 3); snap("all_before")
        on { library().recreate() }; SystemClock.sleep(2500); snap("all_after")
        assertEquals(before, hearts()); see("Animation"); see("Clear")
    }

    @Test fun typingNarrowsTheList() {
        openFiltered()
        nodes().first { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "toon 11") })
        until("matches") { rows().isNotEmpty() && rows().all { "11" in it } }; snap("typed")
        press("RECENT"); press("MINE"); until("kept") { rows().isNotEmpty() && rows().all { "11" in it } }
        press("Clear"); until("all again") { "Toon 2" in rows() }
    }

    @Test fun homeTabsGoBackToVideo() {
        ins.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); SystemClock.sleep(1500)
        on { library().nav.stack.clear(); library().nav.stack.add(Screen.Home); library().nav.tab = 2 }; SystemClock.sleep(600)
        back(); assertEquals(0, on { library().nav.tab })
    }

    @Test fun savedScreensLeaveOutThePrivateFolder() {
        val b = Bundle(); Nav().apply { stack.addAll(listOf(Screen.Channels, Screen.PlaylistView(3, "x"), Screen.Private)); tab = 2 }.save(b)
        val n = Nav().apply { restore(b) }
        assertEquals(listOf(Screen.Home, Screen.Channels, Screen.PlaylistView(3, "x")), n.stack.toList()); assertEquals(2, n.tab)
    }
}
