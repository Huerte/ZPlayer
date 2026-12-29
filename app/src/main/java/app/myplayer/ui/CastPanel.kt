// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.myplayer.App
import app.myplayer.PlayerActivity
import app.myplayer.cast.Device
import app.myplayer.cast.Finder
import app.myplayer.player.PlayerHub

private fun sleepsSafely(c: Context) = c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)

/** Opens Android's own question, which the user answers. */
@SuppressLint("BatteryLife")
private fun askBattery(c: Context) {
    runCatching { c.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${c.packageName}"))) }
        .onFailure { runCatching { c.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
}

@Composable
fun CastPanel(a: PlayerActivity, back: () -> Unit) {
    val hub = a.hub
    val finder = remember { Finder(a) }
    Panel(if (hub.tv != null) "Casting" else "Cast to TV", back, end = { SearchAgain(hub, finder) }) { CastContent(a, a.app, finder, back) }
}

/** The same choice from the channel list: pick the TV once, then every channel tapped plays there. */
@Composable
fun CastSheet(a: Activity, app: App, close: () -> Unit) {
    val finder = remember { Finder(a) }
    Sheet(if (app.hub.tv != null) "Casting" else "Cast to TV", close, handle = true, end = { SearchAgain(app.hub, finder) }) { CastContent(a, app, finder, close) { if (app.hub.current?.live != true) app.hub.stop() } } // a video left open earlier shouldn't start on the TV
}

@Composable
private fun SearchAgain(hub: PlayerHub, finder: Finder) {
    if (hub.tv == null) { if (finder.searching) CircularProgressIndicator(Modifier.padding(horizontal = 16.dp).size(20.dp), strokeWidth = 2.dp) else Btn(Icons.Refresh, "Search again", size = 22) { finder.again() } }
}

@Composable
private fun ColumnScope.CastContent(a: Activity, app: App, finder: Finder, back: () -> Unit, first: () -> Unit = {}) {
    val hub = app.hub
    val p = app.prefs
    var typing by remember { mutableStateOf(false) }
    var safe by remember { mutableStateOf(sleepsSafely(a)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { safe = sleepsSafely(a) }
    DisposableEffect(hub.tv == null) { if (hub.tv == null) finder.start(); onDispose { finder.stop() } }
    if (typing) AskText("TV address", p.tvAddress, "Connect", "For example 192.168.1.50", onNo = { typing = false }) { s ->
        typing = false
        val clean = s.trim()
        if (clean.isNotEmpty()) { p.tvAddress = clean; first(); hub.castTo(Device(clean, "TV at ${clean.substringBefore(':')}", "", clean.substringBefore(':'), clean.substringAfter(':', "").toIntOrNull() ?: 8009)) }
    }
    val tv = hub.tv
    run {
        val quiet = LocalContentColor.current.copy(alpha = 0.6f)
        if (tv != null) {
            Text(tv.name, Modifier.padding(16.dp, 6.dp, 16.dp, 2.dp), fontSize = 17.sp)
            Text(if (hub.tvLinked) "Connected" else "Reconnecting…", Modifier.padding(horizontal = 16.dp), color = if (hub.tvLinked) MaterialTheme.colorScheme.primary else quiet, fontSize = 13.sp)
            TvVolume(hub, tv)
            GreenButton("Stop casting", Modifier.padding(16.dp)) { hub.stopCasting(); back() }
            Text(if (hub.current == null) "Tap any channel and it plays on the TV. Tap another one to switch." else "Change subtitles, their timing or their look at any time. The video on the TV keeps playing.", Modifier.padding(16.dp, 4.dp), color = quiet, fontSize = 13.sp)
        } else {
            hub.connecting?.let { n -> Line("Connecting to $n…", "Tap to cancel", Icons.Cast, end = { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }) { hub.cancelCast() } }
            finder.devices.forEach { d -> if (d.name != hub.connecting) Line(d.name, d.model.ifEmpty { d.host }, Icons.Cast) { first(); hub.castTo(d) } }
            if (finder.devices.isEmpty() && hub.connecting == null) Text(if (finder.searching) "Looking for TVs…" else "No TV found. Turn the TV on and connect it to the same Wi-Fi as this phone. It needs Chromecast or Google TV.", Modifier.padding(16.dp, 10.dp), color = quiet, fontSize = 14.sp)
            Line("Enter the TV's address", "If your TV isn't listed", Icons.Link) { typing = true }
        }
        HorizontalDivider(Modifier.padding(16.dp, 8.dp), 0.5.dp, Color(0x64979797))
        if (safe) Line("Works while the phone sleeps", "Battery saving is off for ZPlayer", Icons.Check) { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}"))) }
        else Line("Keep casting while the phone sleeps", "Tap to turn off battery saving for ZPlayer", Icons.Moon) { askBattery(a) }
        if (!safe) Line("If casting stops when the screen is off", "Open the phone's settings and allow background activity for ZPlayer", Icons.Info) { runCatching { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}"))) } }
    }
}

/** The TV's own volume. Swiping on the right half of the player and the volume keys do the same. */
@Composable
private fun TvVolume(hub: PlayerHub, tv: app.myplayer.cast.CastPlayer) {
    val silent = hub.muted || tv.volumeLevel <= 0f
    Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Btn(if (silent) Icons.Mute else Icons.Volume, if (silent) "Unmute TV" else "Mute TV") { if (hub.muted || tv.volumeLevel > 0f) hub.toggleMute() else tv.setLevel(0.2f) }
        Seek(if (hub.muted) 0f else tv.volumeLevel, 0f..1f, Modifier.weight(1f).padding(horizontal = 6.dp)) { v -> hub.setTvLevel(v) }
        Text("${if (silent) 0 else Math.round(tv.volumeLevel * 100)}%", Modifier.width(44.dp), textAlign = TextAlign.End, fontSize = 14.sp)
    }
}

/** Fills the player while the picture is on the TV. A tap on it opens the TV's volume and Stop casting. */
@Composable
fun OnTv(hub: PlayerHub, name: String, open: (() -> Unit)? = null) {
    val a = androidx.compose.ui.platform.LocalContext.current as PlayerActivity
    val p = a.app.prefs
    val loadingOnTv = !hub.tvLinked || hub.buffering
    if (loadingOnTv) {
        BrandLoading(
            status = if (!hub.tvLinked) "Connecting to $name…" else "Loading on $name…",
            note = hub.tvNote,
            onClick = open,
        )
    } else {
        // Centered between the title and the bottom buttons, also when the phone lies flat.
        Column(Modifier.fillMaxSize().padding(start = 40.dp, end = 40.dp, top = 52.dp, bottom = 124.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Column(if (open != null) Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClickLabel = "TV volume and Stop casting", onClick = open).padding(24.dp, 14.dp) else Modifier, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Cast, null, Modifier.size(44.dp), MaterialTheme.colorScheme.primary)
                Text("Playing on $name", Modifier.padding(top = 10.dp), color = Color.White, fontSize = 17.sp, textAlign = TextAlign.Center)
                hub.tvNote?.let { Text(it, Modifier.padding(top = 6.dp), color = Color(0x99FFFFFF), fontSize = 13.sp, textAlign = TextAlign.Center) }
            }
        }
    }
    if (p.askSleep && !sleepsSafely(a)) Ask("Keep casting while the phone sleeps?", "Battery saving can cut off the video when the screen turns off. Android will ask you to allow ZPlayer to keep running.", "Continue", { p.askSleep = false; askBattery(a) }, { p.askSleep = false }, "Not now")
}
