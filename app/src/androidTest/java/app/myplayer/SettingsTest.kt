package app.myplayer

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.myplayer.data.Media
import app.myplayer.data.Prefs
import app.myplayer.player.Repeat
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

/** Switches every setting and checks what it changes, not only that the switch moves. */
class SettingsTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ui = ins.uiAutomation
    private val app = App.get(ins.targetContext)
    private val hub get() = app.hub
    private val p: Prefs get() = app.prefs
    private val dir = File("/sdcard/Movies/PlayerTest")
    private val audio = app.getSystemService(AudioManager::class.java)
    private lateinit var screen: PlayerActivity
    private var known = emptySet<String>()
    private var loud = 0

    private fun <T> on(f: () -> T): T { var r: Result<T>? = null; ins.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun wait(what: String, ms: Long = 10_000, ok: () -> Boolean) { val end = SystemClock.uptimeMillis() + ms; while (SystemClock.uptimeMillis() < end) { if (on(ok)) return; SystemClock.sleep(50) }; fail("$what: ${state()}") }
    private fun state() = on { "vlc=${hub.onVlc} pos=${hub.position}/${hub.duration} index=${hub.index} playing=${hub.playing} audio=${hub.audioTracks} text=${hub.textTracks} inside=${hub.inside?.name} external=${hub.external?.name} err=${hub.error}" }
    private fun clip(n: String) = Media(Uri.fromFile(File(dir, n)), File(dir, n).path, n, File(dir, n).length(), 0, 0, false)

    // Every setting goes back to what it was, whatever a test did to it.
    private val restore = ArrayList<() -> Unit>()
    private fun <T> set(q: kotlin.reflect.KMutableProperty1<Prefs, T>, v: T) { val was = on { q.get(p) }; restore += { q.set(p, was) }; on { q.set(p, v) } }

    @Before fun fresh() { hub; known = app.db.allProgress().keys; loud = audio.getStreamVolume(3); set(Prefs::resumeMode, 2); set(Prefs::rotation, 2); set(Prefs::repeat, Repeat.ORDER) }
    @After fun tidy() {
        on { hub.setBoost(0); hub.stop(); if (::screen.isInitialized) screen.finish(); restore.reversed().forEach { it() } }
        audio.setStreamVolume(3, loud, 0); SystemClock.sleep(400)
        app.db.allProgress().keys.filter { it !in known }.forEach { app.db.removeProgress(it) }
    }

    private fun open(vararg names: String, wait: Boolean = true) {
        on { hub.play(names.map(::clip), 0) }
        if (!::screen.isInitialized || screen.isDestroyed || screen.isFinishing) screen = ins.startActivitySync(Intent(app, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as PlayerActivity
        on { if (!hub.muted) hub.toggleMute() }
        if (wait) wait("${names[0]} plays", 25_000) { hub.position > 300 }
    }
    private fun all(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { all(n.getChild(it)) }
    private fun nodes(): List<AccessibilityNodeInfo> { ui.serviceInfo = ui.serviceInfo; return all(ui.rootInActiveWindow) }
    private fun shows(s: String) = nodes().any { it.text?.toString() == s || it.contentDescription?.toString() == s }
    private fun box(s: String): Rect { val end = SystemClock.uptimeMillis() + 5000; while (true) { nodes().firstOrNull { it.text?.toString() == s || it.contentDescription?.toString() == s }?.let { return Rect().also(it::getBoundsInScreen) }; if (SystemClock.uptimeMillis() > end) { android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("screencap -p /data/local/tmp/tour/zz_fail.png")).use { it.readBytes() }; fail("no $s: ${state()} lines=${on { hub.externalLines }} at=${on { p.subPosition }} among ${nodes().mapNotNull { it.text ?: it.contentDescription }}") }; SystemClock.sleep(100) } }
    private val wide get() = app.resources.displayMetrics.let { maxOf(screen.host.width, 1).toFloat() }
    private val high get() = maxOf(screen.host.height, 1).toFloat()

    /** One or two fingers, each moving in a straight line. */
    private fun fingers(vararg f: FloatArray, hold: Long = 0, steps: Int = 20) {
        val t = SystemClock.uptimeMillis()
        val props = Array(f.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun send(a: Int, n: Int, at: Float) = ui.injectInputEvent(MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, n, props, Array(f.size) { i -> MotionEvent.PointerCoords().apply { x = f[i][0] + (f[i][2] - f[i][0]) * at; y = f[i][1] + (f[i][3] - f[i][1]) * at; pressure = 1f; size = 1f } }, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0), true)
        send(0, 1, 0f); if (f.size > 1) send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 2, 0f)
        for (i in 1..steps) { send(2, f.size, i / steps.toFloat()); SystemClock.sleep(12) }
        SystemClock.sleep(hold)
        if (f.size > 1) send(MotionEvent.ACTION_POINTER_UP or (1 shl 8), 2, 1f); send(1, 1, 1f); SystemClock.sleep(400)
    }
    private fun at(x: Float, y: Float, x2: Float = x, y2: Float = y) = floatArrayOf(wide * x, high * y, wide * x2, high * y2)
    private fun tap(x: Float, y: Float) = fingers(at(x, y), steps = 1)
    private fun subtitle(text: String) { val f = File(app.cacheDir, "t.srt").apply { writeText("1\n00:00:00,000 --> 00:10:00,000\n$text\n") }; kotlinx.coroutines.runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { assertTrue(hub.loadSubtitle(Uri.fromFile(f), remember = false)) } }; SystemClock.sleep(400) }

    // Subtitles

    @Test fun dragAndPinchTheSubtitle() {
        set(Prefs::subPosition, 0.04f); set(Prefs::subSize, 20f); set(Prefs::pinchZoom, true)
        open("01_h264_aac.mp4"); on { hub.pause() }; subtitle("Take hold of me"); SystemClock.sleep(4500)
        val low = box("Take hold of me"); val volume = audio.getStreamVolume(3); val was = on { hub.position }
        fingers(floatArrayOf(low.exactCenterX(), low.exactCenterY(), low.exactCenterX(), low.exactCenterY() - high * .4f), hold = 100)
        val up = box("Take hold of me"); assertEquals("follows the finger", low.top - high * .4f, up.top.toFloat(), high * .06f)
        assertTrue("kept: ${on { p.subPosition }}", on { p.subPosition } > 0.35f); assertEquals(volume, audio.getStreamVolume(3)); assertEquals(was, on { hub.position })
        fun pinch(from: Float, to: Float) = up.exactCenterY().let { y -> fingers(floatArrayOf(up.exactCenterX() - from, y, up.exactCenterX() - to, y), floatArrayOf(up.exactCenterX() + from, y, up.exactCenterX() + to, y)) }
        pinch(80f, 130f); val big = on { p.subSize }; assertTrue("grew: $big", big > 27f); assertTrue(box("Take hold of me").height() > up.height() * 1.2)
        pinch(160f, 70f); assertTrue("shrank: ${on { p.subSize }}", on { p.subSize } < big * .65f); assertEquals("whole numbers", 0f, on { p.subSize } % 1)
        // Away from it, two fingers still zoom the picture, and one still changes the volume.
        val size = on { p.subSize }; on { p.subPosition = 0.04f }; SystemClock.sleep(300)
        fingers(at(.45f, .3f, .3f, .3f), at(.55f, .3f, .7f, .3f)); assertEquals(size, on { p.subSize })
        val y = box("Take hold of me"); fingers(floatArrayOf(y.exactCenterX(), y.exactCenterY(), y.exactCenterX(), -high)); assertTrue("stays on the screen", box("Take hold of me").top >= 0)
    }
    @Test fun ownLookOfVideoAndLetters() {
        open("01_h264_aac.mp4")
        val f = File(app.cacheDir, "c.srt").apply { writeBytes("1\n00:00:00,000 --> 00:10:00,000\nПривет\n".toByteArray(charset("windows-1251"))) }
        fun load() = kotlinx.coroutines.runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { hub.loadSubtitle(Uri.fromFile(f), remember = false); hub.external!!.lines[0].text } }
        set(Prefs::subCharset, "windows-1251"); assertEquals("Привет", load()); on { p.subCharset = "" }; assertNotEquals("Привет", load())
    }
    private fun languages(vlc: Boolean) {
        set(Prefs::softwareDecoder, vlc); set(Prefs::audioLanguage, "ja"); set(Prefs::subtitleLanguage, "fil"); set(Prefs::subBuiltIn, false)
        open(".more/24_languages.mkv"); assertEquals(vlc, on { hub.onVlc })
        wait("Filipino") { hub.textTracks.size == 2 && hub.textTracks[1].selected }; wait("Japanese") { hub.audioTracks.size == 2 && hub.audioTracks[1].selected }
        SystemClock.sleep(1500); if (vlc) wait("drawn by the app") { hub.inside != null && hub.externalLines.any { "umaga" in it.text } }; assertTrue("on screen", shows("Magandang umaga"))
        on { hub.selectText(hub.textTracks[0].id) }; SystemClock.sleep(2000); assertTrue("the other one: ${state()}", shows("Good morning") && !shows("Magandang umaga"))
        on { hub.selectText(null) }; SystemClock.sleep(1000); assertFalse("off", shows("Good morning")); assertTrue(state(), on { hub.textTracks.none { it.selected } }); app.db.saveSubtitle(on { hub.current!!.key }, "x:gone", 0)
        on { p.audioLanguage = "en"; p.subtitleLanguage = "en" }; open(".more/24_languages.mkv"); wait("English") { hub.textTracks.size == 2 && hub.textTracks[0].selected && hub.audioTracks[0].selected }
    }
    @Test fun languages() = languages(false)
    @Test fun languagesOnTheOtherDecoder() = languages(true)

    // Playback

    @Test fun decoderSpeedAndHistory() {
        set(Prefs::softwareDecoder, true); open("01_h264_aac.mp4"); assertTrue(on { hub.onVlc && hub.software }); on { p.softwareDecoder = false }
        set(Prefs::speed, 1f); set(Prefs::rememberSpeed, true); open("01_h264_aac.mp4", "12_portrait.mp4"); assertFalse(on { hub.onVlc }); on { hub.chooseSpeed(1.5f); hub.next() }; SystemClock.sleep(800); assertEquals(1.5f, on { hub.player.playbackParameters.speed })
        on { p.rememberSpeed = false; hub.previous() }; SystemClock.sleep(800); assertEquals(1f, on { hub.player.playbackParameters.speed })
        set(Prefs::saveHistory, false); val key = clip("08_vp9_opus.webm").key; app.db.removeProgress(key); open("08_vp9_opus.webm"); on { hub.saveProgress() }; assertNull(app.db.progress(key))
        on { p.saveHistory = true; hub.saveProgress() }; assertNotNull(app.db.progress(key))
    }
    @Test fun whenOpenedAgain() {
        val key = clip("01_h264_aac.mp4").key
        fun again(mode: Int) { on { p.resumeMode = 2 }; open("01_h264_aac.mp4"); on { hub.seekTo(12_000) }; wait("seek") { hub.position > 12_100 }; on { hub.stop(); screen.finish() }; SystemClock.sleep(800); assertTrue(app.db.progress(key)!!.position > 11_000); on { p.resumeMode = mode }; open("01_h264_aac.mp4", wait = false) }
        again(1); wait("asks") { hub.resumePrompt != null }; assertFalse(on { hub.wantsPlay }); assertTrue(shows("Continue playing?")); on { hub.answerResume(true) }; wait("goes on") { hub.position > 12_000 && hub.playing }
        again(2); wait("from the start") { hub.position in 300..6000 }
        again(0); wait("goes on by itself") { hub.position > 11_500 && hub.playing }
    }
    @Test fun whatComesNext() {
        fun end(repeat: Int, auto: Boolean, start: Int = 0): Int { on { p.repeat = repeat; p.autoNext = auto; hub.play(listOf("01_h264_aac.mp4", "12_portrait.mp4").map(::clip), start) }; wait("plays") { hub.position > 300 && hub.duration > 0 }; on { hub.seekTo(hub.duration - 700) }; SystemClock.sleep(3500); return on { hub.index } }
        set(Prefs::autoNext, true); open("01_h264_aac.mp4")
        assertEquals("next", 1, end(Repeat.ORDER, true)); assertEquals("no auto play", 0, end(Repeat.ORDER, false)); assertTrue(on { hub.ended }); assertEquals("stops", 0, end(Repeat.STOP, true)); assertTrue(on { hub.ended })
        assertEquals("same again", 0, end(Repeat.ONE, true)); assertTrue(state(), on { hub.playing && hub.position < 6000 }); assertEquals("back to the first", 0, end(Repeat.ALL, true, 1)); assertTrue(on { hub.playing }); assertEquals("last one ends", 1, end(Repeat.ORDER, true, 1)); assertTrue(on { hub.ended })
        assertEquals("shuffle", 1, end(Repeat.SHUFFLE, true))
    }
    @Test fun loopTimerAndDelay() {
        open("01_h264_aac.mp4"); on { hub.seekTo(3000) }; wait("there") { hub.position in 3000..3900 }; on { hub.markLoop() }; wait("later") { hub.position > hub.loopA + 900 }; on { hub.markLoop() }; val a = on { hub.loopA }; val b = on { hub.loopB }
        repeat(20) { SystemClock.sleep(200); assertTrue(state(), on { hub.position } in a - 400..b + 700) }; on { hub.clearLoop() }; wait("runs on") { hub.position > b + 900 }
        on { hub.sleepAtEnd(); hub.play(listOf("01_h264_aac.mp4", "12_portrait.mp4").map(::clip), 0) }; on { hub.sleepAtEnd() }; wait("plays") { hub.position > 300 && hub.duration > 0 }; on { hub.seekTo(hub.duration - 700) }; SystemClock.sleep(3000); assertEquals("timer keeps the next one from starting", 0, on { hub.index }); assertFalse(on { hub.playing })
    }
    @Test fun backgroundPlay() {
        set(Prefs::autoPip, false); set(Prefs::backgroundPlay, true); open("01_h264_aac.mp4"); home(); assertTrue("goes on in the background", on { hub.playing })
        on { p.backgroundPlay = false; hub.stop(); screen.finish() }; SystemClock.sleep(600); open("01_h264_aac.mp4"); home(); assertFalse("stops", on { hub.playing })
        on { p.autoPip = true; hub.stop(); screen.finish() }; SystemClock.sleep(600); open("01_h264_aac.mp4"); home(); assertTrue("small window", on { screen.isInPictureInPictureMode && hub.playing })
    }
    private fun home() { ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME); SystemClock.sleep(2500) }

    // Gestures

    @Test fun gesturesCanBeSwitchedOff() {
        listOf(Prefs::gestureSeek, Prefs::gestureVolume, Prefs::gestureBrightness, Prefs::doubleTapSeek, Prefs::longPress).forEach { set(it, true) }; set(Prefs::rememberBrightness, true); set(Prefs::brightness, 0.5f); set(Prefs::seekSeconds, 5); set(Prefs::longPressSpeed, 3f); set(Prefs::longPressVibrate, false)
        open("01_h264_aac.mp4"); on { hub.pause(); hub.seekTo(2000) }; SystemClock.sleep(700); audio.setStreamVolume(3, 3, 0)
        fun light() = on { screen.window.attributes.screenBrightness }
        fun seek() { on { hub.seekTo(2000) }; SystemClock.sleep(400); fingers(at(.3f, .5f, .6f, .5f)) }
        seek(); assertTrue(on { hub.position } > 5000); on { p.gestureSeek = false }; seek(); assertEquals(2000L, on { hub.position })
        fingers(at(.8f, .7f, .8f, .4f)); assertTrue(audio.getStreamVolume(3) > 3); audio.setStreamVolume(3, 3, 0); on { p.gestureVolume = false }; fingers(at(.8f, .7f, .8f, .4f)); assertEquals(3, audio.getStreamVolume(3)); audio.setStreamVolume(3, 0, 0)
        val before = light(); fingers(at(.2f, .7f, .2f, .5f)); val after = light(); assertTrue("$before $after", after > before + .1f); assertEquals("remembered", after, on { p.brightness }, .02f); on { p.gestureBrightness = false }; fingers(at(.2f, .5f, .2f, .7f)); assertEquals(after, light(), .01f)
        fun twice() { on { hub.seekTo(2000) }; SystemClock.sleep(900); quick(.78f); quick(.78f); SystemClock.sleep(900) }
        twice(); assertEquals("five seconds", 7000f, on { hub.position }.toFloat(), 400f); on { p.doubleTapSeek = false }; twice(); assertEquals(2000L, on { hub.position })
        var rate = 0f; fun hold() { on { hub.seekTo(1000); hub.play() }; SystemClock.sleep(600); val t = Thread { SystemClock.sleep(850); rate = on { hub.player.playbackParameters.speed } }.apply { start() }; fingers(at(.5f, .4f), hold = 900, steps = 1); t.join() }
        hold(); assertEquals(3f, rate); assertEquals(1f, on { hub.player.playbackParameters.speed }); on { p.longPress = false }; hold(); assertEquals(1f, rate)
    }
    private fun quick(x: Float) { val t = SystemClock.uptimeMillis(); for (a in 0..1) ui.injectInputEvent(MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, wide * x, high * .4f, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }, true); SystemClock.sleep(60) }

    // Screen

    private fun controls(on: Boolean) { SystemClock.sleep(300); if (shows("Lock controls") != on) tap(.5f, .4f); SystemClock.sleep(700); assertEquals("controls", on, shows("Lock controls")) }
    @Test fun screenSettings() {
        set(Prefs::screenshotButton, true); set(Prefs::showStatus, true); set(Prefs::remainingTime, false); set(Prefs::ratioOnTap, true); set(Prefs::rememberRatio, false); set(Prefs::landscapeFlip, true)
        open("01_h264_aac.mp4", "12_portrait.mp4"); on { hub.pause(); hub.seekTo(5000) }; controls(true)
        assertTrue(shows("Screenshot")); on { p.screenshotButton = false }; SystemClock.sleep(400); assertFalse(shows("Screenshot"))
        fun bar() = on { screen.window.decorView.rootWindowInsets.isVisible(android.view.WindowInsets.Type.statusBars()) }
        if (android.os.Build.VERSION.SDK_INT >= 30) { assertTrue("clock", bar()); controls(false); on { p.showStatus = false }; controls(true); assertFalse("no clock", bar()) }
        on { p.remainingTime = true }; SystemClock.sleep(400); assertTrue("time left", nodes().any { it.text?.startsWith("-0") == true })
        for ((r, flip, want) in listOf(Triple(1, true, ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR), Triple(2, true, ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE), Triple(2, false, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE), Triple(3, true, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT), Triple(0, false, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE))) { on { p.landscapeFlip = flip; p.rotation = r }; wait("direction $r") { screen.requestedOrientation == want } }
        SystemClock.sleep(1500)
        fun ratio() = box("Ratio").let { fingers(floatArrayOf(it.exactCenterX(), it.exactCenterY(), it.exactCenterX(), it.exactCenterY()), steps = 1) }
        controls(true); ratio(); assertTrue("one tap", !shows("Remember ratio")); on { p.ratioOnTap = false }; controls(true); ratio(); assertTrue("opens the page", shows("Cinema"))
    }
    @Test fun screenshotIsSaved() {
        open("01_h264_aac.mp4"); on { hub.pause() }; SystemClock.sleep(800); val c = app.contentResolver; val u = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        fun mine() = c.query(u, arrayOf("_id", "_size"), "_display_name LIKE '01_h264_aac_%' AND owner_package_name='${app.packageName}'", null, null)!!.use { q -> buildList { while (q.moveToNext()) add(q.getLong(0) to q.getLong(1)) } }
        val was = mine().map { it.first }; on { screen.screenshot() }; SystemClock.sleep(2500); val new = mine().filter { it.first !in was }; assertEquals(1, new.size); assertTrue(new[0].second > 1000); c.delete(android.content.ContentUris.withAppendedId(u, new[0].first), null, null)
    }

    // Lists

    @Test fun whatTheListsShow() {
        val box = File("/storage/emulated/0/Movies/PlayerTest/.zp_hidden").apply { mkdirs() }; val skip = File("/storage/emulated/0/Movies/PlayerTest/zp_skipped").apply { mkdirs(); File(this, ".nomedia").createNewFile() }; val rec = File("/storage/emulated/0/Movies/PlayerTest/Recordings").apply { mkdirs() }
        try {
            val src = File(dir, "12_portrait.mp4"); val a = File(box, "hidden_one.mp4").also { src.copyTo(it, true) }; val b = File(skip, "skipped_one.mp4").also { src.copyTo(it, true) }; val r = File(rec, "zp_note.mp3").also { File(dir, "13_song.mp3").copyTo(it, true) }
            android.media.MediaScannerConnection.scanFile(app, arrayOf(r.path), null, null); SystemClock.sleep(1500)
            fun listed(f: File, want: Boolean) { val end = SystemClock.uptimeMillis() + 12_000; var there = !want; while (SystemClock.uptimeMillis() < end) { kotlinx.coroutines.runBlocking { app.library.reload() }; there = app.library.find(f.path) != null; if (there == want) return; SystemClock.sleep(700) }; assertEquals("${f.name} exists=${f.exists()} all=${android.os.Environment.isExternalStorageManager()} rows=" + app.contentResolver.query(android.provider.MediaStore.Files.getContentUri("external"), arrayOf("_data", "media_type", "_size"), "_data LIKE '%/PlayerTest/%_one.mp4'", null, null)!!.use { q -> buildList { while (q.moveToNext()) add("${q.getString(0)} ${q.getInt(1)} ${q.getLong(2)}") } }, want, there) }
            set(Prefs::showHidden, false); set(Prefs::showNoMedia, false); set(Prefs::hideVoiceNotes, true); set(Prefs::minMusicSeconds, 0)
            listed(a, false); listed(b, false); listed(r, false)
            on { p.showHidden = true }; listed(a, true); listed(b, false); on { p.showNoMedia = true }; listed(b, true); on { p.hideVoiceNotes = false }; listed(r, true); on { p.minMusicSeconds = 120 }; listed(r, false)
            val v = app.library.videos.value!!.take(30); for (s in 0..3) for (d in listOf(true, false)) { set(Prefs::sort, s); set(Prefs::sortDesc, d); val got = app.library.sorted(v); val by = when (s) { 1 -> got.map { it.date }; 2 -> got.map { it.size }; 3 -> got.map { it.duration }; else -> continue }; assertEquals("sort $s $d", if (d) by.sortedDescending() else by.sorted(), by) }
        } finally { box.deleteRecursively(); skip.deleteRecursively(); rec.deleteRecursively(); android.media.MediaScannerConnection.scanFile(app, arrayOf(File(rec, "zp_note.mp3").path, File(box, "hidden_one.mp4").path, File(skip, "skipped_one.mp4").path), null, null) }
    }

    // Sound

    @Test fun equalizerReachesTheSound() {
        set(Prefs::eqOn, true); set(Prefs::eqPreset, -1); set(Prefs::bass, 700); set(Prefs::reverb, 0); open("01_h264_aac.mp4")
        on { hub.effects.prepare() }; val n = on { hub.effects.centers.size }; org.junit.Assume.assumeTrue(n > 0); set(Prefs::eqBands, (0 until n).joinToString(",") { if (it == 1) "900" else "0" }); on { hub.effects.apply() }
        val f = hub.effects.javaClass.declaredFields.onEach { it.isAccessible = true }; val eq = f.firstNotNullOf { it.get(hub.effects) as? android.media.audiofx.Equalizer }; val bass = f.firstNotNullOf { it.get(hub.effects) as? android.media.audiofx.BassBoost }
        assertTrue(eq.enabled); assertEquals(900, eq.getBandLevel(1).toInt()); assertTrue(bass.enabled); on { p.eqOn = false; hub.effects.apply() }; assertFalse(eq.enabled); assertFalse(bass.enabled)
        Log.i("PlaybackTest", "equalizer bands $n")
    }
}
