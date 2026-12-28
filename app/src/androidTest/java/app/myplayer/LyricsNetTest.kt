// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import app.myplayer.data.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry

/** Finds real lyrics for names as downloaders write them. */
@RunWith(AndroidJUnit4::class)
class LyricsNetTest {
    @Test fun findsSongsByTheirFileNames() {
        val store = LyricsStore(InstrumentationRegistry.getInstrumentation().targetContext)
        val want = mapOf("Bon_Jovi_-_Livin__On_A_Prayer(0)" to "Bon Jovi", "Don_t_Stop_Believin__-_Journey(128k)" to "Journey", "Eraserheads_-_Ang_Huling_El_Bimbo_-Lyric_Video-(128k)" to "Eraserheads", "Faithfully_by_Journey(0)" to "Journey", "Keane_-_Somewhere_Only_We_Know__Lyrics_(128k)" to "Keane", "Radiohead_-_Creep(128k)" to "Radiohead", "Umaaraw,_Umuulan_by_Rivermaya__Official_Lyric_Video_(128k)" to "Rivermaya", "Pinoy_Ako__Lyrics__-_Orange_and_Lemons(128k)" to "Orange")
        val bad = want.entries.toList().parallelStream().map { (n, artist) -> val (t, a) = LyricsStore.guess(n, ""); val f = runCatching { store.search(t, a) }.getOrElse { return@map "$n: $it" }
            android.util.Log.i("PlaybackTest", "$n -> [$t] by [$a]: ${f.size} found, first ${f.firstOrNull()?.let { it.title + " / " + it.artist + " / timed " + it.synced.isNotBlank() }}")
            if (f.none { artist.lowercase() in it.artist.lowercase() }) "$n: [$t] [$a]" else "" }.collect(java.util.stream.Collectors.toList()).filter { it.isNotEmpty() }
        assertEquals(emptyList<String>(), bad)
    }
    @Test fun copesWithTypedMistakes() {
        val store = LyricsStore(InstrumentationRegistry.getInstrumentation().targetContext)
        val want = listOf(Triple("creep", "radiohed", "Radiohead"), Triple("Radiohead", "No Surprises", "Radiohead"), Triple("dont stop beleivin", "journey", "Journey"), Triple("imagine john lennon", "", "John Lennon"), Triple("Beautiful Girls (Official HD Video)", "Sean Kingston feat. Nobody", "Sean Kingston"), Triple("", "Keane", "Keane"), Triple("ang huling el bimbo", "", "Eraserheads"))
        val bad = want.parallelStream().map { (t, a, artist) -> val f = runCatching { store.search(t, a) }.getOrElse { return@map "$t: $it" }
            android.util.Log.i("PlaybackTest", "$t / $a -> ${f.size}, first ${f.firstOrNull()?.let { it.title + " / " + it.artist }}")
            if (f.take(5).none { artist.lowercase() in it.artist.lowercase() }) "$t / $a" else "" }.collect(java.util.stream.Collectors.toList()).filter { it.isNotEmpty() }
        assertEquals(emptyList<String>(), bad); assertEquals(0, store.search("zzqxv wwkpt jjrrq", "").size)
    }
}
