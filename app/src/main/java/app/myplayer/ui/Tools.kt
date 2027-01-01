// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.ui

import app.myplayer.BuildConfig
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.zIndex
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myplayer.App
import app.myplayer.MainActivity
import app.myplayer.data.Library
import app.myplayer.data.Media
import app.myplayer.data.*
import app.myplayer.player.Effects
import app.myplayer.player.PlayerHub
import app.myplayer.player.Repeat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

// Panels used by both the music and the video player

fun speedText(v: Float) = (if (v == v.toInt().toFloat()) "${v.toInt()}" else "$v".trimEnd('0')) + "x"
val REPEAT_ORDER = listOf(0, 2, 3, 1, 4)
fun repeatName(i: Int) = Repeat.names[i]
fun repeatIcon(i: Int) = when (i) { 1 -> Icons.Loop; 2 -> Icons.LoopOne; 3 -> Icons.Shuffle; 4 -> Icons.NoNext; else -> Icons.Order }

/** Play or pause inside a thin white ring. */
@Composable
fun PlayCircle(playing: Boolean, size: Int, onClick: () -> Unit) = Box(Modifier.size(size.dp).clip(CircleShape).border(1.5.dp, Color.White, CircleShape).clickable(onClick = onClick), Alignment.Center) {
    Icon(if (playing) Icons.Pause else Icons.Play, if (playing) "Pause" else "Play", Modifier.size((size * 0.62f).dp), Color.White)
}

/** The round arrow with the number of seconds in it. */
@Composable
fun SkipBtn(seconds: Int, onClick: () -> Unit) = Box(Modifier.size(42.dp).clip(CircleShape).clickable(onClickLabel = if (seconds < 0) "Rewind" else "Fast forward", onClick = onClick), Alignment.Center) {
    Icon(Icons.Around, if (seconds < 0) "Rewind ${-seconds} seconds" else "Fast forward $seconds seconds", Modifier.size(29.dp).graphicsLayer { if (seconds > 0) scaleX = -1f }, Color.White)
    Text("${kotlin.math.abs(seconds)}", Modifier.padding(top = 2.dp), color = Color.White, fontSize = fixed(9), lineHeight = fixed(10), fontWeight = FontWeight.Bold)
}

@Composable
fun Pill(text: String, on: Boolean, modifier: Modifier = Modifier, side: Int = 14, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) = Box(modifier.height(tall(36)).clip(RoundedCornerShape(18.dp)).background(if (on) MaterialTheme.colorScheme.primary else LocalContentColor.current.copy(alpha = 0.14f)).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = side.dp), Alignment.Center) {
    Text(text, color = if (on) Color.White else LocalContentColor.current, fontSize = 14.sp, maxLines = 1, softWrap = false)
}

/** Pills in rows of equal width. */
@Composable
fun Pills(names: List<String>, chosen: Int, perRow: Int, onPick: (Int) -> Unit) = Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(14.dp)) {
    names.indices.chunked(perRow).forEach { row -> Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) { row.forEach { i -> Pill(names[i], i == chosen, Modifier.weight(1f), 4) { onPick(i) } }; repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) } } }
}

/** Dynamically renders Auto + ONLY the actual quality tiers detected on the open channel. */
@Composable
fun StreamQualityQuickRow(hub: PlayerHub, modifier: Modifier = Modifier) {
    val tiers = hub.videoTiers
    val pinnedId = hub.pinnedQualityId
    if (hub.current == null) return
    Column(modifier) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Video quality", Modifier.weight(1f), fontSize = 14.sp)
            Text(
                if (tiers.size <= 1) "${hub.qualityBadge()} (Single stream)" else hub.qualityBadge(),
                fontSize = 12.sp,
                color = if (tiers.size > 1) MaterialTheme.colorScheme.primary else LocalContentColor.current.copy(alpha = 0.65f),
            )
        }
        if (tiers.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Pill("Auto", pinnedId == null) { hub.selectStreamQuality(null) }
                tiers.forEach { t ->
                    Pill(t.shortLabel, pinnedId == t.id) { hub.selectStreamQuality(t) }
                }
            }
        }
    }
}

val LIVE_BUFFERS = listOf(
    5 to "5s",
    15 to "15s",
    30 to "30s",
    45 to "45s",
)

val LIVE_BUFFER_LABELS = listOf(
    "5s · Low delay (fast Wi-Fi, live sports)",
    "15s · Normal (default)",
    "30s · More stable (slow internet)",
    "45s · Most stable (weak signal)",
)

@Composable
fun LiveBufferPicker(hub: PlayerHub, currentSec: Int, modifier: Modifier = Modifier) {
    Column(modifier) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Live stream buffer", Modifier.weight(1f), fontSize = 14.sp)
            Text("${currentSec}s delay", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        Text(
            "Higher delay loads more video ahead so slow channels don't freeze.",
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            fontSize = 12.sp,
            color = LocalContentColor.current.copy(alpha = 0.65f),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            LIVE_BUFFERS.forEach { (sec, label) ->
                Pill(label, currentSec == sec, Modifier.weight(1f), 4) { hub.setLiveBuffer(sec) }
            }
        }
    }
}

/** The queue. Rows move by dragging the handle in front; large live channel queues include instant search and current-item jump. */
@Composable
fun QueueList(hub: PlayerHub, modifier: Modifier = Modifier) {
    var filter by remember { mutableStateOf("") }
    val largeQueue = hub.queue.size > 6
    val liveQueue = hub.current?.live == true && hub.queue.size > 20
    val allowReorder = filter.isBlank() && !liveQueue
    val filteredIndices = remember(hub.queue, filter) {
        val q = filter.trim().lowercase()
        if (q.isEmpty()) hub.queue.indices.toList()
        else hub.queue.indices.filter { idx -> hub.queue[idx].label.lowercase().contains(q) }
    }
    val state = rememberLazyListState((hub.index - 1).coerceAtLeast(0))
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { 72.dp.toPx() }
    var held by remember { mutableIntStateOf(-1) }
    var off by remember { mutableFloatStateOf(0f) }
    val moved = { d: Float ->
        off += d
        val to = if (off > step / 2) held + 1 else if (off < -step / 2) held - 1 else held
        if (held >= 0 && to != held && to in hub.queue.indices) {
            state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
            hub.moveInQueue(held, to); off -= (to - held) * step; held = to
        }
    }
    val drop = { held = -1; off = 0f }
    LaunchedEffect(held >= 0) {
        while (held >= 0) {
            withFrameNanos { }
            val info = state.layoutInfo
            val row = info.visibleItemsInfo.find { it.index == held } ?: continue
            val y = row.offset + off
            val by = if (y < 0) -14f else if (y + row.size > info.viewportEndOffset) 14f else 0f
            if (by != 0f) { val done = state.scrollBy(by); if (done != 0f) moved(done) }
        }
    }
    val currentVisible = remember(state.firstVisibleItemIndex, state.layoutInfo.visibleItemsInfo.size, hub.index, filter) {
        filter.isNotBlank() || hub.index < 0 || state.layoutInfo.visibleItemsInfo.any { it.index == hub.index }
    }
    Column(modifier) {
        if (largeQueue) {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SearchField(
                    filter,
                    if (hub.current?.live == true) "Find channel in queue…" else "Find in queue…",
                    Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).background(Color(0x22FFFFFF)).padding(horizontal = 6.dp),
                ) { filter = it }
                if (!currentVisible && hub.index in hub.queue.indices) {
                    Pill("Current", false) { scope.launch { state.animateScrollToItem((hub.index - 1).coerceAtLeast(0)) } }
                }
            }
        }
        if (filteredIndices.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                Text("No match for \"$filter\"", color = LocalContentColor.current.copy(alpha = 0.6f), fontSize = 14.sp)
            }
        } else {
            LazyColumn(Modifier.weight(1f), state) {
                items(filteredIndices, key = { idx -> "${hub.queue[idx].key}_${hub.queue[idx].path}_$idx" }) { i ->
                    val m = hub.queue[i]
                    val now = i == hub.index
                    val at by rememberUpdatedState(i)
                    val dragMod = if (allowReorder) {
                        Modifier.pointerInput(m.key) { detectDragGesturesAfterLongPress({ held = at; off = 0f }, { drop() }, { drop() }) { c, d -> c.consume(); moved(d.y) } }
                    } else Modifier
                    Row(
                        Modifier
                            .zIndex(if (held == i) 1f else 0f)
                            .fillMaxWidth()
                            .height(72.dp)
                            .graphicsLayer { if (held == i) translationY = off }
                            .background(if (held == i) MaterialTheme.colorScheme.surfaceContainerHigh else if (now) Color(0x33FFFFFF) else Color.Transparent)
                            .then(dragMod)
                            .clickable { hub.jump(i) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (allowReorder) {
                            Box(Modifier.size(48.dp, 72.dp).pointerInput(m.key) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(); down.consume()
                                    held = at; off = 0f
                                    verticalDrag(down.id) { c -> moved(c.positionChange().y); c.consume() }
                                    drop()
                                }
                            }, Alignment.Center) { Icon(Icons.Drag, "Move ${m.title}", Modifier.size(22.dp)) }
                        } else {
                            Spacer(Modifier.width(14.dp))
                        }
                        if (m.live) ChannelLogo(app.myplayer.App.get(androidx.compose.ui.platform.LocalContext.current).channels.find(m.uri.toString())?.logo.orEmpty(), m.name, Modifier.size(72.dp, 44.dp))
                        else Picture(m, null, Modifier.size(if (m.audio) 46.dp else 80.dp, 46.dp), play = true)
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(
                                if (m.uri.scheme == "vault") "Private video" else m.label,
                                fontSize = 14.sp,
                                lineHeight = 17.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                color = if (now) MaterialTheme.colorScheme.primary else LocalContentColor.current.copy(alpha = 0.85f),
                                fontWeight = if (now) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            if (now) Text("Playing now", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary)
                        }
                        if (now) Spacer(Modifier.width(12.dp)) else Btn(Icons.Close, "Remove ${m.title}", size = 18) { hub.removeFromQueue(i) }
                    }
                }
            }
        }
    }
}

/** What happens after a song on the left, sorting on the right. */
@Composable
fun QueueOrder(app: App) = Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    val hub = app.hub
    Row(Modifier.clip(RoundedCornerShape(18.dp)).clickable { app.prefs.repeat = REPEAT_ORDER[(REPEAT_ORDER.indexOf(app.prefs.repeat) + 1) % 5] }.padding(8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) { Icon(repeatIcon(app.prefs.repeat), null, Modifier.size(22.dp), MaterialTheme.colorScheme.primary); Text(repeatName(app.prefs.repeat), Modifier.padding(start = 10.dp), fontSize = 15.sp) }
    Spacer(Modifier.weight(1f))
    val name = Comparator<Media> { a, b -> Library.natural(a.label, b.label) }
    MoreMenu(listOf(
        Triple("A to Z", Icons.Down) { hub.arrangeQueue(name) },
        Triple("Z to A", Icons.Up) { hub.arrangeQueue(name.reversed()) },
        Triple("Newest first", Icons.Clock) { hub.arrangeQueue(compareByDescending { it.date }) },
        Triple("Shortest first", Icons.Alarm) { hub.arrangeQueue(compareBy { it.duration }) },
        Triple("Mix", Icons.Shuffle) { hub.arrangeQueue(null) },
    ), Icons.UpDown, "Sort queue")
}

private val SPEEDS = listOf(0.25f, 0.5f, 1f, 1.25f, 1.5f, 2f, 4f, 8f)
val LONG_SPEEDS = listOf(0.5f, 1.5f, 2f, 3f, 4f)

@Composable
fun SpeedPanel(hub: PlayerHub) = Column {
    Text(String.format(Locale.US, "%.2fx", hub.speed), Modifier.fillMaxWidth().padding(top = 4.dp), fontSize = 20.sp, textAlign = TextAlign.Center)
    // 1x sits near the start, so slow speeds stay easy to hit.
    Seek(kotlin.math.log2(hub.speed), -2f..3f, Modifier.padding(horizontal = 16.dp)) { hub.chooseSpeed(Math.round(Math.pow(2.0, it.toDouble()).toFloat() * 20) / 20f) }
    Row(Modifier.padding(horizontal = 20.dp)) { Text("0.25", Modifier.weight(1f), fontSize = 12.sp, color = LocalContentColor.current.copy(alpha = 0.6f)); Text("8.0", fontSize = 12.sp, color = LocalContentColor.current.copy(alpha = 0.6f)) }
    Spacer(Modifier.height(12.dp))
    Pills(SPEEDS.map(::speedText), SPEEDS.indexOf(hub.speed), 4) { hub.chooseSpeed(SPEEDS[it]) }
    Spacer(Modifier.height(10.dp))
}

@Composable
fun SleepPanel(hub: PlayerHub, close: () -> Unit) = Column {
    val minutes = listOf(0, 15, 30, 45, 60)
    var pick by remember { mutableIntStateOf(if (hub.sleepAfterThis) 5 else if (hub.sleepAt > 0) 6 else 0) }
    var custom by remember { mutableFloatStateOf(90f) }
    if (hub.sleepAt > 0) Text("Stops in ${time(hub.sleepAt - android.os.SystemClock.elapsedRealtime())}", Modifier.padding(16.dp, 4.dp), color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
    Choices(listOf("Off", "15 min", "30 min", "45 min", "60 min", "When this one ends", "Custom"), pick) { pick = it }
    if (pick == 6) LabeledSlider("Minutes", custom, 1f..240f, "${custom.toInt()} min") { custom = it }
    GreenButton("Done", Modifier.padding(16.dp, 14.dp)) { if (pick == 5) hub.sleepAtEnd() else hub.setSleep(if (pick == 6) custom.toInt() else minutes[pick]); close() }
}

/** An upright slider for one band. */
@Composable
private fun Band(value: Float, range: ClosedFloatingPointRange<Float>, on: Boolean, modifier: Modifier, set: (Float) -> Unit) {
    val green = MaterialTheme.colorScheme.primary
    val update by rememberUpdatedState(set)
    fun Float.toValue(h: Int) = (range.endInclusive - (this / h).coerceIn(0f, 1f) * (range.endInclusive - range.start))
    Canvas(modifier.pointerInput(range) { awaitEachGesture { val d = awaitFirstDown(); d.consume(); update(d.position.y.toValue(size.height)); while (true) { val c = awaitPointerEvent().changes.first(); if (!c.pressed) break; c.consume(); update(c.position.y.toValue(size.height)) } } }) {
        val x = size.width / 2
        val y = ((range.endInclusive - value) / (range.endInclusive - range.start)).coerceIn(0f, 1f) * size.height
        drawLine(Color(0x66808080), Offset(x, 0f), Offset(x, size.height), 3.dp.toPx())
        drawLine(if (on) green else Color(0x99808080), Offset(x, y), Offset(x, size.height), 3.dp.toPx())
        drawCircle(if (on) Color.White else Color(0xFFBDBDBD), 8.dp.toPx(), Offset(x, y))
    }
}

@Composable
fun EqualizerPanel(app: App, modifier: Modifier = Modifier, switch: Boolean = true) {
    val fx = app.hub.effects
    val p = app.prefs
    var ready by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { fx.prepare(); delay(50); ready++ }
    key(ready) {
        Column(modifier.verticalScroll(rememberScrollState())) {
            if (switch) SwitchLine("Equalizer", null, p.eqOn) { p.eqOn = it; fx.apply() }
            if (fx.centers.isEmpty()) Text("This phone doesn't support the equalizer.", Modifier.padding(16.dp, 4.dp), fontSize = 14.sp, color = LocalContentColor.current.copy(alpha = 0.6f))
            else {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(16.dp, 6.dp), Arrangement.spacedBy(8.dp)) {
                    Pill("Custom", p.eqPreset < 0) { p.eqBands = fx.bands().joinToString(","); p.eqPreset = -1; p.eqOn = true; fx.apply() }
                    Effects.PRESETS.forEachIndexed { i, (n, _) -> Pill(n, p.eqPreset == i) { p.eqPreset = i; p.eqOn = true; fx.apply() } }
                }
                val bands = fx.bands()
                Row(Modifier.fillMaxWidth().padding(8.dp, 10.dp)) {
                    fx.centers.forEachIndexed { i, hz ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(String.format(Locale.US, "%+.0f", bands[i] / 100f), fontSize = 12.sp)
                            Band(bands[i] / 100f, fx.range.first / 100f..fx.range.last / 100f, p.eqOn, Modifier.padding(vertical = 10.dp).fillMaxWidth().height(130.dp)) { v ->
                                p.eqBands = fx.bands().toMutableList().also { it[i] = (v * 100).toInt() }.joinToString(",")
                                p.eqPreset = -1; p.eqOn = true; fx.apply()
                            }
                            Text(if (hz >= 1000) "${hz / 1000}kHz" else "${hz}Hz", fontSize = 12.sp, color = LocalContentColor.current.copy(alpha = 0.6f))
                        }
                    }
                }
            }
            LabeledSlider("Bass Boost", p.bass / 10f, 0f..100f, "${p.bass / 10}%") { p.bass = (it * 10).toInt(); p.eqOn = true; fx.apply() }
            LabeledSlider("Virtualizer", p.virtualizer / 10f, 0f..100f, "${p.virtualizer / 10}%") { p.virtualizer = (it * 10).toInt(); p.eqOn = true; fx.apply() }
            Text("Reverb", Modifier.padding(16.dp, 12.dp, 16.dp, 6.dp), fontSize = 14.sp)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) { Effects.REVERBS.forEachIndexed { i, n -> Pill(n, p.reverb == i) { p.reverb = i; if (i > 0) p.eqOn = true; fx.apply() } } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// Settings

private val languages = listOf("" to "No preference", "en" to "English", "fil" to "Filipino", "es" to "Spanish", "ja" to "Japanese", "ko" to "Korean", "zh" to "Chinese", "hi" to "Hindi", "ar" to "Arabic", "fr" to "French", "de" to "German", "pt" to "Portuguese", "ru" to "Russian", "id" to "Indonesian", "th" to "Thai", "vi" to "Vietnamese")
private val charsets = listOf("" to "Automatic", "windows-1252" to "Western", "windows-1250" to "Central European", "windows-1251" to "Cyrillic", "windows-1256" to "Arabic", "windows-1253" to "Greek", "windows-1254" to "Turkish", "windows-1255" to "Hebrew", "windows-874" to "Thai", "windows-1258" to "Vietnamese", "Shift_JIS" to "Japanese", "EUC-KR" to "Korean", "GB18030" to "Chinese (simplified)", "Big5" to "Chinese (traditional)")

@Composable
fun SettingsScreen(a: MainActivity) = Column {
    val go = { n: String -> a.nav.go(Screen.SettingsPage(n)) }
    val arrow: @Composable () -> Unit = { Icon(Icons.Right, null, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant) }
    Bar("Settings", a.nav::back)
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Line("Hidden folders", "Folders you hid from the lists", Icons.FindFile, end = arrow) { a.nav.go(Screen.HiddenFolders) }
        Line("Theme", resolveTheme(a.app.prefs).name, Icons.Shirt, end = arrow) { a.nav.go(Screen.Themes) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp), 0.5.dp)
        Line("General", "History and hidden files", Icons.Settings, end = arrow) { go("General") }
        Line("Video", "Buttons, gestures and how videos play", Icons.Clapper, end = arrow) { go("Video") }
        Line("Music", "Which songs are listed", Icons.Music, end = arrow) { go("Music") }
        Line("Subtitle", "Language and look", Icons.CC, end = arrow) { go("Subtitle") }
        Line("About", "Source code and licences", Icons.Info, end = arrow) { go("About") }
        if (!a.canWrite) Line("Allow access to all files", "Needed for subtitles, Trash and Private Folder", Icons.Folder) { a.askAllFiles() }
    }
}

/** Where this app comes from. The licence asks that copies keep it. */
private const val SOURCE = "https://github.com/Huerte/ZPlayer"
const val COFFEE = "https://ko-fi.com/huerte"

@Composable
fun SettingsPage(a: MainActivity, page: String) {
    val p = a.app.prefs
    var pick by remember { mutableStateOf<Triple<String, List<String>, Pair<Int, (Int) -> Unit>>?>(null) }

    @Composable
    fun Option(title: String, options: List<String>, chosen: Int, set: (Int) -> Unit) = Line(title, options.getOrElse(chosen) { options[0] }) { pick = Triple(title, options, chosen to set) }

    Column {
        Bar(page, a.nav::back)
        Column(Modifier.verticalScroll(rememberScrollState())) {
            when (page) {
                "General" -> {
                    SwitchLine("Show history", "Keeps what you watched and where you stopped", p.saveHistory) { p.saveHistory = it }
                    SwitchLine("Show hidden files", "Files in folders starting with a dot", p.showHidden) { p.showHidden = it; a.app.library.refresh() }
                    SwitchLine("Show skipped folders", "Some apps mark folders so players leave them out", p.showNoMedia) { p.showNoMedia = it; a.app.library.refresh() }
                }
                "About" -> {
                    Text("ZPlayer ${BuildConfig.VERSION_NAME}\nCopyright © 2026 Huerte\n\nFree software under the GNU General Public License, version 3 or later. You may use, change and share it under the same licence, with this notice and the link to the original project kept. It comes with no warranty.", Modifier.padding(16.dp, 12.dp), fontSize = 14.sp, lineHeight = 20.sp)
                    Line("Original project", SOURCE.substringAfter("//"), Icons.Code) { a.openLink(SOURCE) }
                    Line("Licence", "GNU GPL, version 3 or later", Icons.Document) { a.openLink("https://www.gnu.org/licenses/gpl-3.0.html") }
                    Line("Buy me a coffee", COFFEE.substringAfter("//"), Icons.Coffee) { a.openLink(COFFEE) }
                    Section("Made with")
                    listOf("AndroidX, Media3 and Compose" to "Apache License 2.0", "libVLC by VideoLAN" to "GNU LGPL 2.1 or later", "Earshot by pyke.io" to "MIT or Apache License 2.0", "Material icons by Google" to "Apache License 2.0", "Channel list by iptv-org" to "CC0", "Lyrics from LRCLIB" to "lrclib.net", "Subtitles from OpenSubtitles.com" to "opensubtitles.com", "More subtitles from SubSource" to "subsource.net").forEach { (n, l) -> Column(Modifier.padding(16.dp, 7.dp)) { Text(n, fontSize = 15.sp); Text(l, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                }
                "Video" -> {
                    Section("Screen")
                    SwitchLine("Clock and battery", "Shows the status bar together with the controls", p.showStatus) { p.showStatus = it }
                    SwitchLine("Screenshot button", null, p.screenshotButton) { p.screenshotButton = it }
                    Option("Screen direction", listOf("Match each video", "Turn with the phone", "Always landscape", "Always portrait"), p.rotation) { p.rotation = it }
                    SwitchLine("Reverse landscape", "Turning the phone over also turns the picture", p.landscapeFlip) { p.landscapeFlip = it }
                    SwitchLine("Remember brightness", null, p.rememberBrightness) { p.rememberBrightness = it; if (!it) p.brightness = -1f }
                    SwitchLine("Remember ratio", null, p.rememberRatio) { p.rememberRatio = it }
                    Section("Playback")
                    Option("Decoder", listOf("Automatic", "Software, for videos that won't play right"), if (p.softwareDecoder) 1 else 0) { p.softwareDecoder = it == 1 }
                    Option(
                        "Live stream stability buffer",
                        LIVE_BUFFER_LABELS,
                        LIVE_BUFFERS.indexOfFirst { it.first == p.liveBufferSec }.coerceAtLeast(1),
                    ) { a.app.hub.setLiveBuffer(LIVE_BUFFERS[it].first) }
                    Option("When you open a video again", listOf("Continue", "Ask every time", "Start over"), p.resumeMode) { p.resumeMode = it }
                    SwitchLine("Auto play next", null, p.autoNext) { p.autoNext = it }
                    SwitchLine("Remember speed", null, p.rememberSpeed) { p.rememberSpeed = it }
                    SwitchLine("Background play", "Keeps the sound playing when you leave a video", p.backgroundPlay) { p.backgroundPlay = it }
                    SwitchLine("Keep playing in the list", "Going back shrinks a playing video into a floating window", p.keepPlaying) { p.keepPlaying = it }
                    SwitchLine("Small window when you leave", "Continues in a floating window when you switch apps", p.autoPip) { p.autoPip = it }
                    Option("Audio language", languages.map { it.second }, languages.indexOfFirst { it.first == p.audioLanguage }) { p.audioLanguage = languages[it].first }
                    Section("Gestures")
                    val secs = listOf(5, 10, 15, 20, 30, 60)
                    Option("Skip forward and back by", secs.map { "$it seconds" }, secs.indexOf(p.seekSeconds)) { p.seekSeconds = secs[it] }
                    SwitchLine("Double tap to skip", null, p.doubleTapSeek) { p.doubleTapSeek = it }
                    SwitchLine("Slide sideways to seek", null, p.gestureSeek) { p.gestureSeek = it }
                    SwitchLine("Slide on the left for brightness", null, p.gestureBrightness) { p.gestureBrightness = it }
                    SwitchLine("Slide on the right for volume", null, p.gestureVolume) { p.gestureVolume = it }
                    SwitchLine("Pinch to zoom", null, p.pinchZoom) { p.pinchZoom = it }
                    SwitchLine("Hold the picture to speed up", null, p.longPress) { p.longPress = it }
                    Option("Long-press speed", LONG_SPEEDS.map(::speedText), LONG_SPEEDS.indexOf(p.longPressSpeed)) { p.longPressSpeed = LONG_SPEEDS[it] }
                    SwitchLine("Long press vibration", null, p.longPressVibrate) { p.longPressVibrate = it }
                }
                "Music" -> {
                    SwitchLine("Show music", "Adds the Music tab", p.showMusic) { p.showMusic = it; if (a.nav.tab == 1) a.nav.tab = 0 }
                    val short = listOf(0, 10, 30, 60, 120)
                    Option("Hide music shorter than", short.map { if (it == 0) "Show everything" else "$it seconds" }, short.indexOf(p.minMusicSeconds)) { p.minMusicSeconds = short[it]; a.app.library.refresh() }
                    SwitchLine("Only show songs", "Hides ringtones, recordings and voice messages",  p.hideVoiceNotes) { p.hideVoiceNotes = it; a.app.library.refresh() }
                    Line("Scan music") { a.app.library.refresh(); a.app.toast("Scanning music") }
                }
                else -> {
                    Option("Subtitle language", languages.map { it.second }, languages.indexOfFirst { it.first == p.subtitleLanguage }) { p.subtitleLanguage = languages[it].first }
                    Option("If subtitle letters look wrong", charsets.map { it.second }, charsets.indexOfFirst { it.first == p.subCharset }) { p.subCharset = charsets[it].first }
                    SwitchLine("Keep the video's own subtitle look", "Uses the colors and position made for the video", p.subBuiltIn) { p.subBuiltIn = it }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    pick?.let { (t, o, c) -> Box2(t, { pick = null }, null) { Choices(o, c.first) { c.second(it); pick = null } } }
}

@Composable
fun HiddenFoldersScreen(a: MainActivity) {
    val version by a.app.db.version.collectAsState()
    val list = remember(version) { a.app.db.hidden().sorted() }
    var showAll by remember { mutableStateOf(false) }
    Column {
        Bar("Hidden folders", a.nav::back) {
            if (list.isNotEmpty()) TextButton({ showAll = true }) { Text("Show all") }
        }
        if (list.isEmpty()) Empty("You haven't hidden any folders.") else LazyColumn { items(list) { f -> Line(f.substringAfterLast('/'), f, Icons.Folder, end = { TextButton({ a.app.db.setHidden(f, false) }) { Text("Show") } }) {} } }
    }
    if (showAll) Ask("Show all folders?", "${list.size} hidden ${if (list.size == 1) "folder" else "folders"} will appear in your lists again.", "Show all", {
        a.app.db.clearHidden()
        showAll = false
        a.app.toast("All folders shown")
    }, { showAll = false })
}

@Composable
fun ThemesScreen(a: MainActivity) = Column {
    val p = a.app.prefs
    val isCustom = p.theme == CUSTOM_THEME
    val preview = AppTheme("Custom", customBacks.getOrElse(p.customBg) { customBacks[0] }.back, customBacks.getOrElse(p.customBg) { customBacks[0] }.card, customAccents.getOrElse(p.customAccent) { customAccents[0] }, customBacks.getOrElse(p.customBg) { customBacks[0] }.dark)
    Bar("Theme", a.nav::back)
    LazyColumn {
        item {
            Section("Presets")
        }
        items(themes.size) { i ->
            val t = themes[i]
            Line(t.name, if (p.theme == i) "In use" else null, selected = p.theme == i, end = {
                Row(Modifier.clip(RoundedCornerShape(8.dp)).background(Color.Gray).padding(1.dp).clip(RoundedCornerShape(7.dp))) { listOf(t.back, t.card, t.accent).forEach { Box(Modifier.size(28.dp).background(it)) } }
            }) { p.theme = i }
        }
        item {
            HorizontalDivider(Modifier.padding(top = 8.dp), thickness = 0.5.dp)
            Section("Custom palette")
            Line("Custom", if (isCustom) "In use" else "Pick a background and accent", selected = isCustom, end = {
                Row(Modifier.clip(RoundedCornerShape(8.dp)).background(Color.Gray).padding(1.dp).clip(RoundedCornerShape(7.dp))) { listOf(preview.back, preview.card, preview.accent).forEach { Box(Modifier.size(28.dp).background(it)) } }
            }) { p.theme = CUSTOM_THEME }
            Text("Background", Modifier.padding(start = 16.dp, top = 8.dp, bottom = 6.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp)) {
                customBacks.forEachIndexed { i, bg ->
                    val on = isCustom && p.customBg == i
                    Box(
                        Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(bg.back)
                            .border(if (on) 2.5.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else Color.Gray.copy(alpha = 0.5f), CircleShape)
                            .clickable { p.customBg = i; p.theme = CUSTOM_THEME },
                    )
                }
            }
            Text("Accent", Modifier.padding(start = 16.dp, top = 12.dp, bottom = 6.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), Arrangement.spacedBy(10.dp)) {
                customAccents.forEachIndexed { i, c ->
                    val on = isCustom && p.customAccent == i
                    Box(
                        Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(c)
                            .border(if (on) 2.5.dp else 1.dp, if (on) MaterialTheme.colorScheme.onBackground else Color.Transparent, CircleShape)
                            .clickable { p.customAccent = i; p.theme = CUSTOM_THEME },
                    )
                }
            }
        }
    }
}

// Trash and cleaner

@Composable
fun NeedsAccess(a: MainActivity, title: String, why: String) = Column { Bar(title, a.nav::back); Empty(why, "Allow access to all files", onAction = a::askAllFiles) }

@Composable
fun TrashScreen(a: MainActivity) {
    if (!a.canWrite) { NeedsAccess(a, "Trash", "Trash needs access to all files so it can move them."); return }
    val app = a.app
    val version by app.db.version.collectAsState()
    val items = remember(version) { app.db.trash() }
    var chosen by remember { mutableStateOf<TrashItem?>(null) }
    var empty by remember { mutableStateOf(false) }
    Column {
        Bar("Trash", a.nav::back) { if (items.isNotEmpty()) TextButton({ empty = true }) { Text("Empty") } }
        if (items.isEmpty()) Empty("Deleted files appear here and are removed after ${FileOps.KEEP_DAYS} days.") else LazyColumn {
            items(items, { it.id }) { t ->
                val left = FileOps.KEEP_DAYS - (System.currentTimeMillis() - t.time) / 86_400_000L
                Line(File(t.original).name, "${bytes(t.size)} · $left days left", Icons.Trash) { chosen = t }
            }
        }
    }
    chosen?.let { t ->
        var sure by remember { mutableStateOf(false) }
        if (sure) Ask("Delete permanently?", "${File(t.original).name} can't be restored after this.", "Delete", { app.run { app.files.deleteForever(t) }; chosen = null }, { chosen = null })
        else Sheet(File(t.original).name, { chosen = null }) {
            Line("Restore", File(t.original).parent, Icons.History) { app.run("Restored") { app.files.restore(t) }; chosen = null }
            Line("Delete permanently", icon = Icons.Trash) { sure = true }
        }
    }
    if (empty) Ask("Empty Trash?", "${items.size} files will be deleted permanently and can't be restored.", "Delete all", {
        app.run("Trash is empty") { items.mapNotNull { app.files.deleteForever(it) }.firstOrNull() }; empty = false
    }, { empty = false })
}

@Composable
fun CleanerScreen(a: MainActivity) {
    val app = a.app
    val all by app.library.videos.collectAsState()
    val version by app.db.version.collectAsState()
    var kind by remember { mutableIntStateOf(0) }
    val found by produceState<List<Media>?>(null, all, kind, version) {
        value = null
        value = withContext(Dispatchers.IO) {
            val v = all.orEmpty()
            when (kind) {
                0 -> v.filter { it.size > 50L shl 20 }.sortedByDescending { it.size }
                // The oldest copy is left out, so selecting everything still keeps one of each.
                1 -> app.files.duplicates(v).flatMap { g -> g.sortedBy { it.date }.drop(1) }
                else -> app.db.allProgress().let { p -> v.filter { p[it.key]?.finished == true } }
            }
        }
    }
    Column {
        Bar("Cleaner", a.nav::back)
        Row(Modifier.padding(16.dp, 12.dp), Arrangement.spacedBy(8.dp)) { listOf("Large", "Duplicates", "Watched").forEachIndexed { i, n -> Pill(n, kind == i) { kind = i } } }
        val list = found
        when {
            list == null -> SkeletonList(10, 96.dp, 58.dp)
            list.isEmpty() -> Empty(listOf("No videos over 50 MB.", "No duplicate videos.", "No watched videos.")[kind])
            else -> {
                Text("${list.size} videos, ${bytes(list.sumOf { it.size })}. " + if (kind == 1) "One copy of each is kept and not listed." else "Long-press to select.", Modifier.padding(16.dp, 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                MediaList(a, list)
            }
        }
    }
}

// Private folder

@Composable
fun PrivateScreen(a: MainActivity) {
    val app = a.app
    val vault = app.vault
    if (!a.canWrite) { NeedsAccess(a, "Private Folder", "The private folder needs access to all files so it can move and encrypt your videos."); return }
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var forgot by remember { mutableStateOf(false) }

    fun task(job: suspend () -> Unit) { if (!busy) scope.launch { busy = true; try { job() } catch (e: Exception) { app.toast(e.message ?: "Something went wrong.") } finally { busy = false } } }

    BackHandler(forgot) { forgot = false }
    // The code is never shown again, so a stray Back must not lose it.
    BackHandler(code != null) { app.toast("Write the code down first, then tap the button below it.") }

    Column(Modifier.fillMaxSize()) {
        when {
            code != null -> {
                Bar("Recovery code", null)
                Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                    Text("Write this code down and keep it safe.", fontSize = 18.sp)
                    SelectionContainer { Text(code!!, Modifier.padding(vertical = 24.dp), fontSize = 21.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center) }
                    Text("It is the only way back to your private videos if you forget the PIN or reinstall the app. It won't be shown again.", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(24.dp))
                    Button({ code = null; app.vaultOpen = true }, Modifier.fillMaxWidth()) { Text("I've written it down") }
                }
            }
            forgot || vault.needsRecovery -> {
                var typed by remember { mutableStateOf("") }
                var pin by remember { mutableStateOf<String?>(null) }
                Bar("Recover private folder", { if (forgot) forgot = false else a.nav.back() })
                if (pin == null) Column(Modifier.padding(24.dp)) {
                    Text("Enter your recovery code.")
                    OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth().padding(vertical = 16.dp), placeholder = { Text("XXXXX-XXXXX-XXXXX-XXXXX") }, singleLine = true)
                    Button({ pin = "" }, Modifier.fillMaxWidth(), enabled = typed.count(Char::isLetterOrDigit) == 20) { Text("Next") }
                } else NewPin(busy) { p -> task {
                    if (withContext(Dispatchers.IO) { vault.recover(typed, p) }) { forgot = false; app.vaultOpen = true } else { app.toast("That recovery code isn't right."); pin = null }
                } }
            }
            !vault.hasPin -> { Bar("Private Folder", a.nav::back); NewPin(busy) { p -> task { code = withContext(Dispatchers.IO) { vault.create(p) } } } }
            !app.vaultOpen -> {
                Bar("Private Folder", a.nav::back)
                var wait by remember { mutableLongStateOf(vault.lockedForMs()) }
                LaunchedEffect(busy) { while (true) { wait = vault.lockedForMs(); delay(500) } }
                val finger = remember { Fingerprint(a) }
                if (app.prefs.fingerprint && finger.available) LaunchedEffect(Unit) { finger.ask { app.vaultOpen = true } }
                PinPad(if (wait > 0) "Too many tries. Wait ${time(wait + 999)}" else "Enter your PIN", busy || wait > 0, {
                    TextButton({ forgot = true }) { Text("Forgot PIN") }
                    if (app.prefs.fingerprint && finger.available) TextButton({ finger.ask { app.vaultOpen = true } }) { Text("Use fingerprint") }
                }) { p -> task { if (withContext(Dispatchers.Default) { vault.checkPin(p) }) app.vaultOpen = true else app.toast("Wrong PIN") } }
            }
            else -> PrivateList(a, ::task) { code = it }
        }
    }
}

/** Asks for a PIN twice. */
@Composable
private fun ColumnScope.NewPin(busy: Boolean, onDone: (String) -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    PinPad(if (first == null) "Choose a 4-digit PIN" else "Enter it again", busy) { p ->
        if (first == null) first = p else if (first == p) onDone(p) else { App.get(context).toast("The PINs don't match. Try again."); first = null }
    }
}

@Composable
private fun ColumnScope.PinPad(title: String, off: Boolean, under: @Composable () -> Unit = {}, onPin: (String) -> Unit) {
    var pin by remember(title) { mutableStateOf("") }
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.weight(1f).fillMaxWidth(), Arrangement.Center, Alignment.CenterHorizontally) {
        Text(title, fontSize = 20.sp)
        Row(Modifier.padding(28.dp), Arrangement.spacedBy(24.dp)) { repeat(4) { Box(Modifier.size(15.dp).clip(CircleShape).background(if (it < pin.length) scheme.primary else Color.Transparent).border(1.dp, if (it < pin.length) scheme.primary else scheme.onSurfaceVariant, CircleShape)) } }
        under()
    }
    Column(Modifier.fillMaxWidth().background(scheme.surfaceContainer).padding(vertical = 6.dp)) {
        listOf("123", "456", "789", " 0<").forEach { row ->
            Row(Modifier.fillMaxWidth()) { row.forEach { c ->
                Box(Modifier.weight(1f).height(62.dp).then(if (c == ' ') Modifier else Modifier.clickable(!off) {
                    if (c == '<') pin = pin.dropLast(1) else { pin += c; if (pin.length == 4) { val p = pin; pin = ""; onPin(p) } }
                }), Alignment.Center) { if (c == '<') Icon(Icons.Backspace, "Delete", Modifier.size(28.dp)) else Text("$c".trim(), fontSize = 33.sp) }
            } }
        }
    }
}

@Composable
private fun ColumnScope.PrivateList(a: MainActivity, task: (suspend () -> Unit) -> Unit, showCode: (String) -> Unit) {
    val app = a.app
    val list by produceState<List<Media>?>(null, app.vaultVersion) { value = withContext(Dispatchers.IO) { app.vault.list() } }
    var chosen by remember { mutableStateOf<Media?>(null) }
    var menu by remember { mutableStateOf(false) }
    var newPin by remember { mutableStateOf(false) }
    BackHandler(newPin) { newPin = false }
    if (newPin) { Bar("Change PIN", { newPin = false }); NewPin(false) { p -> task { withContext(Dispatchers.IO) { app.vault.setPin(p) }; newPin = false; app.toast("PIN changed") } }; return }
    Bar("Private Folder", a.nav::back) { Btn(Icons.Settings, "Private folder settings") { menu = true } }
    val items = list
    when {
        items == null -> SkeletonList(10, 96.dp, 58.dp)
        items.isEmpty() -> Empty("No private videos yet. Open the menu of any video and choose \"Move to Private Folder\".")
        else -> LazyColumn(Modifier.weight(1f)) { items(items, { it.path }) { m -> MediaRow(a, m, null, null, emptyList(), { chosen = m }, { chosen = m }) { a.playVideo(items, items.indexOf(m)) } } }
    }
    chosen?.let { m ->
        var sure by remember { mutableStateOf(false) }
        if (sure) Ask("Delete permanently?", "${m.name} doesn't go to Trash and can't be restored.", "Delete", { chosen = null; app.hub.forget(listOf(m)); task { withContext(Dispatchers.IO) { app.vault.delete(m) }?.let(app::toast); app.vaultVersion++ } }, { chosen = null })
        else Sheet(m.name, { chosen = null }) {
            Line("Unlock", "Moves it back to your videos", Icons.Unlock) { chosen = null; app.vaultMove(listOf(m), false) }
            Line("Delete permanently", icon = Icons.Trash) { sure = true }
        }
    }
    if (menu) Sheet("Private Folder", { menu = false }) {
        val finger = remember { Fingerprint(a) }
        if (finger.available) SwitchLine("Unlock with fingerprint", null, app.prefs.fingerprint) { on -> if (on) finger.ask { app.prefs.fingerprint = true } else app.prefs.fingerprint = false }
        Line("Change PIN") { menu = false; newPin = true }
        Line("Get a new recovery code", "The old code stops working") { menu = false; task { showCode(withContext(Dispatchers.IO) { app.vault.newRecoveryCode() }) } }
    }
}
