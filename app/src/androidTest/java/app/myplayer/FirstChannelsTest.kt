// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.myplayer.data.Channels
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The published source carries no channel list, so the first visit has to fill the library by itself. */
@RunWith(AndroidJUnit4::class)
class FirstChannelsTest {
    @Test fun downloadsTheListWhenNoneIsBuiltIn() {
        val i = InstrumentationRegistry.getInstrumentation()
        val app = i.targetContext.applicationContext as App
        val empty = File(app.cacheDir, "first_channels").apply { deleteRecursively(); mkdirs() }
        // The test app's assets hold no list, just like a fresh build.
        val fresh = object : ContextWrapper(i.context) { override fun getFilesDir() = empty; override fun getApplicationContext(): Context = this }
        assertEquals(false, fresh.assets.list("")!!.contains("channels.m3u"))
        val c = Channels(fresh, app.prefs, app.scope)
        i.runOnMainSync { c.load() }
        val end = SystemClock.uptimeMillis() + 60_000
        while (c.loading && SystemClock.uptimeMillis() < end) SystemClock.sleep(100)
        empty.deleteRecursively()
        assertNull(c.problem); assertTrue("${c.all.value?.size}", c.all.value.orEmpty().size > 5000)
    }
}
