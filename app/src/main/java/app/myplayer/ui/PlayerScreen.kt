// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.ui

import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.myplayer.PlayerActivity
import app.myplayer.data.Prefs
import app.myplayer.player.EnhanceMode
import app.myplayer.player.Looks
import app.myplayer.player.PlayerHub
import app.myplayer.player.Ratio
import app.myplayer.data.OnlineSubtitles
import app.myplayer.data.OpenSubtitles
import app.myplayer.data.SubSource
import app.myplayer.data.Unavailable
import app.myplayer.data.FoundSub
import app.myplayer.data.Db
import app.myplayer.BuildConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

private class Levels(val a: PlayerActivity) {
    val audio: AudioManager = a.getSystemService(AudioManager::class.java)
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    var brightRevision by mutableIntStateOf(0); private set

    /** 0 to 1 is the phone's own volume (or TV volume when casting), 1 to 2 is extra boost on the phone. */
    fun volume(): Float {
        val tv = a.hub.tv
        if (tv != null) return if (a.hub.muted) 0f else tv.volumeLevel.coerceIn(0f, 1f)
        return audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max + a.hub.boost / 100f
    }

    fun setVolume(v: Float) {
        if (a.hub.tv != null) { a.hub.setTvLevel(v.coerceIn(0f, 1f)); return }
        val n = Math.round(v.coerceIn(0f, 1f) * max)
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != n) runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, n, 0) }
        val extra = ((v - 1f).coerceIn(0f, 1f) * 100).toInt()
        if (extra != a.hub.boost) a.hub.setBoost(extra)
    }

    /** Matches the 0-100% scale on the TV and Cast drawer while casting, or phone volume steps locally. */
    fun steps(v: Float): String {
        if (a.hub.tv != null) {
            val pct = if (a.hub.muted && v <= 0f) 0 else Math.round(v.coerceIn(0f, 1f) * 100)
            return "$pct%"
        }
        return "${Math.round(v * max)}"
    }

    fun isSystemBrightness(): Boolean {
        brightRevision
        return a.window.attributes.screenBrightness < 0f
    }

    /** Reads actual normalized display brightness across 255, 1023, 2047, and 4095 OEM hardware scales. */
    fun systemBrightness(): Float = runCatching {
        val p = a.app.prefs
        val raw = Settings.System.getInt(a.contentResolver, Settings.System.SCREEN_BRIGHTNESS).coerceAtLeast(0)
        val resMax = runCatching {
            val id = android.content.res.Resources.getSystem().getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
            if (id != 0) android.content.res.Resources.getSystem().getInteger(id) else 255
        }.getOrDefault(255).coerceAtLeast(255)
        val detected = when {
            raw > 2047 || resMax > 2047 -> maxOf(resMax, 4095)
            raw > 1023 || resMax > 1023 -> maxOf(resMax, 2047)
            raw > 255 || resMax > 255 -> maxOf(resMax, 1023)
            else -> resMax
        }
        if (detected > p.brightnessMaxSeen) p.brightnessMaxSeen = detected
        val scale = maxOf(detected, p.brightnessMaxSeen).toFloat()
        (raw / scale).coerceIn(0f, 1f)
    }.getOrDefault(0.5f)

    fun brightness(): Float {
        brightRevision
        val w = a.window.attributes.screenBrightness
        return if (w >= 0f) ((w - 0.001f) / 0.999f).coerceIn(0f, 1f) else systemBrightness()
    }

    fun setBrightness(v: Float) {
        val clamped = v.coerceIn(0f, 1f)
        a.window.attributes = a.window.attributes.apply {
            screenBrightness = (0.001f + clamped * 0.999f).coerceIn(0.001f, 1f)
        }
        brightRevision++
    }

    fun resetBrightness() {
        if (a.window.attributes.screenBrightness >= 0f) {
            a.window.attributes = a.window.attributes.apply {
                screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            brightRevision++
        }
    }
}

/** The buttons step aside while these show. */
private val SWIPES = setOf("bright", "volume", "seek", "fast", "sub", "subsize")

/** What a gesture shows while the finger moves. */
private class Hint(val kind: String, val value: Float = 0f, val text: String = "", val sub: String = "")

/** The picture settings of the open video. */
private class Look(p: Prefs) {
    var ratio by mutableIntStateOf(if (p.rememberRatio) p.ratio.coerceIn(Ratio.names.indices) else 0)
    var zoom by mutableFloatStateOf(1f)
    var mirror by mutableStateOf(false)
    var night by mutableStateOf(false)
    var enhance by mutableIntStateOf(0)
    var filter by mutableIntStateOf(0)
    var of: String? = null
}

/** Where the subtitle is, so a finger can take hold of it. */
private class Grip(val p: Prefs) {
    var box by mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
    var held by mutableStateOf(false)
    var screen = 1f

    /** A little around the letters counts too. For two fingers it is a wide band, as they rarely both fit on the text. */
    fun hit(at: Offset, two: Boolean = false): Boolean { val b = box ?: return false; return if (two) at.y in b.top - screen * 0.14f..b.bottom + screen * 0.14f else b.inflate(screen * 0.02f).contains(at) }
    fun take() { val b = box ?: return; if (!held) { p.subPosition = place((screen - b.bottom) / screen); held = true } }
    fun move(dy: Float) { p.subPosition = place(p.subPosition - dy / screen) }
    fun size(by: Float) { p.subSize = (p.subSize * by).coerceIn(12f, 44f); move(0f) }
    private fun place(v: Float) = v.coerceIn(0f, (0.97f - (box?.height ?: 0f) / screen).coerceIn(0f, 0.9f))
}

@Composable
fun PlayerScreen(a: PlayerActivity) {
    val hub = a.hub
    val p = a.app.prefs
    val levels = remember { Levels(a) }
    val scope = rememberCoroutineScope()
    val look = remember { Look(p) }
    val grip = remember { Grip(p) }
    var controls by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<Hint?>(null) }
    var label by remember { mutableStateOf<String?>(null) }
    var labelTick by remember { mutableIntStateOf(0) }
    val boostShown = remember { BooleanArray(1) }
    var panels by remember { mutableStateOf(listOf<String>()) }
    var delayBox by remember { mutableStateOf(false) }
    var touch by remember { mutableIntStateOf(0) }
    val open = { n: String -> controls = false; panels = panels + n }
    val back = { panels = panels.dropLast(1) }

    val onCastScreen = hub.tv != null || hub.connecting != null
    LaunchedEffect(Unit) {
        // Heal saved 100% brightness caused by older 255-scale math on 12-bit (4095) OEM panels.
        if (!p.brightnessScaleFixed) {
            p.brightnessScaleFixed = true
            if (p.brightness >= 0.98f && levels.systemBrightness() < 0.5f) p.brightness = -1f
        }
    }
    LaunchedEffect(onCastScreen) {
        // While casting, the phone is a remote control and starts at the user's system brightness.
        if (onCastScreen) levels.resetBrightness()
        else if (p.rememberBrightness && p.brightness >= 0f) levels.setBrightness(p.brightness)
        else levels.resetBrightness()
    }
    // With the picture on the TV there is nothing to uncover here.
    LaunchedEffect(controls, touch, hub.playing, onCastScreen, hub.error != null) {
        if (onCastScreen || hub.error != null) controls = true
        else if (controls && hub.playing) { delay(4000); controls = false }
    }
    var wasConnecting by remember { mutableStateOf(false) }
    LaunchedEffect(hub.connecting != null, hub.tv != null) {
        // Close the Cast picker automatically once a new TV handshake succeeds, matching ChannelsScreen.
        if (wasConnecting && hub.connecting == null && hub.tv != null && panels.lastOrNull() == "cast") {
            panels = panels.dropLast(1)
        }
        wasConnecting = hub.connecting != null
    }
    LaunchedEffect(hub.tv == null) { if (hub.tv != null) { locked = false; if (hub.loopA >= 0) hub.clearLoop() } }
    LaunchedEffect(hub.error != null) { if (hub.error != null) { locked = false; panels = emptyList(); delayBox = false } }
    LaunchedEffect(controls, locked, panels.isEmpty()) { a.bars(controls && !locked && p.showStatus && panels.isEmpty()) }
    LaunchedEffect(hub.message) { hub.message?.let { a.app.toast(it); hub.message = null } }
    LaunchedEffect(p.subSize, p.subColor, p.subBackground, p.subBackAlpha, p.subBorder, p.subShadow, p.subBold, p.subPosition) { hub.pushSubtitles() }
    LaunchedEffect(hub.resumedFrom) { if (hub.resumedFrom != null) { delay(6000); hub.clearResumeHint() } }
    LaunchedEffect(hub.current?.key) { look.zoom = 1f; delayBox = false; if (!p.rememberRatio && hub.current?.key != look.of) look.ratio = 0; look.of = hub.current?.key }
    LaunchedEffect(a.volumeKeys) { if (a.volumeKeys > 0) { hint = Hint("volume", levels.volume(), levels.steps(levels.volume())); delay(1200); hint = null } }
    LaunchedEffect(label, labelTick) { if (label != null) { delay(900); label = null } }
    BackHandler(locked) { controls = true }
    BackHandler(panels.isNotEmpty()) { back() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ a.host }, Modifier.fillMaxSize()) { it.update(look.ratio, hub.videoWidth, hub.videoHeight, look.zoom, look.mirror, Looks.matrix(look.enhance, look.filter)) }
        if (hub.tv != null || hub.connecting != null) Box(Modifier.fillMaxSize().background(Color(0xFF0B0D10)))
        if (look.night && hub.tv == null && hub.connecting == null) Box(Modifier.fillMaxSize().background(Color(0x80000000)))
        if (a.inPip) {
            when {
                hub.tv != null -> OnTv(hub, hub.tv!!.name)
                hub.error != null -> Box(Modifier.fillMaxSize().padding(8.dp), Alignment.Center) {
                    Text("Can't play", color = Color.White, fontSize = 12.sp, textAlign = TextAlign.Center)
                }
                hub.buffering -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
                }
            }
            return@Box
        }

        Box(Modifier.fillMaxSize().pointerInput(locked) {
            gestures(
                p, hub, levels, a, grip, boostShown, { locked },
                {
                    if (hub.tv != null || hub.connecting != null) open("cast")
                    else { controls = !controls; touch++ }
                },
                { hint = it },
                { look.zoom = (look.zoom * it).coerceIn(0.5f, 6f); hint = Hint("zoom", text = "${(look.zoom * 100).toInt()}%") },
                scope,
            )
        })
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            val castDrawerOpen = "cast" in panels
            if (hub.error == null) {
                if (hub.tv != null) OnTv(hub, hub.tv!!.name, hideSpinner = castDrawerOpen && !hub.tvLinked) { open("cast") }
                else if (hub.connecting != null && !castDrawerOpen) {
                    // Only show full-screen connecting spinner when the Cast drawer isn't already showing its own connecting spinner.
                    BrandLoading("Connecting to ${hub.connecting}…", "Tap anywhere for TV controls", Modifier.semantics { onClick("Cast settings") { open("cast"); true } })
                }
            }
            SubtitleLayer(hub, p, grip, a.inPip, controls && !locked && panels.isEmpty() && hub.error == null && !grip.held, preview = "substyle" in panels)
            if ((hub.buffering || hub.reconnecting) && hub.error == null && hub.tv == null && hub.connecting == null) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    if (hub.reconnecting) {
                        Column(
                            Modifier.padding(top = 14.dp).background(Color(0xCC14181F), RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("Low signal · Reconnecting (${hub.reconnectAttempt}/${hub.reconnectMax})…", fontSize = 13.5.sp)
                            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Pill("Retry now", true) { hub.retryNow() }
                                if (hub.queue.size > 1) Pill("Next", false) { hub.next() }
                            }
                        }
                    }
                }
            }
            hint?.let { HintView(it) }
            label?.let {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp)
                        .widthIn(max = 280.dp)
                        .background(Color(0xCC111317), RoundedCornerShape(24.dp))
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        it,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            hub.error?.let { ErrorPanel(a, it, open, Modifier.align(Alignment.Center)) }

            AnimatedVisibility(controls && panels.isEmpty() && hint?.kind !in SWIPES, enter = fadeIn(), exit = fadeOut()) {
                if (hub.error != null) ErrorTopBar(a, open)
                else if (locked) Box(Modifier.fillMaxSize().safeDrawingPadding()) { Btn(Icons.Lock, "Unlock controls", Modifier.align(Alignment.CenterStart).padding(start = 20.dp).background(Color(0x99000000), CircleShape)) { locked = false; touch++ } }
                else Controls(a, look, p.screenshotButton && !delayBox, { touch++ }, { locked = true; touch++ }, { label = it; labelTick++ }, open)
            }
            val low = if (controls && panels.isEmpty()) 128.dp else 20.dp
            Column(Modifier.align(Alignment.BottomStart).safeDrawingPadding().padding(bottom = low), Arrangement.spacedBy(6.dp)) {
                if (hub.resumedFrom != null) Notice("Picked up where you left off.", "Start Over", { hub.clearResumeHint() }) { hub.startOver() }
                if (hub.loopA >= 0) Notice(if (hub.loopB < 0) "A: ${time(hub.loopA)}. Choose the end point." else "AB Repeating ${time(hub.loopA)} - ${time(hub.loopB)}", if (hub.loopB < 0) "Set B" else "Reselect", { hub.clearLoop() }) { if (hub.loopB >= 0) hub.clearLoop(); hub.markLoop() }
            }
            if (delayBox) DelayStrip(hub) { delayBox = false }
            PanelHost(panels.lastOrNull(), { panels = emptyList() }) { name -> PanelContent(a, name, look, levels, back, { n -> panels = panels + n }) { panels = emptyList(); if (it == "delay") delayBox = true } }
        }
    }
    hub.resumePrompt?.let { at -> Ask("Continue playing?", "You stopped at ${time(at)}.", "Continue", { hub.answerResume(true) }, { hub.answerResume(false) }, "Start over") }
}

@Composable
private fun Notice(text: String, action: String, onClose: () -> Unit, onAction: () -> Unit) = Row(Modifier.background(Color(0xB3000000)).height(40.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
    Btn(Icons.Close, "Dismiss", size = 18, onClick = onClose)
    Text(text, fontSize = 14.sp)
    Box(Modifier.padding(horizontal = 12.dp).size(1.dp, 14.dp).background(Color(0x66FFFFFF)))
    Text(action, Modifier.clickable(onClick = onAction).padding(vertical = 8.dp), color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
}

@Composable
private fun HintView(h: Hint) = Box(Modifier.fillMaxSize().safeDrawingPadding()) {
    when (h.kind) {
        "bright", "volume" -> Column(Modifier.align(if (h.kind == "bright") Alignment.CenterEnd else Alignment.CenterStart).padding(horizontal = 44.dp).background(Color(0x99000000), RoundedCornerShape(6.dp)).padding(10.dp, 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(h.text, fontSize = 13.sp, color = if (h.value > 1f) Color(0xFFFFAE00) else Color.White)
            Box(Modifier.padding(vertical = 8.dp).size(6.dp, 106.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x66FFFFFF)), Alignment.BottomCenter) {
                Box(Modifier.fillMaxWidth().fillMaxHeight(h.value.coerceIn(0f, 1f)).background(MaterialTheme.colorScheme.primary))
                if (h.value > 1f) Box(Modifier.fillMaxWidth().fillMaxHeight(h.value - 1f).background(Color(0xFFFFAE00)))
            }
            Icon(if (h.kind == "bright") Icons.Sun else if (h.value <= 0f) Icons.Mute else Icons.Volume, null, Modifier.size(22.dp))
        }
        "sub" -> Unit
        "seek" -> Column(
            Modifier
                .align(Alignment.Center)
                .background(Color(0xB3111317), RoundedCornerShape(16.dp))
                .padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(h.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Text(h.sub, fontSize = 14.sp, color = Color(0xCCFFFFFF))
        }
        "fast" -> Row(Modifier.align(Alignment.TopCenter).padding(top = 20.dp).background(Color(0xCC111317), RoundedCornerShape(18.dp)).padding(14.dp, 7.dp), verticalAlignment = Alignment.CenterVertically) { Text("${h.text} speed", fontSize = 13.5.sp, fontWeight = FontWeight.Medium); Icon(Icons.Next, null, Modifier.padding(start = 6.dp).size(15.dp)) }
        "skip" -> Column(Modifier.align(BiasAlignment(h.value * 0.7f, 0f)).size(84.dp).background(Color(0x99111317), CircleShape), Arrangement.Center, Alignment.CenterHorizontally) {
            Icon(Icons.Play, null, Modifier.size(26.dp).graphicsLayer { scaleX = h.value }); Text(h.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
        else -> Box(
            Modifier
                .align(Alignment.Center)
                .padding(horizontal = 32.dp)
                .background(Color(0xCC111317), RoundedCornerShape(20.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(h.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun toggleMediaFavorite(a: PlayerActivity): Pair<Boolean, (() -> Unit)?> {
    val m = a.hub.current ?: return false to null
    val db = a.app.db
    val version by db.version.collectAsState()
    val local = m.path.isNotEmpty() && m.uri.scheme != "vault"
    val webStream = m.uri.scheme == "http" || m.uri.scheme == "https"
    if (!m.live && !local) return false to null
    val liked = if (m.live) m.uri.toString() in a.app.channels.favorites else remember(version, m.path) { db.isFavorite(m.path) }
    val act: () -> Unit = {
        if (m.live) {
            val url = m.uri.toString()
            val wasLiked = url in a.app.channels.favorites
            a.app.channels.toggleFavorite(url)
            if (wasLiked) a.app.toast("Removed from favorites", "Undo") { if (url !in a.app.channels.favorites) a.app.channels.toggleFavorite(url) }
            else a.app.toast("Added to favorites")
        } else {
            val wasLiked = db.isFavorite(m.path)
            if (wasLiked) {
                db.removeFromPlaylist(Db.FAVORITES, listOf(m.path))
                a.app.toast("Removed from favorites", "Undo") { db.addToPlaylist(Db.FAVORITES, listOf(m.path)) }
            } else {
                db.addToPlaylist(Db.FAVORITES, listOf(m.path))
                a.app.toast("Added to favorites")
            }
        }
    }
    return liked to act
}

@Composable
private fun ErrorTopBar(a: PlayerActivity, open: (String) -> Unit) {
    val hub = a.hub
    val name = hub.current?.let { if (it.live) it.name else it.name.ifEmpty { it.title } }.orEmpty()
    val (liked, onLike) = toggleMediaFavorite(a)
    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent))).safeDrawingPadding().height(48.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Btn(Icons.Back, "Back") { a.leave() }
            Text(name, Modifier.weight(1f).padding(start = 4.dp, end = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
            if (onLike != null) Btn(if (liked) Icons.Heart else Icons.HeartLine, if (liked) "Remove from favorites" else "Add to favorites", tint = if (liked) MaterialTheme.colorScheme.primary else Color.White, onClick = onLike)
            Btn(Icons.Cast, if (hub.tv != null) "Casting" else "Cast", tint = if (hub.tv != null || hub.connecting != null) MaterialTheme.colorScheme.primary else Color.White) { open("cast") }
            if (hub.queue.size > 1) Btn(Icons.Playlist, "Playing queue") { open("queue") }
            Btn(Icons.More, "More") { open("more") }
        }
    }
}

@Composable
private fun ErrorPanel(a: PlayerActivity, text: String, open: (String) -> Unit, modifier: Modifier) {
    val hub = a.hub
    val live = hub.current?.live == true
    var autoRetry by remember(hub.current?.key) { mutableStateOf(live) }
    var countdown by remember(hub.current?.key, text, autoRetry) { mutableIntStateOf(10) }
    LaunchedEffect(live, autoRetry, hub.current?.key, text) {
        if (!live || !autoRetry) return@LaunchedEffect
        while (countdown > 0) {
            delay(1000)
            countdown--
        }
        hub.retry()
    }
    Column(modifier.padding(horizontal = 28.dp, vertical = 56.dp).widthIn(max = 420.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        hub.tv?.let { tv ->
            Row(
                Modifier.padding(bottom = 14.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)).border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(16.dp)).clickable { open("cast") }.padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Cast, null, Modifier.size(16.dp), MaterialTheme.colorScheme.primary)
                Text("Still connected to ${tv.name}", fontSize = 13.sp, color = Color.White)
            }
        }
        Text(if (live) "Can't play this channel" else "Can't play this video", fontSize = 20.sp, textAlign = TextAlign.Center)
        Text(text, Modifier.padding(top = 12.dp, bottom = if (live) 6.dp else 16.dp), color = Color(0xB3FFFFFF), textAlign = TextAlign.Center)
        if (live) {
            Row(Modifier.padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (autoRetry) "Retrying automatically in ${countdown}s…" else "Auto-retry paused",
                    fontSize = 13.sp,
                    color = if (autoRetry) MaterialTheme.colorScheme.primary else Color(0x99FFFFFF),
                )
                Text(
                    if (autoRetry) "Pause" else "Auto-retry",
                    Modifier.clip(RoundedCornerShape(10.dp)).clickable { autoRetry = !autoRetry }.padding(horizontal = 8.dp, vertical = 4.dp),
                    fontSize = 13.sp,
                    color = Color.White,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (hub.index > 0) Pill("Previous", false) { hub.previous() }
            else Pill("Close", false) { a.dismissError() }
            Pill("Try again", true) { hub.retry() }
            if (hub.queue.size > 1) Pill("Next", false) { hub.next() }
        }
        if (hub.queue.size > 1) {
            Text(
                if (live) "Pick another channel" else "Open playing queue",
                Modifier.padding(top = 14.dp).clip(RoundedCornerShape(14.dp)).clickable { open("queue") }.padding(horizontal = 14.dp, vertical = 6.dp),
                color = MaterialTheme.colorScheme.primary,
                fontSize = 14.sp,
            )
        }
    }
}

// Touch

/** One handler for every gesture, so taps, holds, swipes and pinches can't fight each other. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.gestures(
    p: Prefs, hub: PlayerHub, levels: Levels, a: PlayerActivity, grip: Grip, boostShown: BooleanArray, locked: () -> Boolean,
    onTap: () -> Unit, hint: (Hint?) -> Unit, onZoom: (Float) -> Unit, scope: kotlinx.coroutines.CoroutineScope,
) {
    val slop = viewConfiguration.touchSlop
    var lastTap = 0L
    var lastSide = 0
    var tapJob: kotlinx.coroutines.Job? = null
    var total = 0
    awaitEachGesture {
        val down = awaitFirstDown()
        val start = down.position
        var mode = "" // seek, bright, volume, zoom, fast, sub, subsize
        val onText = hub.tv == null && grip.hit(start)
        var base = 0f
        var last = 0f
        var target = 0L
        var moved = Offset.Zero
        val hold = scope.launch {
            delay(450)
            if (p.longPress && !onText && mode.isEmpty() && !locked() && hub.tv == null && hub.playing && !hub.isLive()) {
                mode = "fast"
                hub.setRate(p.longPressSpeed)
                if (p.longPressVibrate) buzz(a)
                hint(Hint("fast", text = speedText(p.longPressSpeed)))
            }
        }
        while (true) {
            val e = awaitPointerEvent()
            val fingers = e.changes.count { it.pressed }
            if (fingers == 0) break
            if (locked()) continue
            if (fingers >= 2 && hub.tv == null && (mode == "sub" || mode == "subsize" || mode.isEmpty() && (onText || grip.hit(e.calculateCentroid(), true)))) {
                hold.cancel(); mode = "subsize"; grip.take()
                grip.size(e.calculateZoom()); grip.move(e.calculatePan().y)
                hint(Hint("subsize", text = "Subtitle size ${Math.round(p.subSize)}"))
                e.changes.forEach { it.consume() }
                continue
            }
            if (fingers >= 2 && p.pinchZoom && hub.tv == null && (mode.isEmpty() || mode == "zoom")) {
                hold.cancel(); mode = "zoom"
                val z = e.calculateZoom()
                if (z != 1f) onZoom(z)
                e.changes.forEach { it.consume() }
                continue
            }
            val c = e.changes.first()
            moved = c.position - start
            if (mode.isEmpty() && moved.getDistance() > slop * 1.5f) {
                hold.cancel()
                // Swipes from the edges belong to the system bars and the back gesture.
                val edge = start.y < size.height * 0.06f || start.y > size.height * 0.94f
                mode = when {
                    onText && abs(moved.y) >= abs(moved.x) -> "sub"
                    edge -> "none"
                    abs(moved.x) > abs(moved.y) -> if (p.gestureSeek && hub.duration > 0 && !hub.isLive()) "seek" else "none"
                    start.x < size.width / 2 -> if (p.gestureBrightness) "bright" else "none"
                    else -> if (p.gestureVolume) "volume" else "none"
                }
                base = if (mode == "bright") levels.brightness() else if (mode == "volume") levels.volume() else 0f
                last = base
                if (mode == "seek") target = hub.position
                if (mode == "sub") { grip.take(); hint(Hint("sub")) }
            }
            if (!c.positionChanged()) continue
            when (mode) {
                "sub" -> grip.move(c.position.y - c.previousPosition.y)
                "bright" -> {
                    val v = (base - moved.y / (size.height * 0.7f)).coerceIn(0f, 1f)
                    levels.setBrightness(v)
                    hint(Hint("bright", v, "${Math.round(v * 100)}%"))
                }
                "volume" -> {
                    val tv = hub.tv != null
                    val v = (base - moved.y / (size.height * 0.7f)).coerceIn(0f, if (tv) 1f else 2f)
                    // Like the original: a nudge at the phone's maximum, then the same small count goes on into the boost.
                    if (!tv && last < 1f && v >= 1f) { buzz(a); if (!boostShown[0]) { boostShown[0] = true; a.app.toast("Keep sliding for extra volume, up to 200%.") } }
                    last = v
                    levels.setVolume(v)
                    hint(Hint("volume", v, levels.steps(v)))
                }
                "seek" -> {
                    // A full-width swipe covers 90 seconds, or the whole of a shorter video.
                    val span = minOf(90_000L, hub.duration)
                    target = (hub.position + (moved.x / size.width * span).toLong()).coerceIn(0, hub.duration)
                    val d = target - hub.position
                    hint(Hint("seek", text = time(target), sub = "[${if (d < 0) "-" else "+"}${time(abs(d))}]"))
                }
            }
            c.consume()
        }
        hold.cancel()
        when (mode) {
            "fast" -> { hub.setRate(hub.speed); hint(null) }
            "seek" -> { hub.seekTo(target); hint(null) }
            "bright" -> {
                if (p.rememberBrightness && hub.tv == null && hub.connecting == null) p.brightness = levels.brightness()
                scope.launch { delay(400); hint(null) }
            }
            "sub" -> { grip.held = false; hint(null) }
            "subsize" -> { grip.held = false; p.subSize = Math.round(p.subSize).toFloat(); scope.launch { delay(500); hint(null) } }
            "volume", "zoom" -> scope.launch { delay(500); hint(null) }
            "" -> {
                val onCast = hub.tv != null || hub.connecting != null
                val live = hub.isLive()
                val now = System.currentTimeMillis()
                val side = if (start.x < size.width / 3) -1 else if (start.x > size.width * 2 / 3) 1 else 0
                val canDoubleTap = !locked() && p.doubleTapSeek && (!live || (!onCast && side == 0)) && (!onCast || side != 0)
                if (canDoubleTap && now - lastTap < 300 && side == lastSide) {
                    tapJob?.cancel()
                    lastTap = now // further quick taps keep adding
                    if (side == 0) hub.toggle() else {
                        total += side * p.seekSeconds
                        hub.seekBy(side * p.seekSeconds * 1000L)
                        hint(Hint("skip", side.toFloat(), "${abs(total)}s"))
                    }
                    tapJob = scope.launch { delay(700); hint(null); total = 0 }
                } else if (!canDoubleTap) {
                    tapJob?.cancel()
                    lastTap = 0L
                    onTap()
                } else {
                    lastTap = now; lastSide = side; total = 0
                    tapJob = scope.launch { delay(300); onTap() }
                }
            }
        }
    }
}

private fun buzz(c: Context) {
    val v = c.getSystemService(Vibrator::class.java) ?: return
    if (Build.VERSION.SDK_INT >= 29) v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)) else v.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
}

// Controls

/** The dark circles under the title. */
@Composable
private fun Tool(icon: ImageVector?, name: String, on: Boolean, labels: Boolean, text: String = "", onClick: () -> Unit) = Column(Modifier.width(if (labels) 72.dp else 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.size(40.dp).clip(CircleShape).background(if (on) MaterialTheme.colorScheme.primary else Color(0xB3202020)).clickable(onClickLabel = name, onClick = onClick), Alignment.Center) {
        if (icon != null) Icon(icon, name, Modifier.size(24.dp), Color.White) else Text(text, color = Color.White, fontSize = fixed(15), fontWeight = FontWeight.Bold)
    }
    if (labels) Text(name, Modifier.padding(top = 5.dp, start = 2.dp, end = 2.dp), color = Color.White, fontSize = fixed(11), lineHeight = fixed(13), textAlign = TextAlign.Center, maxLines = 2, style = TextStyle(shadow = Shadow(Color.Black, Offset(1f, 1f), 3f)))
}

private var expanded by mutableStateOf(false)

@Composable
private fun Controls(a: PlayerActivity, look: Look, camera: Boolean, touched: () -> Unit, onLock: () -> Unit, say: (String) -> Unit, open: (String) -> Unit) {
    val hub = a.hub
    val p = a.app.prefs
    val shade = Color(0x99000000)
    val live = hub.isLive()
    val casting = hub.tv != null // only what also works on the TV
    val wide = LocalConfiguration.current.screenWidthDp >= 480
    val name = hub.current?.let { if (it.live) it.name else it.name.ifEmpty { it.title } }.orEmpty()
    val (liked, onLike) = toggleMediaFavorite(a)
    var drag by remember { mutableStateOf<Float?>(null) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(shade, Color.Transparent))).safeDrawingPadding().padding(bottom = 24.dp)) {
            Row(Modifier.height(48.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Btn(Icons.Back, "Back") { a.leave() }
                if (wide) Text(name, Modifier.weight(1f).padding(start = 4.dp, end = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp) else Spacer(Modifier.weight(1f))
                if (onLike != null && (live || casting)) {
                    Btn(if (liked) Icons.Heart else Icons.HeartLine, if (liked) "Remove from favorites" else "Add to favorites", tint = if (liked) MaterialTheme.colorScheme.primary else Color.White) { onLike(); touched() }
                }
                Btn(Icons.Cast, if (hub.tv != null) "Casting" else "Cast", tint = if (hub.tv != null || hub.connecting != null) MaterialTheme.colorScheme.primary else Color.White) { open("cast") }
                if (!casting) Btn(Icons.Enhance, "Visual Enhancer", tint = if (hub.enhancerActive || look.enhance > 0) MaterialTheme.colorScheme.primary else Color.White) { open("enhance") }
                Btn(Icons.CC, "Subtitle") { open("subtitle") }
                Btn(Icons.Playlist, "Playing queue") { open("queue") }
                Btn(Icons.More, "More") { open("more") }
            }
            // Upright there is no room for the title between the buttons.
            if (!wide) Text(name, Modifier.padding(horizontal = 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
            if (!casting) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 4.dp, top = 6.dp)) {
                if (expanded) {
                    Tool(Icons.Moon, "Night Mode", look.night, true) { look.night = !look.night; touched() }
                    if (!live) Tool(Icons.AB, "AB Repeat", hub.loopA >= 0, true) { hub.markLoop(); touched() }
                    Tool(Icons.PopUp, "Pop-up Play", false, true) { a.floatWindow() }
                    Tool(Icons.Equalizer, "Equalizer", p.eqOn, true) { open("eq") }
                    Tool(Icons.Mirror, "Mirror", look.mirror, true) { look.mirror = !look.mirror; touched() }
                }
                // Shows what a tap switches to.
                val lying = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                Tool(if (lying) Icons.Upright else Icons.Lying, if (lying) "Portrait" else "Landscape", false, expanded) { a.rotate(); say(if (lying) "Locked to portrait" else "Locked to landscape"); touched() }
                Tool(Icons.Mute, "Mute", hub.muted, expanded) { hub.toggleMute(); touched() }
                Tool(Icons.Headphones, "Background", p.backgroundPlay, expanded) { p.backgroundPlay = !p.backgroundPlay; say(if (p.backgroundPlay) "Background play on" else "Background play off"); touched() }
                if (!live) Tool(null, "Speed", hub.speed != 1f, expanded, speedText(hub.speed).uppercase()) { open("speed") }
                Box(Modifier.size(36.dp, 40.dp).clickable(onClickLabel = if (expanded) "Fewer tools" else "More tools") { expanded = !expanded; touched() }, Alignment.Center) { Icon(Icons.Right, if (expanded) "Fewer tools" else "More tools", Modifier.size(20.dp).graphicsLayer { if (expanded) rotationZ = 180f }) }
            }
        }
        if (camera && !casting) Btn(Icons.Camera, "Screenshot", Modifier.align(Alignment.CenterEnd).safeDrawingPadding().padding(end = 8.dp)) { a.screenshot(); touched() }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, shade))).safeDrawingPadding().padding(top = 20.dp, bottom = 6.dp)) {
            val length = hub.duration.coerceAtLeast(1).toFloat()
            val at = drag?.toLong() ?: hub.position
            if (live) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.clip(RoundedCornerShape(12.dp)).clickable { open("more"); touched() }.padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).background(if (hub.reconnecting) Color(0xFFFFB300) else Color.Red, CircleShape))
                        Text("LIVE · ${p.liveBufferSec}s", Modifier.padding(start = 6.dp), fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    }
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            hub.qualityBadge(),
                            Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0x26FFFFFF)).clickable { open("quality"); touched() }.padding(horizontal = 9.dp, vertical = 4.dp),
                            fontSize = 11.5.sp,
                            color = if (hub.pinnedQualityId != null) MaterialTheme.colorScheme.primary else Color.White,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            "Guide",
                            Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0x26FFFFFF)).clickable { open("epg"); touched() }.padding(horizontal = 9.dp, vertical = 4.dp),
                            fontSize = 11.5.sp,
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            "Catch up",
                            Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0x26FFFFFF)).clickable { hub.jumpToLive(); touched() }.padding(horizontal = 9.dp, vertical = 4.dp),
                            fontSize = 11.5.sp,
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
            else Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(time(at), Modifier.widthIn(min = 40.dp), fontSize = 13.sp)
                Seek(drag ?: hub.position.toFloat(), 0f..length, Modifier.weight(1f).padding(horizontal = 10.dp), listOf(hub.loopA, hub.loopB).filter { it >= 0 }.map { it.toFloat() }, { drag?.let { hub.seekTo(it.toLong()) }; drag = null }) { drag = it; touched() }
                Text(if (p.remainingTime) "-${time(hub.duration - at)}" else time(hub.duration), Modifier.clickable { p.remainingTime = !p.remainingTime; touched() }.padding(vertical = 4.dp), fontSize = 13.sp)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val small = Modifier.size(42.dp)
                val half = Modifier.weight(1f)
                Row(half, Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    if (casting) Spacer(small) else Btn(Icons.Unlock, "Lock controls", small, onClick = onLock)
                    if (!live) SkipBtn(-p.seekSeconds) { hub.seekBy(-p.seekSeconds * 1000L); touched() }
                    Btn(Icons.Previous, "Previous", small, size = 32) { hub.previous(); touched() }
                    Spacer(Modifier.width(0.dp))
                }
                PlayCircle(hub.wantsPlay && !hub.ended, 46) { hub.toggle(); touched() }
                Row(half, Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Spacer(Modifier.width(0.dp))
                    Btn(Icons.Next, "Next", small, size = 32) { hub.next(); touched() }
                    if (!live) { SkipBtn(p.seekSeconds) { hub.seekBy(p.seekSeconds * 1000L); touched() }; if (wide && !casting) Text("Speed", Modifier.clickable { open("speed") }.padding(2.dp, 10.dp), fontSize = fixed(14), fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false) }
                    if (casting) { if (live) Spacer(small) else Box(small.clip(CircleShape).clickable(onClickLabel = "Speed") { open("speed") }, Alignment.Center) { Text(speedText(hub.speed).uppercase(), fontSize = fixed(14), fontWeight = FontWeight.Medium, maxLines = 1, color = if (hub.speed != 1f) MaterialTheme.colorScheme.primary else Color.White) } }
                    else Btn(ratioIcon(look.ratio), "Ratio", small) {
                        if (p.ratioOnTap) { look.ratio = RATIO_ORDER[(RATIO_ORDER.indexOf(look.ratio) + 1) % RATIO_ORDER.size]; if (p.rememberRatio) p.ratio = look.ratio; look.zoom = 1f; say(Ratio.names[look.ratio]); touched() } else open("ratio")
                    }
                }
            }
        }
    }
}

private val RATIO_ORDER = listOf(0, 1, 2) // Fit, Fill, Stretch
private val SCREEN_RATIOS = listOf(0, 1, 2, 3) // Fit, Fill, Stretch, 1:1
private fun ratioIcon(i: Int) = when (i) { 1 -> Icons.RatioFill; 2 -> Icons.RatioStretch; 3 -> Icons.RatioOriginal; else -> Icons.Ratio }

// Panels: the right half of a wide screen, or the lower part of a tall one

@Composable
private fun PanelHost(name: String?, close: () -> Unit, content: @Composable (String) -> Unit) {
    val wide = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    var last by remember { mutableStateOf("") }
    if (name != null) last = name
    Box(Modifier.fillMaxSize()) {
        if (name != null) Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume(); close() } })
        AnimatedVisibility(name != null, Modifier.align(if (wide) Alignment.CenterEnd else Alignment.BottomCenter), if (wide) slideInHorizontally { it } else slideInVertically { it }, if (wide) slideOutHorizontally { it } else slideOutVertically { it }) {
            val look = if (wide) Modifier.fillMaxHeight().fillMaxWidth(0.5f).background(Brush.horizontalGradient(listOf(Color(0xE0101010), Color(0xF2101010)))).safeDrawingPadding().padding(horizontal = 8.dp)
            else Modifier.fillMaxWidth().fillMaxHeight(0.58f).clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)).background(Color(0xFF2A2A2B)).navigationBarsPadding().imePadding()
            Box(look.pointerInput(Unit) { awaitEachGesture { awaitFirstDown(false) } }) { content(last) }
        }
    }
}

@Composable
fun Panel(title: String, back: () -> Unit, end: @Composable RowScope.() -> Unit = {}, scroll: Boolean = true, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize()) {
    Row(Modifier.height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        Btn(Icons.Back, "Back", onClick = back)
        Text(title, Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        end()
        Spacer(Modifier.width(12.dp))
    }
    Column(if (scroll) Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp) else Modifier.weight(1f), content = content)
}

@Composable private fun Rule() = HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), 0.5.dp, Color(0x64979797))
@Composable private fun Head(text: String) = Text(text, Modifier.padding(16.dp, 10.dp), fontSize = 15.sp)
@Composable private fun Arrow(modifier: Modifier = Modifier) = Icon(Icons.Right, null, modifier.size(18.dp))

@Composable
private fun PanelContent(a: PlayerActivity, name: String, look: Look, levels: Levels, back: () -> Unit, open: (String) -> Unit, leave: (String) -> Unit) {
    val hub = a.hub
    val p = a.app.prefs
    when (name) {
        "more" -> MorePanel(a, look, levels, back, open, leave)
        "quality" -> QualityPanel(a, back)
        "cast" -> CastPanel(
            a,
            back,
            phoneBrightness = levels.brightness(),
            usingSystemBrightness = levels.isSystemBrightness(),
            onPhoneBrightness = { levels.setBrightness(it) },
            onResetBrightness = { levels.resetBrightness() },
        )
        "subtitle" -> SubtitlePanel(a, back, open, leave)
        "subselect" -> SelectPanel(a, back)
        "subfiles" -> FilesPanel(a, back, leave)
        "online" -> OnlinePanel(a, back, open)
        "sublanguage" -> LanguagePanel(p, back)
        "substyle" -> StylePanel(p, back)
        "audio" -> Panel("Select Audio Track", back) {
            if (hub.audioTracks.isEmpty()) Text("No audio track", Modifier.padding(16.dp), color = Color(0x99FFFFFF))
            Choices(hub.audioTracks.map { it.name }, hub.audioTracks.indexOfFirst { it.selected }) { hub.selectAudio(hub.audioTracks[it].id) }
            Rule(); Head("Audio delay"); Steps(hub.audioDelay) { hub.setDelays(it, hub.subtitleDelay) }
        }
        "speed" -> Panel("Speed", back) {
            SpeedPanel(hub)
            if (hub.tv == null) Line("Advanced settings", end = { Arrow() }) { open("speedmore") }
        }
        "speedmore" -> Panel("Advanced settings", back) {
            SwitchLine("Remember speed", "Use this speed for every video", p.rememberSpeed) { p.rememberSpeed = it }
            SwitchLine("Hold the picture to speed up", null, p.longPress) { p.longPress = it }
            if (p.longPress) { Head("Long-press speed"); Pills(LONG_SPEEDS.map(::speedText), LONG_SPEEDS.indexOf(p.longPressSpeed), 5) { p.longPressSpeed = LONG_SPEEDS[it] } }
            SwitchLine("Long press vibration", null, p.longPressVibrate) { p.longPressVibrate = it }
        }
        "ratio" -> Panel("Ratio", back) {
            val set = { i: Int -> look.ratio = i; look.zoom = 1f; if (p.rememberRatio) p.ratio = i }
            Head("Screen")
            Row(Modifier.padding(horizontal = 6.dp)) { SCREEN_RATIOS.forEach { i -> Round(ratioIcon(i), Ratio.names[i], look.ratio == i, true) { set(i) } } }
            for ((t, range) in listOf("Standard" to 4..9, "Cinema" to 10..13)) {
                Head(t)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(20.dp)) { range.forEach { i ->
                    Box(Modifier.size(46.dp).clip(CircleShape).background(if (look.ratio == i) MaterialTheme.colorScheme.primary else Color(0xFF333333)).clickable { set(i) }, Alignment.Center) { Text(Ratio.names[i], fontSize = 12.sp) }
                } }
            }
            Rule()
            SwitchLine("Remember ratio", null, p.rememberRatio) { p.rememberRatio = it; if (it) p.ratio = look.ratio }
            SwitchLine("Change ratio with one tap", "Off: the ratio button opens this page", p.ratioOnTap) { p.ratioOnTap = it }
        }
        "timer" -> Panel("Timer", back) { SleepPanel(hub) { leave("") } }
        "queue" -> {
            val folder = hub.current?.folder?.substringAfterLast('/').orEmpty().ifEmpty { "Playing queue" }
            Panel("$folder (${hub.queue.size})", back, end = {
                Row(Modifier.clickable { p.repeat = REPEAT_ORDER[(REPEAT_ORDER.indexOf(p.repeat) + 1) % 5] }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) { Text(repeatName(p.repeat), fontSize = 13.sp); Icon(repeatIcon(p.repeat), null, Modifier.padding(start = 6.dp).size(20.dp)) }
            }, scroll = false) { QueueList(hub, Modifier.weight(1f)) }
        }
        "eq" -> Panel("Equalizer", back, end = { Knob(p.eqOn, Modifier.clickable { p.eqOn = !p.eqOn; hub.effects.apply() }) }, scroll = false) { EqualizerPanel(a.app, Modifier.weight(1f), false) }
        "enhance" -> EnhancePanel(a, look, back)
        "epg" -> Panel("TV Guide", back, scroll = false) {
            val ch = hub.current?.uri?.toString()?.let { a.app.channels.find(it) }
            EpgGuideBody(a.app, ch, Modifier.weight(1f))
        }
        "filter" -> Panel("Color Filter", back) { Text("Makes colors easier to tell apart if you are colorblind.", Modifier.padding(16.dp, 4.dp), fontSize = 13.sp, color = Color(0x99FFFFFF)); Choices(Looks.filterNames, look.filter) { look.filter = it } }
        "bookmark" -> BookmarkPanel(a, back)
        "info" -> Panel("Properties", back) {
            val m = hub.current
            if (m != null) listOf("File" to m.name, "Location" to if (m.uri.scheme == "vault") "Private Folder" else if (m.live) "Live channel" else place(m.folder).ifEmpty { m.uri.toString() }, "Size" to if (m.size > 0) bytes(m.size) else "", "Date" to if (m.path.isNotEmpty()) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(m.date)) else "",
                "Format" to if (m.live) "" else m.name.substringAfterLast('.', "").uppercase(), "Resolution" to if (hub.videoWidth > 0) "${hub.videoWidth} × ${hub.videoHeight}" else "", "Length" to if (hub.duration > 0) time(hub.duration) else "",
                "Player" to if (!hub.onVlc) "Media3" else "VLC").filter { it.second.isNotEmpty() }.forEach { (k, v) -> Property(k, v) }
        }
    }
}

/** Outlined circle with a label, four in a row. */
@Composable
private fun Round(icon: ImageVector, label: String, on: Boolean = false, filled: Boolean = false, onClick: () -> Unit) = Column(Modifier.width(76.dp).clickable(onClick = onClick).padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    val green = MaterialTheme.colorScheme.primary
    Box(Modifier.size(40.dp).then(if (filled) Modifier.background(if (on) green else Color(0xFF333333), CircleShape) else Modifier.border(1.dp, if (on) green else Color(0x80FFFFFF), CircleShape)), Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), if (on && !filled) green else Color.White) }
    Text(label, Modifier.padding(top = 7.dp), fontSize = fixed(12), lineHeight = fixed(14), textAlign = TextAlign.Center, color = if (on) green else Color.White)
}

@Composable
private fun Fours(content: List<@Composable () -> Unit>) = content.chunked(4).forEach { row -> Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), Arrangement.SpaceBetween) { row.forEach { it() }; repeat(4 - row.size) { Spacer(Modifier.width(76.dp)) } } }

@Composable
private fun MorePanel(a: PlayerActivity, look: Look, levels: Levels, back: () -> Unit, open: (String) -> Unit, leave: (String) -> Unit) {
    val hub = a.hub
    val p = a.app.prefs
    val db = a.app.db
    val m = hub.current ?: return
    val live = hub.isLive()
    val local = m.path.isNotEmpty() && m.uri.scheme != "vault"
    val webStream = m.uri.scheme == "http" || m.uri.scheme == "https"
    val here = hub.tv == null // the rest does nothing for a picture on the TV
    val version by db.version.collectAsState()
    val liked = if (m.live) m.uri.toString() in a.app.channels.favorites else remember(version, m.path) { local && db.isFavorite(m.path) }
    var delete by remember { mutableStateOf(false) }
    var bright by remember { mutableFloatStateOf(levels.brightness()) }
    var loud by remember { mutableFloatStateOf(levels.volume()) }
    if (delete) Ask("Delete", "Move ${m.name} to Trash?", "Delete", { delete = false; a.app.trash(listOf(m)) }, { delete = false })
    Panel("More", back) {
        Fours(listOfNotNull(
            if (here) ({ Round(Icons.Music, "Audio Track") { open("audio") } }) else null,
            { Round(Icons.CC, "Subtitle") { open("subtitle") } },
            if (here) ({ Round(Icons.Headphones, "Background Play", p.backgroundPlay) { p.backgroundPlay = !p.backgroundPlay } }) else null,
            { Round(Icons.Cast, "Cast", hub.tv != null) { open("cast") } },
            if (here) ({ Round(Icons.PopUp, "Pop-up Play") { leave(""); a.floatWindow() } }) else null,
            if (local) ({ Round(Icons.Trash, "Delete") { if (a.app.files.canWrite()) delete = true else a.app.toast("Allow access to all files in Settings first.") } }) else null,
            if (live) ({ Round(Icons.Clock, "TV Guide") { open("epg") } }) else null,
            if (!live) ({ Round(Icons.Bookmark, "Bookmark") { open("bookmark") } }) else null,
            if (local || m.live) ({ Round(if (liked) Icons.Heart else Icons.HeartLine, "Favorites", liked) { if (m.live) a.app.channels.toggleFavorite(m.uri.toString()) else if (liked) db.removeFromPlaylist(Db.FAVORITES, listOf(m.path)) else db.addToPlaylist(Db.FAVORITES, listOf(m.path)) } }) else null,
        ))
        Rule(); Head("Play option")
        Fours(listOfNotNull(
            if (webStream && (!hub.onVlc || hub.tv != null)) ({ Round(Icons.Signal, "Quality", hub.pinnedQualityId != null) { open("quality") } }) else null,
            if (!live && here) ({ Round(Icons.AB, "AB Repeat", hub.loopA >= 0) { hub.markLoop(); leave("") } }) else null,
            if (here) ({ Round(Icons.Equalizer, "Equalizer", p.eqOn) { open("eq") } }) else null,
            { Round(Icons.Alarm, "Timer", hub.sleepAt > 0 || hub.sleepAfterThis) { open("timer") } },
            if (here) ({ Round(Icons.Enhance, "Visual Enhancer", hub.enhancerActive || look.enhance > 0) { open("enhance") } }) else null,
        ))
        Rule()
        if (live) {
            LiveBufferPicker(hub, p.liveBufferSec, Modifier.padding(vertical = 4.dp))
            Spacer(Modifier.height(6.dp))
            Rule()
        }
        Row(Modifier.padding(16.dp, 10.dp)) { Text("Repeat Mode", Modifier.weight(1f), fontSize = 15.sp); Text(repeatName(p.repeat), fontSize = 15.sp) }
        Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(44.dp).background(Color(0xFF333333), RoundedCornerShape(16.dp))) {
            REPEAT_ORDER.forEach { r -> Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(16.dp)).background(if (p.repeat == r) MaterialTheme.colorScheme.primary else Color.Transparent).clickable { p.repeat = r }, Alignment.Center) { Icon(repeatIcon(r), repeatName(r), Modifier.size(24.dp)) } }
        }
        Spacer(Modifier.height(8.dp)); Rule()
        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (here) "Brightness" else "Phone brightness", Modifier.weight(1f), fontSize = 15.sp)
            if (!levels.isSystemBrightness()) {
                Text(
                    "Use system",
                    Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                        levels.resetBrightness()
                        if (here && p.rememberBrightness) p.brightness = -1f
                        bright = levels.brightness()
                    }.padding(horizontal = 8.dp, vertical = 4.dp),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Sun, null, Modifier.size(22.dp), Color(0xB3FFFFFF))
            Seek(bright, 0f..1f, Modifier.weight(1f).padding(horizontal = 10.dp), onDone = { if (here && p.rememberBrightness) p.brightness = bright }) { bright = it; levels.setBrightness(it) }
            Text("${Math.round(bright * 100)}", Modifier.width(34.dp), textAlign = TextAlign.End)
        }
        Head(if (here) "Volume" else "TV volume")
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (hub.muted || loud <= 0f) Icons.Mute else Icons.Volume, null, Modifier.size(22.dp), Color(0xB3FFFFFF))
            Seek(if (here) loud else loud.coerceIn(0f, 1f), if (here) 0f..2f else 0f..1f, Modifier.weight(1f).padding(horizontal = 10.dp)) { loud = it; levels.setVolume(it) }
            Text(levels.steps(loud), Modifier.width(42.dp), textAlign = TextAlign.End)
        }
        if (here) {
            Rule(); Head("Decoder")
            Text("If a video stutters or shows no picture, try the other one.", Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp), fontSize = 13.sp, color = Color(0x99FFFFFF))
            Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) { val sw = hub.onVlc && hub.software; Pill("HW Decoder", !sw) { hub.setSoftware(false) }; Pill("SW Decoder", sw) { hub.setSoftware(true) } }
            Head("Custom")
            SwitchLine("Screenshot", null, p.screenshotButton) { p.screenshotButton = it }
            Rule()
            Line("Ratio", icon = Icons.Ratio, end = { Arrow() }) { open("ratio") }
            Line("Color Filter", icon = Icons.Palette, end = { Arrow() }) { open("filter") }
        }
        if (m.uri.scheme == "content") Line("Share", icon = Icons.Share) { a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/*").putExtra(Intent.EXTRA_STREAM, m.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)) }
        Line("Properties", icon = Icons.Info, end = { Arrow() }) { open("info") }
    }
}

@Composable
private fun EnhancePanel(a: PlayerActivity, look: Look, back: () -> Unit) {
    val hub = a.hub
    val p = a.app.prefs
    val status = hub.enhancerStatus
    val currentMode = if (status.enabled) hub.enhanceMode else EnhanceMode.OFF
    var pendingMode by remember { mutableStateOf<Int?>(null) }
    var strength by remember(p.enhanceStrength) { mutableFloatStateOf(p.enhanceStrength) }

    pendingMode?.let { targetMode ->
        Ask(
            "Higher battery usage",
            "Quality enhancement (${EnhanceMode.names[targetMode]}) runs a real-time GPU shader on every frame. It uses more battery and may warm your phone. It turns off automatically if your phone gets hot or frames start dropping.",
            "Enable",
            onYes = {
                p.enhanceWarned = true
                pendingMode = null
                hub.setEnhanceMode(targetMode)
            },
            onNo = { pendingMode = null },
        )
    }

    Panel("Visual Enhancer", back) {
        Head("Quality Enhancement (GPU)")
        if (!status.enabled) {
            Text(
                status.reason ?: "Not available on this device or video.",
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x26FFFFFF))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                fontSize = 13.sp,
                color = Color(0xCCFFFFFF),
            )
        } else if (!status.warning.isNullOrEmpty()) {
            Text(
                status.warning,
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x26FFB300))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                fontSize = 12.5.sp,
                color = Color(0xFFFFD54F),
            )
        }
        Spacer(Modifier.height(6.dp))
        EnhanceMode.names.forEachIndexed { idx, name ->
            val selected = currentMode == idx
            val clickable = idx == EnhanceMode.OFF || status.enabled
            val rowAlpha = if (clickable) 1f else 0.42f
            Row(
                Modifier
                    .fillMaxWidth()
                    .alpha(rowAlpha)
                    .then(
                        if (clickable) Modifier.clickable {
                            if (idx != EnhanceMode.OFF && !p.enhanceWarned) {
                                pendingMode = idx
                            } else {
                                hub.setEnhanceMode(idx)
                            }
                        } else Modifier
                    )
                    .padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(20.dp)
                        .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else Color(0x99FFFFFF), CircleShape),
                    Alignment.Center,
                ) {
                    if (selected) Box(Modifier.size(10.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                }
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(
                        name,
                        fontSize = 15.sp,
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.primary else Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        EnhanceMode.descriptions[idx],
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = Color(0x99FFFFFF),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (status.enabled && currentMode != EnhanceMode.OFF) {
            Spacer(Modifier.height(4.dp))
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Sharpness", Modifier.weight(1f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${Math.round(strength * 100)}%", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, maxLines = 1, softWrap = false)
            }
            Seek(
                strength,
                0.2f..1.0f,
                Modifier.padding(horizontal = 16.dp),
                onDone = { hub.setEnhanceStrength(strength) },
            ) {
                strength = it
                hub.setEnhanceStrength(it)
            }
        }
        Rule()
        Head("Color Look")
        Choices(Looks.names, look.enhance) { look.enhance = it }
    }
}

@Composable
private fun QualityPanel(a: PlayerActivity, back: () -> Unit) {
    val hub = a.hub
    val tiers = hub.videoTiers
    val pinned = hub.pinnedQualityId
    val active = hub.activeTier
    val activeH = hub.activeQualityHeight
    Panel("Video quality", back) {
        if (tiers.size > 1) {
            val autoDesc = active?.shortLabel?.let { "Auto (Recommended · currently $it)" }
                ?: activeH.takeIf { it > 0 }?.let { "Auto (Recommended · currently ${it}p)" }
                ?: "Auto (Recommended)"
            Text(
                "Starts on Auto for every channel and adapts to your internet speed using only the resolutions this channel broadcasts.",
                Modifier.padding(16.dp, 6.dp, 16.dp, 10.dp),
                fontSize = 13.sp,
                color = Color(0x99FFFFFF),
            )
            val options = listOf(autoDesc) + tiers.map { it.label }
            val chosenIdx = if (pinned == null) 0 else (tiers.indexOfFirst { it.id == pinned } + 1).coerceAtLeast(0)
            Choices(options, chosenIdx) { idx ->
                if (idx == 0) hub.selectStreamQuality(null)
                else hub.selectStreamQuality(tiers[idx - 1])
            }
        } else {
            val singleLabel = tiers.firstOrNull()?.label
                ?: activeH.takeIf { it > 0 }?.let { "${it}p" }
            Choices(listOf(if (singleLabel != null) "Auto ($singleLabel)" else "Auto"), 0) {
                hub.selectStreamQuality(null)
            }
            Rule()
            Text(
                when {
                    hub.buffering && singleLabel == null -> "Detecting available video streams…"
                    singleLabel != null -> "This channel only broadcasts $singleLabel, so no higher or lower resolutions exist to switch between."
                    else -> "This channel broadcasts a single fixed stream without alternate quality tiers."
                },
                Modifier.padding(16.dp, 8.dp, 16.dp, 6.dp),
                fontSize = 14.sp,
            )
            Text(
                "If playback keeps stopping on slow internet, increase the Live stream buffer (30s or 45s) in More.",
                Modifier.padding(16.dp, 0.dp, 16.dp, 12.dp),
                fontSize = 12.5.sp,
                color = Color(0x99FFFFFF),
            )
        }
    }
}

// Subtitle panels

@Composable
private fun SubtitlePanel(a: PlayerActivity, back: () -> Unit, open: (String) -> Unit, leave: (String) -> Unit) {
    val hub = a.hub
    val scope = rememberCoroutineScope()
    val live = hub.current?.live == true
    val name = hub.external?.name ?: hub.textTracks.find { it.selected }?.name
    val first = hub.subtitlesFound.firstOrNull()
    Panel("Subtitle", back, end = {
        if (!live || hub.textTracks.isNotEmpty()) {
            Knob(name != null, Modifier.clickable { when {
                name != null -> hub.selectText(null)
                first != null && !live -> scope.launch { hub.loadSubtitle(android.net.Uri.fromFile(first)) }
                hub.textTracks.isNotEmpty() -> hub.selectText(hub.textTracks[0].id)
                !live -> open("online")
            } })
        }
    }) {
        if (live) {
            if (hub.textTracks.isEmpty()) {
                Text("No subtitle tracks in this live broadcast.", Modifier.padding(16.dp, 14.dp, 16.dp, 6.dp), fontSize = 15.sp)
                Text("Live channels that show text usually burn captions directly into the video, so the player cannot toggle or style them.", Modifier.padding(16.dp, 0.dp, 16.dp, 14.dp), fontSize = 13.sp, color = Color(0x99FFFFFF))
            } else {
                Line("Current subtitle", name ?: "None", end = { Arrow() }) { open("subselect") }
                Rule()
                Line("Subtitle style") { open("substyle") }
                Line("Subtitle delay", if (hub.subtitleDelay != 0L) seconds(hub.subtitleDelay) else null) { leave("delay") }
            }
        } else {
            Line("Current subtitle", name ?: "None", end = { Arrow() }) { open("subselect") }
            Rule()
            Line("Open file", end = { Arrow() }) { if (a.app.files.canWrite()) open("subfiles") else { leave(""); a.chooseSubtitle() } }
            Line("Online download") { open("online") }
            Rule()
            Line("Subtitle style") { open("substyle") }
            Line("Subtitle delay", if (hub.subtitleDelay != 0L) seconds(hub.subtitleDelay) else null) { leave("delay") }
            SyncLine(hub)
        }
    }
}

/** Fits the subtitle to the speech. It keeps going when the drawer is closed. */
@Composable
private fun SyncLine(hub: app.myplayer.player.PlayerHub) {
    val now = hub.syncing
    val timing = hub.external?.timing
    val why = hub.whyNoSync()
    val accent = MaterialTheme.colorScheme.primary
    when {
        now != null -> {
            val shown by androidx.compose.animation.core.animateFloatAsState(now, label = "sync")
            Line("Auto-sync", if (now < 1f) "Listening to the video… ${(now * 100).toInt()}%" else "Matching the lines…", end = { Btn(Icons.Close, "Stop syncing", size = 18) { hub.cancelSync() } }) {}
            val bar = Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(3.dp)
            if (now in 0.001f..0.999f) androidx.compose.material3.LinearProgressIndicator({ shown }, bar, accent, Color(0x33FFFFFF), drawStopIndicator = {})
            else androidx.compose.material3.LinearProgressIndicator(bar, accent, Color(0x33FFFFFF))
            Text("You can close this and keep watching.", Modifier.padding(16.dp, 8.dp), fontSize = 13.sp, color = Color(0x99FFFFFF))
        }
        timing != null -> Line("Auto-sync", synced(timing), end = { TextButton({ hub.undoSync() }) { Text("Undo", fontSize = 15.sp) } }) {}
        else -> Box(Modifier.alpha(if (why == null) 1f else 0.5f)) { Line("Auto-sync", why ?: "Fits the subtitle to the speech, also when scenes were cut", end = { if (why == null) Arrow() }) { if (why == null) hub.startSync() } }
    }
}

private fun synced(t: app.myplayer.sync.Timing): String {
    val cuts = t.parts - 1
    val gone = t.missing
    return "Synced to the speech" + (if (cuts > 0) " · $cuts ${if (cuts == 1) "cut" else "cuts"} found" else "") + (if (gone > 0) " · $gone ${if (gone == 1) "line" else "lines"} from missing scenes hidden" else "")
}

@Composable
private fun SelectPanel(a: PlayerActivity, back: () -> Unit) = Panel("Select subtitle", back) {
    val hub = a.hub
    val scope = rememberCoroutineScope()
    if (hub.current?.live == true && hub.textTracks.isEmpty()) {
        Text("No subtitle tracks in this broadcast.", Modifier.padding(16.dp, 14.dp), fontSize = 14.sp, color = Color(0x99FFFFFF))
        return@Panel
    }
    val files = hub.subtitlesFound
    val external = hub.external
    val names = listOf("None") + hub.textTracks.map { it.name } + files.map { it.name } + listOfNotNull(external?.name?.takeIf { n -> files.none { it.name == n } && hub.textTracks.none { it.name == n } })
    val chosen = if (hub.textTracks.any { it.selected }) hub.textTracks.indexOfFirst { it.selected } + 1 else if (external != null) names.lastIndexOf(external.name) else hub.textTracks.indexOfFirst { it.selected } + 1
    Choices(names, chosen) { i ->
        when {
            i == 0 -> hub.selectText(null)
            i <= hub.textTracks.size -> hub.selectText(hub.textTracks[i - 1].id)
            i <= hub.textTracks.size + files.size -> scope.launch { hub.loadSubtitle(android.net.Uri.fromFile(files[i - 1 - hub.textTracks.size])) }
        }
    }
}

/** Folders and subtitle files, starting where the last one was opened. */
@Composable
private fun FilesPanel(a: PlayerActivity, back: () -> Unit, leave: (String) -> Unit) {
    val hub = a.hub
    val p = a.app.prefs
    val scope = rememberCoroutineScope()
    val roots = remember { a.getExternalFilesDirs(null).filterNotNull().map { File(it.path.substringBefore("/Android/")) } }
    val beside = hub.current?.takeIf { it.path.isNotEmpty() && it.uri.scheme != "vault" }?.let { File(it.path).parentFile }
    var dir by remember { mutableStateOf<File?>(listOfNotNull(p.subFolder.takeIf { it.isNotEmpty() }?.let(::File), beside, roots.firstOrNull()?.let { File(it, "Download") }).firstOrNull { it.isDirectory } ?: roots.firstOrNull()) }
    val top = roots.any { it == dir }
    val up = { dir = if (top || dir == null) null else dir!!.parentFile }
    val shown by produceState<Pair<List<File>, List<File>>?>(null, dir) {
        value = null
        value = withContext(Dispatchers.IO) {
            val all = dir?.listFiles().orEmpty().filter { !it.name.startsWith(".") }.sortedWith { x, y -> app.myplayer.data.Library.natural(x.name, y.name) }
            all.filter { it.isDirectory } to all.filter { it.isFile && it.extension.lowercase() in app.myplayer.data.Subtitles.extensions }
        }
    }
    BackHandler(dir != null) { up() }
    Panel(dir?.let { if (top) (if (it == roots.first()) "Internal storage" else "SD card") else it.name } ?: "Open file", { if (dir == null) back() else up() }, end = { Btn(Icons.Close, "Close", size = 20, onClick = back) }, scroll = false) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
            if (beside != null) Pill("Video's folder", dir == beside) { dir = beside }
            roots.firstOrNull()?.let { r -> val d = File(r, "Download"); if (d.isDirectory) Pill("Download", dir == d) { dir = d } }
            Pill("Storage", dir == null) { dir = null }
            Pill("Other apps", false) { leave(""); a.chooseSubtitle() }
        }
        val now = shown
        LazyColumn(Modifier.weight(1f)) {
            if (dir == null) items(roots) { r -> Line(if (r == roots.first()) "Internal storage" else "SD card", r.path, Icons.Folder) { dir = r } }
            else if (now != null) {
                items(now.second, { it.path }) { f ->
                    Line(f.name, bytes(f.length()), Icons.CC, selected = hub.external?.name == f.name) {
                        scope.launch { if (hub.loadSubtitle(android.net.Uri.fromFile(f))) { p.subFolder = f.parent.orEmpty(); a.app.toast("Subtitle loaded"); leave("") } }
                    }
                }
                items(now.first, { it.path }) { f -> Line(f.name, icon = Icons.Folder) { dir = f } }
                if (now.first.isEmpty() && now.second.isEmpty()) item { Text("No subtitle files or folders here.", Modifier.padding(16.dp), color = Color(0x99FFFFFF), fontSize = 14.sp) }
            }
        }
    }
}

/** Kept while the language list is open. */
private class Search { var forKey = ""; var text by mutableStateOf(""); var found by mutableStateOf<List<FoundSub>?>(null); var note by mutableStateOf<String?>(null); var busy by mutableStateOf(false); var problem by mutableStateOf<String?>(null); var getting by mutableStateOf(0L); var got by mutableStateOf(setOf<Long>()) }
private val search = Search()

@Composable
private fun OnlinePanel(a: PlayerActivity, back: () -> Unit, open: (String) -> Unit) {
    val hub = a.hub
    val p = a.app.prefs
    val m = hub.current ?: return
    val api = remember { OnlineSubtitles(OpenSubtitles(BuildConfig.OPENSUBTITLES_KEY), SubSource(BuildConfig.SUBSOURCE_KEY)) }
    val languages = p.downloadLanguages.split(',').filter { it.isNotEmpty() }
    if (search.forKey != m.key) { search.forKey = m.key; search.text = OpenSubtitles.cleanName(if (m.uri.scheme == "vault") "" else m.name); search.found = null; search.problem = null; search.note = null; search.got = emptySet() }
    val scope = a.app.scope
    fun find(why: String? = null) {
        if (search.busy || search.getting != 0L || search.text.isBlank()) return
        search.busy = true; search.problem = null; search.note = null; search.found = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { api.search(search.text.trim(), languages, if (m.path.isNotEmpty() && m.uri.scheme != "vault") runCatching { OpenSubtitles.hash(File(m.path)) }.getOrNull() else null, if (m.uri.scheme == "vault") "" else m.name, if (p.subCheckLength) hub.duration else 0) } }
                .onSuccess { search.found = it.list; search.note = if (it.switched && it.list.isNotEmpty()) (if (why != null) "$why These are from SubSource." else "Results from SubSource") else null }.onFailure { search.problem = says(it) }
            search.busy = false
        }
    }
    fun get(s: FoundSub) {
        if (search.getting != 0L || search.busy) return
        search.getting = s.id
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { api.download(s) } }
                .onSuccess {
                    if (hub.current?.key != m.key || !hub.saveDownload(s.name, s.language, it)) return@onSuccess
                    search.got = search.got + s.id
                    // Only now is it known where this one ends, so the list can say so.
                    val after = s.copy(left = s.left ?: withContext(Dispatchers.Default) { OnlineSubtitles.left(it, hub.duration) })
                    search.found = search.found?.map { o -> if (o.id == s.id) after else o }
                    a.app.toast(if (after.fits(hub.duration) == false) "Subtitle downloaded. It was made for another length, so the timing may be off." else "Subtitle downloaded")
                }
                .onFailure { if (it is Unavailable && s.wanted == null && hub.current?.key == m.key) find(it.message) else a.app.toast(says(it)) }
            search.getting = 0
        }
    }
    Panel("Online download", back, scroll = false) {
        LazyColumn(Modifier.weight(1f)) {
            item {
                Line("Language", languages.joinToString(", ") { languageName(it) }, end = { Arrow() }) { open("sublanguage") }
                SwitchLine("Check video length", "Puts the best fit on top, but searching takes longer", p.subCheckLength) { p.subCheckLength = it; if (search.found != null) find() }
                Head("File name")
                Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(48.dp).background(Color(0xFF333333), RoundedCornerShape(24.dp)).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        if (search.text.isEmpty()) Text("Type a keyword", color = Color(0x66FFFFFF), fontSize = 15.sp)
                        BasicTextField(search.text, { search.text = it }, Modifier.fillMaxWidth(), textStyle = TextStyle(Color.White, 15.sp), singleLine = true, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search), keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { find() }))
                    }
                    if (search.text.isNotEmpty()) Btn(Icons.Close, "Clear", size = 18) { search.text = "" }
                }
                GreenButton(if (search.busy) "Searching…" else "Search", Modifier.padding(16.dp, 18.dp, 16.dp, 8.dp), search.text.isNotBlank() && !search.busy) { find() }
                search.problem?.let { Text(it, Modifier.padding(16.dp, 8.dp), color = Color(0xFFFF8A80), fontSize = 14.sp) }
                search.note?.let { Text(it, Modifier.padding(16.dp, 8.dp), color = Color(0x99FFFFFF), fontSize = 14.sp) }
                if (search.found?.isEmpty() == true) Text("No subtitles found. Try a shorter name or another language.", Modifier.padding(16.dp, 8.dp), color = Color(0x99FFFFFF), fontSize = 14.sp)
            }
            items(search.found.orEmpty(), { it.id }) { s ->
                Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(s.name, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(languageName(s.language) + (if (s.exact) " · Matches this file" else when (s.fits(hub.duration)) { true -> " · Fits this video's length"; false -> " · Different length"; else -> "" }) + " · ${s.downloads} downloads", Modifier.padding(top = 2.dp), fontSize = 12.sp, color = if (s.exact) MaterialTheme.colorScheme.primary else Color(0x99FFFFFF))
                    }
                    when (s.id) {
                        in search.got -> Icon(Icons.Check, "Downloaded", Modifier.padding(horizontal = 24.dp).size(22.dp), MaterialTheme.colorScheme.primary)
                        search.getting -> CircularProgressIndicator(Modifier.padding(horizontal = 24.dp).size(22.dp), strokeWidth = 2.dp)
                        else -> Pill("Download", true) { get(s) }
                    }
                }
            }
        }
    }
}

private fun says(e: Throwable) = when (e) { is java.net.UnknownHostException, is java.net.SocketTimeoutException, is java.net.ConnectException -> "Couldn't connect. Check your internet connection."; else -> e.message ?: "Something went wrong." }
private fun languageName(code: String) = Locale.forLanguageTag(code).getDisplayName(Locale.ENGLISH).ifEmpty { code }

@Composable
private fun LanguagePanel(p: Prefs, back: () -> Unit) {
    var chosen by remember { mutableStateOf(p.downloadLanguages.split(',').filter { it.isNotEmpty() }.toSet()) }
    val all = remember { SUBTITLE_LANGUAGES.sortedWith(compareBy({ it !in chosen }, { languageName(it) })) }
    Panel("Language", back, end = { TextButton({ p.downloadLanguages = chosen.joinToString(","); search.found = null; back() }, enabled = chosen.isNotEmpty()) { Text("OK", fontSize = 16.sp) } }, scroll = false) {
        LazyColumn(Modifier.weight(1f)) { items(all) { c -> Line(languageName(c), selected = c in chosen, end = { if (c in chosen) Icon(Icons.Check, "Selected", Modifier.size(20.dp), MaterialTheme.colorScheme.primary) }) { chosen = if (c in chosen) chosen - c else chosen + c } } }
    }
}

private val SUBTITLE_LANGUAGES = "en,tl,es,ja,ko,zh-cn,zh-tw,hi,ar,fr,de,it,pt-pt,pt-br,ru,id,ms,th,vi,tr,pl,nl,sv,da,no,fi,el,he,hu,cs,sk,ro,bg,hr,sr,sl,uk,fa,ur,bn,ta,te,ml,si,et,lv,lt,sq,mk,is,ka,hy,kk,az,mn,my,km,ne,ca,eu,gl".split(',')

private class Preset(val color: Int, val back: Float, val border: Float)
private val PRESETS = listOf(Preset(-1, 1f, 0f), Preset(-1, 0f, 3f), Preset(0xFFFFEB3B.toInt(), 0f, 3f), Preset(0xFFFFEB3B.toInt(), 1f, 0f), Preset(0xFF80DEEA.toInt(), 0.5f, 0f), Preset(-1, 0.5f, 0f))

@Composable
private fun StylePanel(p: Prefs, back: () -> Unit) = Panel("Subtitle style", back) {
    Box(Modifier.padding(16.dp, 4.dp).fillMaxWidth().height(84.dp).background(Color(0xFF5B6B74), RoundedCornerShape(6.dp)), Alignment.Center) { SubText("Sample Subtitle", false, p, 1f, Modifier) }
    Text("You can also drag the subtitle on the video to move it, and pinch it to change its size.", Modifier.padding(16.dp, 4.dp), fontSize = 13.sp, color = Color(0x99FFFFFF))
    Head("Preset styles")
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) { PRESETS.forEach { s ->
        val on = p.subColor == s.color && p.subBorder == s.border && (if (p.subBackground) p.subBackAlpha else 0f) == s.back
        Box(Modifier.size(54.dp, 40.dp).background(Color(0xFF5B6B74), RoundedCornerShape(4.dp)).border(if (on) 2.dp else 0.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(4.dp)).clickable { p.subColor = s.color; p.subBorder = s.border; p.subBackground = s.back > 0; if (s.back > 0) p.subBackAlpha = s.back }, Alignment.Center) {
            Text("Aa", Modifier.background(Color.Black.copy(alpha = s.back)).padding(horizontal = 4.dp), color = Color(s.color), fontSize = 17.sp, style = if (s.border > 0) TextStyle(shadow = Shadow(Color.Black, Offset(0f, 0f), 6f)) else TextStyle())
        }
    } }
    Head("Font color")
    Swatches(listOf(0xFFFFFFFF, 0xFFFFEB3B, 0xFF80DEEA, 0xFFA5D6A7, 0xFFFFAB91, 0xFFF48FB1, 0xFFBDBDBD, 0xFF000000).map { it.toInt() }, p.subColor) { p.subBuiltIn = false; p.subColor = it }
    LabeledSlider("Size", p.subSize, 12f..44f, "${p.subSize.toInt()}") { p.subBuiltIn = false; p.subSize = Math.round(it).toFloat() }
    LabeledSlider("Background", if (p.subBackground) p.subBackAlpha * 100 else 0f, 0f..100f, "${if (p.subBackground) (p.subBackAlpha * 100).toInt() else 0}%") { p.subBuiltIn = false; p.subBackground = it >= 1; p.subBackAlpha = Math.round(it) / 100f }
    LabeledSlider("Border", p.subBorder / 8 * 100, 0f..100f, "${(p.subBorder / 8 * 100).toInt()}%") { p.subBuiltIn = false; p.subBorder = it / 100 * 8 }
    LabeledSlider("Position", p.subPosition, 0f..0.8f, "${(p.subPosition * 100).toInt()}%") { p.subBuiltIn = false; p.subPosition = it }
    SwitchLine("Shadow", null, p.subShadow) { p.subBuiltIn = false; p.subShadow = it }
    SwitchLine("Bold", null, p.subBold) { p.subBuiltIn = false; p.subBold = it }
    Line("Reset") { p.subColor = -1; p.subSize = 20f; p.subBackground = true; p.subBackAlpha = 1f; p.subBorder = 0f; p.subPosition = 0.04f; p.subShadow = false; p.subBold = false }
}

private fun seconds(ms: Long) = String.format(Locale.US, "%.1fs", ms / 1000f)

@Composable
private fun Steps(value: Long, modifier: Modifier = Modifier, set: (Long) -> Unit) = Row(modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
    val b = Modifier.size(40.dp).clip(CircleShape).background(Color(0xFF333333))
    val now by rememberUpdatedState(value)
    Box(b.hold("Sooner") { set(now - it) }, Alignment.Center) { Text("−", fontSize = 22.sp) }
    Text(seconds(value), Modifier.width(88.dp).clickable { set(0) }.padding(vertical = 8.dp), fontSize = 17.sp, textAlign = TextAlign.Center)
    Box(b.hold("Later") { set(now + it) }, Alignment.Center) { Text("+", fontSize = 22.sp) }
}

/** Acts once on a tap. Held down it repeats, first quickly and then in bigger steps. [act] gets the step in milliseconds. */
@Composable
private fun Modifier.hold(label: String, pressed: (Boolean) -> Unit = {}, act: (Long) -> Unit): Modifier {
    val go by rememberUpdatedState(act)
    return semantics { contentDescription = label; onClick { go(100); true } }.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown().consume()
            pressed(true)
            try {
                go(100)
                var times = 0
                while (withTimeoutOrNull(if (times == 0) 400L else if (times < 10) 100L else 60L) { waitForUpOrCancellation(); true } == null) { times++; go(if (times < 40) 100 else 500) }
            } finally { pressed(false) }
        }
    }
}

/** Subtitle timing at the right edge: + on top, the seconds to type over, − below. It stays over the picture, so the effect shows at once. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun DelayStrip(hub: PlayerHub, close: () -> Unit) = Box(Modifier.fillMaxSize()) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var typing by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue()) }
    val late = hub.subtitleDelay
    val shown = String.format(Locale.US, if (late == 0L) "%.1f" else "%+.1f", late / 1000f)
    val green = MaterialTheme.colorScheme.primary
    fun set(ms: Long) = hub.setDelays(hub.audioDelay, ms.coerceIn(-3_600_000, 3_600_000))
    // Closing the keyboard ends typing.
    val keys = androidx.compose.foundation.layout.WindowInsets.isImeVisible
    var hadKeys by remember { mutableStateOf(false) }
    LaunchedEffect(keys) { if (hadKeys && !keys) focus.clearFocus(); hadKeys = keys }
    BackHandler(!typing) { close() }
    LaunchedEffect(typing) { if (typing) { delay(80); field = field.copy(selection = androidx.compose.ui.text.TextRange(0, field.text.length)) } }
    // A tap beside the box closes it, and while typing only ends the typing.
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { if (typing) focus.clearFocus() else close() } })
    @Composable
    fun Round(icon: ImageVector, label: String, by: Int) {
        var down by remember { mutableStateOf(false) }
        val fill by androidx.compose.animation.animateColorAsState(if (down) green else Color(0x80202020), label = "fill")
        val size by androidx.compose.animation.core.animateFloatAsState(if (down) 0.92f else 1f, label = "size")
        Box(Modifier.size(40.dp).graphicsLayer { scaleX = size; scaleY = size }.clip(CircleShape).background(fill).hold(label, { down = it }) { set(hub.subtitleDelay + by * it) }, Alignment.Center) { Icon(icon, null, Modifier.size(20.dp), Color.White) }
    }
    // Nothing behind the buttons, so they cover as little of the picture as possible. Taps on them and just around it stay here, so a near miss doesn't close it.
    Box(Modifier.align(Alignment.CenterEnd).safeDrawingPadding().pointerInput(Unit) { detectTapGestures { } }.padding(12.dp)) {
        Column(Modifier.width(56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (!typing) Round(Icons.Plus, "Subtitles later", 1)
            androidx.compose.foundation.text.BasicTextField(if (typing) field else androidx.compose.ui.text.input.TextFieldValue(shown), { v ->
                val t = v.text.replace(',', '.').replace('−', '-')
                if (Regex("""[+-]?\d{0,4}(\.\d{0,3})?""").matches(t)) { field = v.copy(text = t); set(Math.round((t.toDoubleOrNull() ?: 0.0) * 1000)) }
            }, Modifier.fillMaxWidth().padding(vertical = 6.dp).onFocusChanged {
                // Everything is selected, so the first key replaces the old number.
                if (it.isFocused && !typing) field = androidx.compose.ui.text.input.TextFieldValue(shown, androidx.compose.ui.text.TextRange(0, shown.length))
                typing = it.isFocused
            }.semantics { contentDescription = "Subtitle delay in seconds" }, textStyle = TextStyle(color = if (late == 0L) Color.White else green, fontSize = fixed(17), fontWeight = FontWeight.Bold, shadow = Shadow(Color.Black, Offset.Zero, 8f), textAlign = TextAlign.Center), singleLine = true, cursorBrush = androidx.compose.ui.graphics.SolidColor(green),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal, imeAction = androidx.compose.ui.text.input.ImeAction.Done), keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { focus.clearFocus() }))
            if (!typing) Round(Icons.Minus, "Subtitles sooner", -1)
        }
    }
}

@Composable
private fun BookmarkPanel(a: PlayerActivity, back: () -> Unit) {
    val db = a.app.db
    val hub = a.hub
    val key = hub.current?.key ?: return
    val version by db.version.collectAsState()
    val list = remember(version, key) { db.bookmarks(key) }
    Panel("Bookmark", back, end = { if (list.isNotEmpty()) Btn(Icons.Trash, "Clear bookmarks", size = 20) { list.forEach { db.removeBookmark(it.id) } } }, scroll = false) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (list.isEmpty()) Text("No bookmarks yet. Add one to jump back to this moment.", Modifier.padding(16.dp), color = Color(0x99FFFFFF), fontSize = 14.sp)
            list.forEach { b -> Line(time(b.position), icon = Icons.Bookmark, end = { Btn(Icons.Close, "Remove bookmark", size = 18) { db.removeBookmark(b.id) } }) { hub.seekTo(b.position) } }
        }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) { Text(time(hub.position), fontSize = 13.sp); Seek(hub.position.toFloat(), 0f..hub.duration.coerceAtLeast(1).toFloat(), Modifier.weight(1f).padding(horizontal = 10.dp), list.map { it.position.toFloat() }) { hub.seekTo(it.toLong()) }; Text(time(hub.duration), fontSize = 13.sp) }
        GreenButton("Add", Modifier.padding(16.dp, 6.dp, 16.dp, 12.dp)) { db.addBookmark(key, hub.position, "") }
    }
}

// Subtitles

@Composable
private fun SubtitleLayer(hub: PlayerHub, p: Prefs, grip: Grip, small: Boolean, raised: Boolean, preview: Boolean = false) = BoxWithConstraints(Modifier.fillMaxSize()) {
    grip.screen = constraints.maxHeight.toFloat().coerceAtLeast(1f)
    /** A held subtitle stays in sight, even when its line is over. */
    @Composable
    fun Low(text: String, italic: Boolean, bottom: androidx.compose.ui.unit.Dp, scale: Float) {
        var last by remember { mutableStateOf("" to false) }
        if (text.isNotEmpty() && !grip.held) SideEffect { last = text to italic }
        val (t, i) = when {
            text.isNotEmpty() -> text to italic
            grip.held && last.first.isNotEmpty() -> last
            preview -> (last.first.ifEmpty { "Sample Subtitle" }) to last.second
            else -> "" to false
        }
        if (t.isEmpty()) return
        DisposableEffect(Unit) { onDispose { grip.box = null } }
        SubText(t, i, p, scale, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom).onGloballyPositioned { grip.box = it.boundsInRoot() })
    }
    // Stays clear of the seek bar and buttons while they show.
    val bottom = if (raised) maxOf(maxHeight * p.subPosition, 134.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()) else maxHeight * p.subPosition
    val scale = if (small) 0.4f else 1f
    val lines = hub.externalLines
    if (hub.external != null || hub.inside != null) {
        if (lines.isNotEmpty() || grip.held || preview) {
            val top = lines.filter { it.top }
            val low = lines.filter { !it.top }
            if (top.isNotEmpty()) SubText(top.joinToString("\n") { it.text }, top.first().italic, p, scale, Modifier.align(Alignment.TopCenter).padding(top = maxHeight * 0.04f))
            Low(low.joinToString("\n") { it.text }, low.firstOrNull()?.italic == true, bottom, scale)
        }
        return@BoxWithConstraints
    }
    val cues = hub.cues
    if (cues.isEmpty() && !grip.held && !preview) return@BoxWithConstraints
    val pictures = cues.filter { it.bitmap != null }
    if ((p.subBuiltIn && !preview) || pictures.isNotEmpty()) {
        // Picture subtitles, and text that should keep its own look, go through Media3's painter.
        AndroidView({ c -> androidx.media3.ui.SubtitleView(c).apply { setApplyEmbeddedStyles(true); setApplyEmbeddedFontSizes(true) } }, Modifier.fillMaxSize()) { it.setCues(cues) }
    } else Low(cues.mapNotNull { it.text?.toString()?.trim() }.filter { it.isNotEmpty() }.joinToString("\n"), false, bottom, scale)
}

@Composable
private fun SubText(text: String, italic: Boolean, p: Prefs, scale: Float, modifier: Modifier) {
    if (text.isEmpty()) return
    val style = TextStyle(fontSize = (p.subSize * scale).sp, lineHeight = (p.subSize * scale * 1.3f).sp, textAlign = TextAlign.Center, fontWeight = if (p.subBold) FontWeight.Bold else FontWeight.Normal, fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal)
    Box(modifier.padding(horizontal = 24.dp).then(if (p.subBackground) Modifier.background(Color.Black.copy(alpha = p.subBackAlpha)).padding(5.dp, 3.dp) else Modifier)) {
        // The outline is a second copy drawn behind the letters.
        if (p.subBorder > 0) Text(text, style = style.copy(color = Color.Black, drawStyle = Stroke(with(LocalDensity.current) { (p.subBorder * scale).dp.toPx() }, join = StrokeJoin.Round)))
        Text(text, style = style.copy(color = Color(p.subColor), shadow = if (p.subShadow) Shadow(Color.Black, Offset(2f, 2f), 4f) else null))
    }
}
