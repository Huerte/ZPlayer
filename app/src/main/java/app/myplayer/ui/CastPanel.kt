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
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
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
fun CastPanel(
    a: PlayerActivity,
    back: () -> Unit,
    phoneBrightness: Float? = null,
    usingSystemBrightness: Boolean = true,
    onPhoneBrightness: ((Float) -> Unit)? = null,
    onResetBrightness: (() -> Unit)? = null,
) {
    val hub = a.hub
    val finder = remember { Finder(a) }
    Panel(if (hub.tv != null) "Casting" else "Cast to TV", back, end = { SearchAgain(hub, finder) }) {
        CastContent(a, a.app, finder, back, phoneBrightness, usingSystemBrightness, onPhoneBrightness, onResetBrightness)
    }
}

/** The same choice from the channel list: pick the TV once, then every channel tapped plays there. */
@Composable
fun CastSheet(a: Activity, app: App, close: () -> Unit) {
    val finder = remember { Finder(a) }
    Sheet(if (app.hub.tv != null) "Casting" else "Cast to TV", close, handle = true, end = { SearchAgain(app.hub, finder) }) {
        CastContent(a, app, finder, close) { if (app.hub.current?.live != true) app.hub.stop() }
    } // a video left open earlier shouldn't start on the TV
}

@Composable
private fun SearchAgain(hub: PlayerHub, finder: Finder) {
    // Hide discovery spinner/refresh as soon as a TV connection is starting or active so two spinners never appear together.
    if (hub.tv == null && hub.connecting == null) {
        if (finder.searching) CircularProgressIndicator(Modifier.padding(horizontal = 16.dp).size(20.dp), strokeWidth = 2.dp)
        else Btn(Icons.Refresh, "Search again", size = 22) { finder.again() }
    }
}

@Composable
private fun ColumnScope.CastContent(
    a: Activity,
    app: App,
    finder: Finder,
    back: () -> Unit,
    phoneBrightness: Float? = null,
    usingSystemBrightness: Boolean = true,
    onPhoneBrightness: ((Float) -> Unit)? = null,
    onResetBrightness: (() -> Unit)? = null,
    first: () -> Unit = {},
) {
    val hub = app.hub
    val p = app.prefs
    var typing by remember { mutableStateOf(false) }
    var safe by remember { mutableStateOf(sleepsSafely(a)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { safe = sleepsSafely(a) }
    // Pause multicast discovery while connecting or connected so discovery and connection spinners never overlap (and Wi-Fi stays clear for TLS handshake).
    val shouldDiscover = hub.tv == null && hub.connecting == null
    DisposableEffect(shouldDiscover) {
        if (shouldDiscover) finder.start() else finder.stop()
        onDispose { finder.stop() }
    }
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
            val statusText = when {
                !hub.tvLinked -> "Reconnecting to TV…"
                hub.reconnecting -> "Low signal · Reconnecting (${hub.reconnectAttempt}/${hub.reconnectMax})…"
                hub.signalWeak -> "Connected · Stabilizing weak channel signal…"
                else -> "Connected"
            }
            Text(statusText, Modifier.padding(horizontal = 16.dp), color = if (hub.tvLinked && !hub.reconnecting) MaterialTheme.colorScheme.primary else quiet, fontSize = 13.sp)
            TvVolume(hub, tv)
            if (phoneBrightness != null && onPhoneBrightness != null) {
                PhoneDimmer(phoneBrightness, usingSystemBrightness, onPhoneBrightness, onResetBrightness)
            }
            if (hub.current?.live == true || hub.current == null) {
                Spacer(Modifier.height(8.dp))
                if (hub.current != null) {
                    StreamQualityQuickRow(hub)
                    Spacer(Modifier.height(10.dp))
                }
                LiveBufferPicker(hub, p.liveBufferSec)
            }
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

@Composable
private fun PhoneDimmer(value: Float, usingSystem: Boolean, onChange: (Float) -> Unit, onReset: (() -> Unit)?) {
    Column(Modifier.padding(top = 6.dp)) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Phone screen", Modifier.weight(1f), fontSize = 13.sp, color = LocalContentColor.current.copy(alpha = 0.7f))
            if (!usingSystem && onReset != null) {
                Text(
                    "Use system",
                    Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onReset).padding(horizontal = 8.dp, vertical = 2.dp),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Text("System", fontSize = 12.sp, color = LocalContentColor.current.copy(alpha = 0.5f))
            }
        }
        Row(Modifier.padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Sun, null, Modifier.size(20.dp), LocalContentColor.current.copy(alpha = 0.8f))
            Seek(value, 0f..1f, Modifier.weight(1f).padding(horizontal = 10.dp), onChange = onChange)
            Text("${Math.round(value * 100)}", Modifier.width(32.dp), textAlign = TextAlign.End, fontSize = 13.sp)
        }
    }
}

/** Fills the player while the picture is on the TV. Tapping anywhere outside controls opens the TV drawer. */
@Composable
fun OnTv(hub: PlayerHub, name: String, hideSpinner: Boolean = false, open: (() -> Unit)? = null) {
    val a = androidx.compose.ui.platform.LocalContext.current as PlayerActivity
    val p = a.app.prefs
    val loadingOnTv = !hub.tvLinked || hub.buffering || hub.reconnecting
    val signalNote = when {
        hub.reconnecting -> "Keeping $name connected while the stream recovers"
        hub.signalWeak -> "Weak channel signal · Buffering smoothly"
        else -> hub.tvNote
    }
    if (loadingOnTv) {
        Box(Modifier.fillMaxSize()) {
            BrandLoading(
                status = when {
                    !hub.tvLinked -> "Connecting to $name…"
                    hub.reconnecting -> "Low signal · Reconnecting (${hub.reconnectAttempt}/${hub.reconnectMax})…"
                    else -> "Loading on $name…"
                },
                note = signalNote ?: "Tap anywhere for TV controls",
                showSpinner = !hideSpinner,
                modifier = if (open != null) Modifier.semantics { onClick("TV volume and Stop casting") { open(); true } } else Modifier,
            )
            if (hub.reconnecting) {
                Row(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 132.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Pill("Retry now", true) { hub.retryNow() }
                    if (hub.queue.size > 1) Pill("Next channel", false) { hub.next() }
                }
            }
        }
    } else {
        // Centered between the title and the bottom buttons, also when the phone lies flat.
        // Uses accessibility semantics for direct click actions without stealing swipe/tap pointer gestures.
        Column(
            Modifier.fillMaxSize().padding(start = 40.dp, end = 40.dp, top = 52.dp, bottom = 124.dp),
            Arrangement.Center,
            Alignment.CenterHorizontally,
        ) {
            Column(
                if (open != null) Modifier.clip(RoundedCornerShape(16.dp)).semantics { onClick("TV volume and Stop casting") { open(); true } }.padding(24.dp, 14.dp) else Modifier,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Cast, null, Modifier.size(44.dp), MaterialTheme.colorScheme.primary)
                Text("Playing on $name", Modifier.padding(top = 10.dp), color = Color.White, fontSize = 17.sp, textAlign = TextAlign.Center)
                val sub = signalNote ?: "Tap anywhere for TV controls"
                Text(sub, Modifier.padding(top = 6.dp), color = if (hub.signalWeak) Color(0xFFFFB300) else Color(0x99FFFFFF), fontSize = 13.sp, textAlign = TextAlign.Center)
            }
        }
    }
    if (p.askSleep && !sleepsSafely(a)) Ask("Keep casting while the phone sleeps?", "Battery saving can cut off the video when the screen turns off. Android will ask you to allow ZPlayer to keep running.", "Continue", { p.askSleep = false; askBattery(a) }, { p.askSleep = false }, "Not now")
}
