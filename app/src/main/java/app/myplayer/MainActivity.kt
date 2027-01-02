// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import app.myplayer.data.Media
import app.myplayer.ui.*

class MainActivity : ComponentActivity() {
    companion object {
        /** The library that is open, so the player can put it away again after a visit from another app. */
        var open: java.lang.ref.WeakReference<MainActivity>? = null
        /** Where the last library was: its screens, filters and scroll positions. The next one picks up from there. */
        private var carried: Bundle? = null

        fun alive(): MainActivity? = open?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

        /**
         * A floating window that is opened up again gets a task of its own, which would be a second card in Recents.
         * The library's card goes, and Back from the player opens it again on the same screen.
         */
        fun makeWay(playerTask: Int) {
            val a = alive() ?: return
            if (a.taskId == playerTask) return
            carried = Bundle().also(a::onSaveInstanceState)
            a.madeWay = true
            open = null
            a.finishAndRemoveTask()
        }
    }
    val app get() = App.get(this)
    var canRead by mutableStateOf(false)
    var canWrite by mutableStateOf(false)
    val nav = Nav()
    private var madeWay = false

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshAccess() }
    private var onPlaylistPicked: ((Uri, String?) -> Unit)? = null
    private val pickPlaylist = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val cb = onPlaylistPicked; onPlaylistPicked = null
        if (uri != null && cb != null) {
            val name = runCatching {
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
            cb(uri, name)
        }
    }
    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) startActivity(Intent(this, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW).setData(uri).putExtra("own", true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(App.scaled(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppTheme)
        // Android may also have closed the library behind the player, without handing its state to the new one.
        val state = savedInstanceState ?: carried
        carried = null
        super.onCreate(state)
        state?.let(nav::restore)
        open = java.lang.ref.WeakReference(this)
        setContent {
            val theme = resolveTheme(app.prefs)
            LaunchedEffect(theme.dark) {
                val none = android.graphics.Color.TRANSPARENT
                val bars = if (theme.dark) SystemBarStyle.dark(none) else SystemBarStyle.light(none, none)
                enableEdgeToEdge(bars, bars)
            }
            MyTheme(theme) {
                val videosLoaded = app.library.videos.collectAsState().value != null
                var introTimedOut by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay(450)
                    introTimedOut = true
                }
                val showIntro = !introTimedOut && canRead && !videosLoaded
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    if (!canRead) AccessScreen(this@MainActivity) else {
                        BackHandler(nav.stack.size > 1) { nav.back() }
                        val holder = rememberSaveableStateHolder()
                        val screen = nav.stack.last()
                        // A search that was left starts empty next time.
                        LaunchedEffect(screen) { if (screen == Screen.Home) holder.removeState("2${Screen.Search}") }
                        val secure = screen is Screen.Private
                        DisposableEffect(secure) {
                            if (secure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                            onDispose { }
                        }
                        holder.SaveableStateProvider("${nav.stack.size}$screen") { ShowScreen(this@MainActivity, screen) }
                    }
                    app.work?.let { (what, part) ->
                        androidx.compose.material3.AlertDialog({}, {}, title = { Text(what) }, text = { LinearProgressIndicator({ part }, Modifier.fillMaxWidth().height(6.dp)) })
                    }
                    ToastOverlay(app.notice, bottomPadding = 76.dp, actionLabel = app.noticeActionLabel, onAction = app::triggerNoticeAction)
                    AnimatedVisibility(showIntro, exit = fadeOut(tween(150))) {
                        IntroOverlay()
                    }
                }
            }
        }
    }

    override fun onStart() { super.onStart(); refreshAccess() }

    override fun onResume() {
        super.onResume()
        // Returning from the player resets the tap guard so picking another channel or video responds on the first tap.
        lastLaunchAt = 0L
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        nav.save(outState)
        carried = Bundle(outState)
    }

    override fun onDestroy() {
        // Left on purpose: the next start begins at home.
        if (isFinishing && !madeWay && alive().let { it == null || it === this }) carried = null
        if (open?.get() === this) open = null
        super.onDestroy()
    }

    private fun refreshAccess() {
        val all = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()
        canRead = all || readPermissions().any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        canWrite = app.files.canWrite()
        if (canRead) app.library.refresh()
    }

    private fun readPermissions() = if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO) else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    fun askMedia() = ask.launch((readPermissions() + listOfNotNull(
        Manifest.permission.WRITE_EXTERNAL_STORAGE.takeIf { Build.VERSION.SDK_INT < 30 },
        Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= 33 },
    )).toTypedArray())

    fun askAllFiles() {
        if (Build.VERSION.SDK_INT < 30) { askMedia(); return }
        val uri = Uri.parse("package:$packageName")
        runCatching { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, uri)) }
            .onFailure { runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
    }

    fun openLink(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { app.toast("No browser found") } }

    private var lastLaunchAt = 0L
    private fun allowLaunch(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunchAt < 350L) return false
        lastLaunchAt = now
        return true
    }

    fun openFile() { if (allowLaunch()) pick.launch(arrayOf("video/*", "audio/*", "application/*")) }

    fun choosePlaylist(onPicked: (Uri, String?) -> Unit) {
        onPlaylistPicked = onPicked
        pickPlaylist.launch(arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "application/x-mpegurl", "text/plain", "*/*"))
    }

    fun playVideo(list: List<Media>, at: Int) {
        if (!allowLaunch()) return
        app.hub.play(list, at)
        startActivity(Intent(this, PlayerActivity::class.java).setAction("return"))
    }

    fun playLink(url: String) {
        if (!allowLaunch()) return
        startActivity(Intent(this, PlayerActivity::class.java).setAction("link").setData(Uri.parse(url.trim())))
    }

    fun playMusic(list: List<Media>, at: Int) { app.hub.play(list, at) }

    fun share(items: List<Media>) {
        val uris = ArrayList(items.filter { it.uri.scheme == "content" }.map { it.uri })
        if (uris.isEmpty()) return
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        startActivity(Intent.createChooser(i.setType(if (items.all { it.audio }) "audio/*" else "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    }
}

@Composable
private fun IntroOverlay() {
    BrandLoading("Loading…")
}
