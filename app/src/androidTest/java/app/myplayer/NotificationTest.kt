// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.myplayer.data.Db
import app.myplayer.data.Media
import app.myplayer.player.Repeat
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The player in the notification shade and on the lock screen. Run it with -e video <path> -e song <path>. */
@RunWith(AndroidJUnit4::class)
class NotificationTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val app = App.get(ins.targetContext)
    private val args = InstrumentationRegistry.getArguments()
    private val hub by lazy { on { app.hub } }
    private var known = emptySet<String>()
    private var repeat = 0
    private var open = false

    private fun <T> on(f: () -> T): T { var r: Result<T>? = null; ins.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun wait(what: String, ms: Long = 8000, ok: () -> Boolean) { val end = SystemClock.uptimeMillis() + ms; while (SystemClock.uptimeMillis() < end) { if (on(ok)) return; SystemClock.sleep(50) }; fail("$what, buttons=${shown()?.actions?.map { it.title }}") }
    private fun shown() = app.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.notification.category == Notification.CATEGORY_TRANSPORT || it.notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) }?.notification
    private fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(c)).use { it.readBytes() }
    private fun shot(n: String) { shell("cmd statusbar expand-notifications"); SystemClock.sleep(1500); shell("screencap -p /data/local/tmp/note_$n.png"); shell("cmd statusbar collapse"); SystemClock.sleep(600) }
    private fun media(path: String, audio: Boolean) = File(path).let { Media(Uri.fromFile(it), it.path, it.name, it.length(), 0, 0, audio) }
    private fun press(title: String) { shown()!!.actions.first { it.title == title }.actionIntent.send(); SystemClock.sleep(500) }

    @Before fun before() { known = app.db.allProgress().keys; repeat = on { app.prefs.repeat }; hub }
    @After fun after() { on { hub.stop(); app.prefs.repeat = repeat }; SystemClock.sleep(300); app.db.allProgress().keys.filter { it !in known }.forEach { app.db.removeProgress(it) } }

    private fun start(m: Media) {
        if (!open) ins.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        open = true
        on { hub.play(listOf(m), 0); if (!hub.muted) hub.toggleMute() }
        wait("plays", 15_000) { hub.position > 300 }
        wait("notification") { shown() != null }
        SystemClock.sleep(1500)
    }

    @Test fun look() {
        val song = args.getString("song"); val video = args.getString("video")
        assumeTrue(song != null && video != null)
        start(media(song!!, true)); shot("song")
        shell("cmd statusbar expand-settings"); SystemClock.sleep(1500); shell("screencap -p /data/local/tmp/note_open.png"); shell("cmd statusbar collapse"); SystemClock.sleep(500)
        Log.i("PlaybackTest", "song: ${shown()!!.actions.map { it.title }}")
        start(media(video!!, false)); shot("video"); Log.i("PlaybackTest", "video: ${shown()!!.actions.map { it.title }}")
    }

    @Test fun songButtons() {
        val song = args.getString("song")
        assumeTrue(song != null)
        val was = app.db.isFavorite(song!!)
        on { app.prefs.repeat = Repeat.ORDER }
        start(media(song, true))
        assertEquals(listOf(if (was) "Remove from Favorites" else "Add to Favorites", "Seek to previous item", "Pause", "Seek to next item", "Play in order"), shown()!!.actions.map { it.title })
        assertArrayEquals(intArrayOf(1, 2, 3), shown()!!.extras.getIntArray(Notification.EXTRA_COMPACT_ACTIONS))
        assertNotNull("cover", shown()!!.getLargeIcon())
        for ((mode, name) in listOf(Repeat.ALL to "Repeat all", Repeat.ONE to "Repeat this one", Repeat.SHUFFLE to "Shuffle", Repeat.ORDER to "Play in order")) {
            press(shown()!!.actions.last().title.toString()); assertEquals(mode, on { app.prefs.repeat }); wait(name) { shown()!!.actions.last().title == name }
        }
        try {
            press(shown()!!.actions[0].title.toString()); assertEquals(!was, app.db.isFavorite(song)); wait("heart") { shown()!!.actions[0].title == if (was) "Add to Favorites" else "Remove from Favorites" }
        } finally { if (was) app.db.addToPlaylist(Db.FAVORITES, listOf(song)) else app.db.removeFromPlaylist(Db.FAVORITES, listOf(song)) }
        wait("follows the app") { shown()!!.actions[0].title == if (was) "Remove from Favorites" else "Add to Favorites" }
        press("Pause"); wait("paused") { !hub.playing }
    }

    @Test fun videoButtons() {
        val video = args.getString("video")
        assumeTrue(video != null)
        start(media(video!!, false))
        assertEquals(listOf("Back 10 seconds", "Seek to previous item", "Pause", "Seek to next item", "Forward 10 seconds"), shown()!!.actions.map { it.title })
        assertNotNull("cover", shown()!!.getLargeIcon())
        on { hub.pause(); hub.seekTo(60_000) }; SystemClock.sleep(800)
        press("Forward 10 seconds"); wait("forward") { hub.position in 69_000..71_000 }
        press("Back 10 seconds"); wait("back") { hub.position in 59_000..61_000 }
    }
}
