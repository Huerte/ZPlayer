// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import app.myplayer.player.VideoHost
import app.myplayer.ui.MyTheme
import app.myplayer.ui.PlayerScreen
import app.myplayer.ui.ToastOverlay
import app.myplayer.ui.resolveTheme
import app.myplayer.ui.themes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlayerActivity : ComponentActivity() {
    val app get() = App.get(this)
    val hub get() = app.hub
    lateinit var host: VideoHost
    var inPip by mutableStateOf(false)
    /** Counts presses of the volume keys while casting, so the screen can show the level. */
    var volumeKeys by mutableStateOf(0); private set
    private var hostEngine = false
    private var shown = false
    private var sessionGen = 0L

    private val pickSubtitle = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            lifecycleScope.launch { hub.loadSubtitle(uri) }
        }
    }
    private val pipButtons = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.getIntExtra("do", 0)) { 0 -> hub.previous(); 1 -> hub.toggle(); 2 -> hub.next() }
            if (!closing && !isFinishing) sessionGen = hub.playGeneration
        }
    }

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(App.scaled(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        newest = this
        host = VideoHost(this)
        hostEngine = hub.onVlc
        host.onWindow = hub::setWindow
        ContextCompat.registerReceiver(this, pipButtons, IntentFilter(PIP), ContextCompat.RECEIVER_NOT_EXPORTED)
        if (savedInstanceState == null) handle(intent)
        sessionGen = hub.playGeneration
        requestedOrientation = orientation()
        setContent {
            MyTheme(resolveTheme(app.prefs).let { if (it.dark) it else themes[0] }) {
                LaunchedEffect(hub.onVlc, hub.tv == null) { engineChanged() }
                LaunchedEffect(hub.playGeneration, shown, closing) {
                    if (shown && !closing && !isFinishing) sessionGen = hub.playGeneration
                }
                LaunchedEffect(hub.current == null) { if (hub.current == null && !closing) close() }
                LaunchedEffect(hub.playing, going, canShrink, inPip, hub.videoWidth, hub.tv == null) {
                    // The TV shows the picture while casting, so the phone may sleep.
                    if (hub.playing && hub.tv == null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (canPip()) runCatching { setPictureInPictureParams(pipParams()) }
                }
                LaunchedEffect(hub.current?.uri?.scheme) {
                    if (hub.current?.uri?.scheme == "vault") window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                LaunchedEffect(hub.current?.key, hub.videoWidth, hub.videoHeight, app.prefs.rotation, app.prefs.landscapeFlip, hub.tv == null) { requestedOrientation = orientation() }
                androidx.activity.compose.BackHandler { leave() }
                Box(Modifier.fillMaxSize()) {
                    PlayerScreen(this@PlayerActivity)
                    if (!inPip) ToastOverlay(app.notice, bottomPadding = 88.dp, actionLabel = app.noticeActionLabel, onAction = app::triggerNoticeAction)
                }
            }
        }
    }

    /** The volume keys turn the TV up and down while casting. */
    override fun onKeyDown(code: Int, e: android.view.KeyEvent?): Boolean {
        val tv = hub.tv ?: return super.onKeyDown(code, e)
        when (code) {
            android.view.KeyEvent.KEYCODE_VOLUME_UP -> {
                val base = if (hub.muted && tv.volumeLevel <= 0f) 0f else tv.volumeLevel
                hub.setTvLevel((base + 0.05f).coerceIn(0f, 1f))
            }
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (!hub.muted) hub.setTvLevel((tv.volumeLevel - 0.05f).coerceIn(0f, 1f))
            }
            else -> return super.onKeyDown(code, e)
        }
        volumeKeys++
        return true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        newest = this
        closing = false
        setIntent(intent)
        handle(intent)
        sessionGen = hub.playGeneration
        requestedOrientation = orientation()
    }

    private fun handle(i: Intent) {
        fromOutside = (i.action == Intent.ACTION_VIEW || i.action == Intent.ACTION_SEND) && !i.getBooleanExtra("own", false)
        @Suppress("DEPRECATION")
        val uri: Uri? = if (i.action == Intent.ACTION_SEND) i.getParcelableExtra(Intent.EXTRA_STREAM) else i.data
        // Private files can only be opened from inside the app.
        if (uri != null && uri.scheme != "vault") hub.playUri(uri, i.getStringExtra("title"))
    }

    /** Fresh views are needed whenever the other engine takes over. */
    private fun engineChanged() {
        if (hostEngine != hub.onVlc) { hub.detach(host); host.renew(); hostEngine = hub.onVlc }
        if (shown) hub.attach(host)
    }

    override fun onStart() {
        super.onStart()
        shown = true
        if (!closing && !isFinishing && hub.current != null) sessionGen = hub.playGeneration
        engineChanged()
        bars(barsShown)
    }

    override fun onStop() {
        super.onStop()
        shown = false
        hub.detach(host)
        // An older or closing screen must never pause a new stream opened right after pressing Back.
        if (closing || newest !== this || sessionGen != hub.playGeneration) return
        if (inPip && !isInPictureInPictureMode) { windowClosed(); return }
        if (hub.tv == null && hub.current?.audio == false && (!app.prefs.backgroundPlay || inPip)) hub.pause()
        hub.saveProgress()
    }

    override fun onDestroy() {
        if (::host.isInitialized) host.removeCallbacks(settlePip)
        unregisterReceiver(pipButtons)
        // Stays at hand in the bar under the list, paused at the same spot.
        val activeOwner = !closing && newest === this && sessionGen == hub.playGeneration
        if (activeOwner && isFinishing && hub.floating) windowClosed()
        if (activeOwner && isFinishing && hub.tv == null && hub.current?.audio == false && !app.prefs.backgroundPlay) hub.pause()
        if (newest === this) {
            hub.floating = false
            newest = null
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) bars(barsShown) }

    private var barsShown = false
    fun bars(show: Boolean) = WindowCompat.getInsetsController(window, window.decorView).run {
        barsShown = show
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (show) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars())
    }

    // Rotation

    private fun orientation(): Int {
        // Without a picture the phone is a remote, and turns the way it's held.
        if (hub.tv != null) return ActivityInfo.SCREEN_ORIENTATION_USER
        val land = if (app.prefs.landscapeFlip) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        return when (app.prefs.rotation) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            2 -> land
            3 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> {
                val w = hub.videoWidth.takeIf { it > 0 } ?: hub.current?.width ?: 0
                val h = hub.videoHeight.takeIf { it > 0 } ?: hub.current?.height ?: 0
                when {
                    w > 0 && h > 0 -> if (w >= h) land else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    hub.current?.live == true -> land
                    else -> requestedOrientation
                }
            }
        }
    }

    /** Turns the picture and keeps it that way for the next videos too. */
    fun rotate() { app.prefs.rotation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 3 else 2 }

    // Floating window

    /** Not paused. A stream that is still loading counts for transport state. */
    private val going get() = hub.wantsPlay && !hub.ended && hub.error == null
    /** Only shrink into PiP once playback has actually started, never on an initial blank loading spinner. */
    private val canShrink get() = going && hub.hasPlayed

    fun canPip() = packageManager.hasSystemFeature("android.software.picture_in_picture")

    private fun pipParams(): PictureInPictureParams {
        fun action(code: Int, name: String, icon: Int) = RemoteAction(Icon.createWithResource(this, icon), name, name,
            PendingIntent.getBroadcast(this, code, Intent(PIP).setPackage(packageName).putExtra("do", code), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        val b = PictureInPictureParams.Builder().setActions(listOf(
            action(0, "Previous", android.R.drawable.ic_media_previous),
            if (going) action(1, "Pause", android.R.drawable.ic_media_pause) else action(1, "Play", android.R.drawable.ic_media_play),
            action(2, "Next", android.R.drawable.ic_media_next),
        ))
        // Android only accepts shapes between 1:2.39 and 2.39:1.
        if (hub.videoWidth > 0 && hub.videoHeight > 0) b.setAspectRatio(Rational(((hub.videoWidth.toFloat() / hub.videoHeight).coerceIn(0.42f, 2.38f) * 1000).toInt(), 1000))
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(app.prefs.autoPip && canShrink && hub.tv == null)
        return b.build()
    }

    /** Back to the list. A playing video shrinks into the floating window instead of closing. */
    fun leave() {
        if (hub.error != null) { dismissError(); return }
        val shrink = app.prefs.keepPlaying && hub.tv == null && canShrink && hub.current?.audio == false && canPip()
        // Asked before shrinking, which moves the player into a task of its own.
        val library = MainActivity.alive()
        val beneath = library != null && library.taskId == taskId
        if (!shrink || !runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)) {
            if (hub.tv == null && hub.current?.audio == false && !app.prefs.backgroundPlay) {
                if (!hub.hasPlayed) hub.stop() else hub.pause()
            }
            close()
            return
        }
        // A video opened from another app goes back there, even with the library open underneath.
        if (fromOutside) { MainActivity.alive()?.moveTaskToBack(true); return }
        // A library that was underneath is already showing. Starting it again would open the floating window back up.
        if (beneath) return
        if (library == null) showLibrary(Intent.FLAG_ACTIVITY_MULTIPLE_TASK) else bringForward(library.taskId)
    }

    private fun bringForward(task: Int) {
        @Suppress("DEPRECATION")
        getSystemService(android.app.ActivityManager::class.java).appTasks.firstOrNull { it.taskInfo.id == task }?.moveToFront()
    }

    private fun showLibrary(extra: Int = 0) = startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or extra))

    fun dismissError() {
        hub.clearFailedItem()
        close()
    }

    fun close() {
        if (closing || isFinishing) return
        if (inPip || isInPictureInPictureMode) { windowClosed(); return }
        closing = true
        if (newest === this) newest = null
        if (::host.isInitialized) host.removeCallbacks(settlePip)
        if (fromOutside) {
            if (isTaskRoot) finishAndRemoveTask() else { moveTaskToBack(true); finish() }
            return
        }
        val library = MainActivity.alive()
        when {
            !isTaskRoot -> finish()
            library != null && library.taskId != taskId -> {
                showLibrary()
                finishAndRemoveTask()
            }
            else -> {
                showLibrary()
                finish()
            }
        }
    }

    /** True from the moment another app hands us a video until the user goes elsewhere. */
    private var fromOutside = false
    private var ownScreen = false
    private var closing = false

    private val settlePip = Runnable {
        inPip = false
        if (shown && !isInPictureInPictureMode && !isFinishing && !closing) {
            // Opened up again: the user is in ZPlayer now, so Back leads to the library.
            fromOutside = false
            if (isTaskRoot) MainActivity.makeWay(taskId)
        }
    }

    // A file picker or share sheet opened from the player isn't the user leaving.
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: android.os.Bundle?) {
        ownScreen = true
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onResume() { super.onResume(); ownScreen = false }

    /** Closed with X or dragged away: the video ends for good and leaves no bar behind. Its position is kept for next time. */
    private fun windowClosed() {
        closing = true
        if (newest === this) newest = null
        if (::host.isInitialized) host.removeCallbacks(settlePip)
        inPip = false
        if (sessionGen == hub.playGeneration && hub.tv == null && hub.current?.audio != true) hub.stop() // a song started meanwhile plays on
        if (sessionGen == hub.playGeneration) hub.floating = false
        // The library shares the player's task, so only a task holding nothing but the player may go.
        if (!isFinishing) { if (isTaskRoot) finishAndRemoveTask() else finish() }
    }

    fun floatWindow() {
        if (hub.tv != null) { app.toast("The video is on the TV."); return }
        if (!canPip() || !runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)) app.toast("The floating window isn't available. Check the app's picture-in-picture permission.")
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!ownScreen) fromOutside = false
        if (Build.VERSION.SDK_INT < 31 && app.prefs.autoPip && !ownScreen && canShrink && hub.tv == null && canPip()) floatWindow()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (::host.isInitialized) host.removeCallbacks(settlePip)
        // Leaving the floating window while out of sight means it was closed, not opened up again.
        if (!isInPictureInPictureMode && !shown && inPip && newest === this) { windowClosed(); return }
        // Some phones send this just before onStop, so inPip is cleared a moment later, when we're surely back.
        hub.floating = isInPictureInPictureMode
        if (isInPictureInPictureMode) inPip = true else host.postDelayed(settlePip, 300)
    }

    // Extras

    fun chooseSubtitle() = pickSubtitle.launch(arrayOf("*/*"))

    fun screenshot() {
        if (hub.current?.uri?.scheme == "vault") { app.toast("Screenshots are off for private videos."); return }
        if (hub.tv != null) { app.toast("The video is on the TV."); return }
        val shot = host.capture() ?: run { app.toast("Nothing to capture yet."); return }
        val name = "${hub.current?.title ?: "video"}_${hub.position / 1000}s.png"
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { save(shot, name) }.isSuccess }
            app.toast(if (ok) "Screenshot saved to Pictures" else "Couldn't save the screenshot.")
        }
    }

    private fun save(b: Bitmap, name: String) {
        val v = android.content.ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ZPlayer")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: error("No storage")
        contentResolver.openOutputStream(uri)!!.use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    companion object {
        private const val PIP = "app.myplayer.PIP"
        private var newest: PlayerActivity? = null
        fun isAlive(): Boolean = newest?.let { !it.isFinishing && !it.isDestroyed } == true
    }
}
