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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import app.myplayer.data.Media
import app.myplayer.ui.*

class MainActivity : ComponentActivity() {
    val app get() = App.get(this)
    var canRead by mutableStateOf(false)
    var canWrite by mutableStateOf(false)
    val nav = Nav()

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
        if (uri != null) startActivity(Intent(this, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(App.scaled(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppTheme)
        super.onCreate(savedInstanceState)
        setContent {
            val theme = themes.getOrElse(app.prefs.theme) { themes[0] }
            LaunchedEffect(theme) {
                val none = android.graphics.Color.TRANSPARENT
                val bars = if (theme.dark) SystemBarStyle.dark(none) else SystemBarStyle.light(none, none)
                enableEdgeToEdge(bars, bars)
            }
            MyTheme(app.prefs.theme) {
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
                    ToastOverlay(app.notice, bottomPadding = 76.dp)
                    AnimatedVisibility(showIntro, exit = fadeOut(tween(150))) {
                        IntroOverlay()
                    }
                }
            }
        }
    }

    override fun onStart() { super.onStart(); refreshAccess() }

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

    fun playMusic(list: List<Media>, at: Int) { app.hub.play(list, at); nav.go(Screen.NowPlaying) }

    fun share(items: List<Media>) {
        val uris = ArrayList(items.filter { it.uri.scheme == "content" }.map { it.uri })
        if (uris.isEmpty()) return
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        startActivity(Intent.createChooser(i.setType(if (items.all { it.audio }) "audio/*" else "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    }
}

@Composable
private fun IntroOverlay() {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Image(
            painterResource(R.drawable.logo_scales),
            null,
            Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            alpha = 0.14f,
        )
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.logo_play), null, Modifier.size(88.dp))
            Text("ZPlayer", Modifier.padding(top = 12.dp), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
            Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("Loading…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(
            "by Huerte",
            Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 16.dp),
            fontSize = 12.sp,
            color = Color(0x88FFFFFF).takeIf { MaterialTheme.colorScheme.background == Color.Black } ?: MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
        )
    }
}
