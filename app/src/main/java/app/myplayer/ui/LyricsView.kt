// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.ui

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import app.myplayer.data.Prefs
import app.myplayer.App
import app.myplayer.data.FoundLyrics
import app.myplayer.data.LyricLine
import app.myplayer.data.Lyrics
import app.myplayer.data.LyricsStore
import app.myplayer.data.Media
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The words of the current song, following along when they are timed. */
@Composable
fun LyricsView(app: App, m: Media, modifier: Modifier, setSmall: (Boolean) -> Unit, choose: () -> Unit) {
    val p = app.prefs
    val hub = app.hub
    var shownFor by remember { mutableStateOf("") }
    val lyrics by produceState<Result<Lyrics?>?>(null, m.key, app.lyricsVersion) { if (shownFor != m.key) value = null; shownFor = m.key; value = Result.success(withContext(Dispatchers.IO) { app.lyrics.saved(m) }) }
    // Pulling down puts the player's buttons away and pulling up brings them back. A list only passes on the pull it can't use itself, once it is at its top.
    val far = with(LocalDensity.current) { 70.dp.toPx() }
    val close by rememberUpdatedState { setSmall(true) }
    val pull = remember(far) {
        object : NestedScrollConnection {
            var sum = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                sum = if (consumed.y != 0f || available.y < 0 || source != NestedScrollSource.UserInput) 0f else sum + available.y
                if (sum > far) { sum = 0f; close() }
                return Offset.Zero
            }
            override suspend fun onPreFling(available: Velocity): Velocity { sum = 0f; return Velocity.Zero }
        }
    }
    val box = modifier.fillMaxWidth().nestedScroll(pull).pointerInput(far) {
        var sum = 0f
        detectVerticalDragGestures({ sum = 0f }, { sum = 0f }) { _, y ->
            sum += y
            if (sum > far) { sum = 0f; close() } else if (sum < -far) { sum = 0f; setSmall(false) }
        }
    }
    Box(box, Alignment.Center) {
        val l = lyrics?.getOrNull()
        when {
            lyrics == null -> Unit
            l == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No lyrics for this song yet", Modifier.padding(bottom = 16.dp), color = Color(0xB3FFFFFF), fontSize = 15.sp)
                Pill("Find lyrics", true, onClick = choose)
            }
            else -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                val now = if (l.synced) l.lines.indexOfLast { it.at + l.shift <= hub.position + 200 } else -1
                if (l.synced && !p.lyrAll) Karaoke(p, l, now, Modifier.weight(1f)) { hub.seekTo((it.at + l.shift).coerceAtLeast(0)) }
                else AllLines(p, l, now, Modifier.weight(1f)) { hub.seekTo((it.at + l.shift).coerceAtLeast(0)) }
            }
        }
    }
}

/** The gear beside "Lyrics" with a menu under it. The player's panel is the only thing people drag, so this one just drops down.
 * [cover] hears how much of the lyrics the menu hides, so the words can move below it while people set their timing. */
@Composable
fun LyricsMenu(app: App, m: Media, cover: (Int) -> Unit, choose: () -> Unit) = Box {
    var page by remember { mutableStateOf("") }
    Btn(Icons.Settings, "Lyrics options") { page = "options" }
    if (page.isNotEmpty()) {
        androidx.compose.runtime.DisposableEffect(Unit) { onDispose { cover(0) } }
        val edge = with(LocalDensity.current) { 8.dp.roundToPx() }
        val place = remember {
            object : androidx.compose.ui.window.PopupPositionProvider {
                override fun calculatePosition(anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize, layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize) =
                    androidx.compose.ui.unit.IntOffset((windowSize.width - popupContentSize.width - edge).coerceAtLeast(0), anchorBounds.bottom)
            }
        }
        androidx.compose.ui.window.Popup(place, { page = "" }, androidx.compose.ui.window.PopupProperties(focusable = true)) {
            androidx.compose.material3.Surface(Modifier.width(312.dp).onSizeChanged { cover(if (page == "options") it.height else 0) }, RoundedCornerShape(12.dp), Color(0xFF363638), Color.White, shadowElevation = 12.dp) {
                Column(Modifier.padding(vertical = 8.dp)) {
                    if (page == "style") LyricsStyle(app) { page = "options" }
                    else LyricsOptions(app, m, { page = "style" }) { page = ""; choose() }
                }
            }
        }
    }
}

/** The few things people need for lyrics, in plain words. */
@Composable
private fun LyricsOptions(app: App, m: Media, style: () -> Unit, choose: () -> Unit) {
    val p = app.prefs
    val scope = rememberCoroutineScope()
    val l by produceState<Lyrics?>(null, m.key, app.lyricsVersion) { value = withContext(Dispatchers.IO) { app.lyrics.saved(m) } }
    l?.takeIf { it.synced }?.let { now ->
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 6.dp), Arrangement.spacedBy(8.dp)) {
            Pill("One line at a time", !p.lyrAll) { p.lyrAll = false }
            Pill("All lines", p.lyrAll) { p.lyrAll = true }
        }
        fun move(by: Long?) { scope.launch { withContext(Dispatchers.IO) { app.lyrics.shift(m, now, by) }; app.lyricsVersion++ } }
        Row(Modifier.padding(start = 16.dp, end = 6.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Timing", Modifier.weight(1f), fontSize = 16.sp)
            Btn(Icons.Minus, "Lyrics sooner") { move(-200) }
            Text(if (now.shift == 0L) "0.0s" else String.format(java.util.Locale.US, "%+.1fs", now.shift / 1000f), Modifier.clickable { move(null) }.padding(vertical = 10.dp).widthIn(min = 44.dp), fontSize = 15.sp, textAlign = TextAlign.Center)
            Btn(Icons.Plus, "Lyrics later") { move(200) }
        }
        Text("Words too late? Tap −. Too early? Tap +.", Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), fontSize = 13.sp, lineHeight = 17.sp, color = Color(0x99FFFFFF))
    }
    Line("Color, size and font", icon = Icons.Shirt, end = { Icon(Icons.Right, null, Modifier.size(18.dp), Color(0x99FFFFFF)) }, onClick = style)
    Line("Wrong lyrics? Choose others", icon = Icons.Search, onClick = choose)
}

private val FONTS = listOf("Default" to FontFamily.Default, "Light" to FontFamily(android.graphics.Typeface.create("sans-serif-light", 0)), "Condensed" to FontFamily(android.graphics.Typeface.create("sans-serif-condensed", 0)), "Serif" to FontFamily.Serif, "Typewriter" to FontFamily.Monospace, "Handwriting" to FontFamily.Cursive, "Casual" to FontFamily(android.graphics.Typeface.create("casual", 0)))
private val COLORS = listOf(0xFFFFFFFF, 0xFFFFEB3B, 0xFFFFAE00, 0xFFFF7043, 0xFFFF5252, 0xFFFF6EC7, 0xFFB388FF, 0xFF64B5F6, 0xFF4DD0E1, 0xFF69F0AE, 0xFFC6FF00, 0xFFBDBDBD).map { it.toInt() }

/** The look of one line. The line being sung gets the highlight, the rest are smaller and fainter. */
@Composable
private fun look(p: Prefs, sung: Boolean, size: Float, plain: Boolean = false): TextStyle {
    val c = if (sung) (if (p.lyrColor == 0) MaterialTheme.colorScheme.primary else Color(p.lyrColor)) else Color(p.lyrRest).copy(alpha = if (plain) 1f else p.lyrFade)
    return TextStyle(color = c, fontSize = size.sp, lineHeight = (size * p.lyrGap).sp, fontFamily = FONTS[p.lyrFont.coerceIn(FONTS.indices)].second, fontWeight = if (sung && p.lyrBold) FontWeight.Bold else FontWeight.Normal,
        fontStyle = if (p.lyrItalic) FontStyle.Italic else FontStyle.Normal, textAlign = listOf(TextAlign.Start, TextAlign.Center, TextAlign.End)[p.lyrAlign.coerceIn(0, 2)],
        shadow = when (p.lyrEffect) { 1 -> Shadow(Color.Black, Offset(3f, 3f), 6f); 2 -> if (sung) Shadow(c, Offset.Zero, 28f) else null; else -> null })
}
private fun words(p: Prefs, s: String) = if (p.lyrCaps) s.uppercase() else s

/** Only the line being sung, with the chosen number of fainter lines around it. */
@Composable
private fun Karaoke(p: Prefs, l: Lyrics, now: Int, modifier: Modifier, jump: (LyricLine) -> Unit) = AnimatedContent(now, modifier.fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center, label = "line", transitionSpec = {
    val d = if (targetState >= initialState) 1 else -1
    (slideInVertically(tween(260)) { d * it / 8 } + fadeIn(tween(260))) togetherWith (slideOutVertically(tween(220)) { -d * it / 8 } + fadeOut(tween(160)))
}) { n ->
    val text = l.lines.getOrNull(n)?.text.orEmpty()
    // Empty lines mark a pause, so the words on either side of it are shown instead.
    val before = (n - 1 downTo 0).asSequence().map { l.lines[it] }.filter { it.text.isNotEmpty() }.take(p.lyrAround).toList().reversed()
    val after = (n + 1..l.lines.lastIndex).asSequence().map { l.lines[it] }.filter { it.text.isNotEmpty() }.take(p.lyrAround).toList()
    @Composable fun side(x: LyricLine?) = Text(words(p, x?.text.orEmpty()), Modifier.fillMaxWidth().then(if (x != null) Modifier.clickable { jump(x) } else Modifier).padding(vertical = 7.dp), style = look(p, false, p.lyrSize * 0.62f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        // Missing neighbours keep their place, so the sung line stays where it is.
        repeat(p.lyrAround - before.size) { side(null) }
        before.forEach { side(it) }
        Text(words(p, text).ifEmpty { "♪" }, Modifier.fillMaxWidth().padding(vertical = 12.dp), style = look(p, true, p.lyrSize * (if (text.length > 90) 0.7f else if (text.length > 55) 0.84f else 1f)))
        after.forEach { side(it) }
        repeat(p.lyrAround - after.size) { side(null) }
    }
}

@Composable
private fun AllLines(p: Prefs, l: Lyrics, now: Int, modifier: Modifier, jump: (LyricLine) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(now) { if (now >= 0 && !state.isScrollInProgress) state.animateScrollToItem(now, -(state.layoutInfo.viewportSize.height * 2 / 5)) }
    LazyColumn(modifier.fillMaxWidth(), state, contentPadding = PaddingValues(28.dp, 24.dp)) {
        itemsIndexed(l.lines) { i, line ->
            Text(words(p, line.text).ifEmpty { if (l.synced) "♪" else " " }, Modifier.fillMaxWidth().then(if (l.synced) Modifier.clickable { jump(line) } else Modifier).padding(vertical = 7.dp), style = look(p, i == now, p.lyrSize * if (i == now) 0.7f else 0.62f, plain = !l.synced))
        }
    }
}

/** Everything about how lyrics look, with a sample that changes along. */
@Composable
private fun LyricsStyle(app: App, back: () -> Unit) {
    val p = app.prefs
    Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) { Btn(Icons.Back, "Back to lyrics options", onClick = back); Text("Color, size and font", Modifier.padding(start = 4.dp), fontSize = 16.sp) }
    val accent = MaterialTheme.colorScheme.primary.toArgb()
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().background(Color(0xFF202021), RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = p.lyrDim), RoundedCornerShape(8.dp)).padding(14.dp, 10.dp)) {
            Text(words(p, "The line before"), Modifier.fillMaxWidth(), style = look(p, false, p.lyrSize * 0.62f), maxLines = 1)
            Text(words(p, "The line being sung"), Modifier.fillMaxWidth().padding(vertical = 4.dp), style = look(p, true, p.lyrSize), maxLines = 2)
        }
    }
    @Composable fun head(s: String) = Text(s, Modifier.padding(16.dp, 10.dp, 16.dp, 4.dp), fontSize = 15.sp)
    @Composable fun pick(names: List<String>, chosen: Int, on: (Int) -> Unit) = Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 4.dp), Arrangement.spacedBy(8.dp)) { names.forEachIndexed { i, n -> Pill(n, i == chosen) { on(i) } } }
    Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
        head("Highlight color")
        Swatches(listOf(accent) + COLORS, if (p.lyrColor == 0) accent else p.lyrColor) { p.lyrColor = if (it == accent) 0 else it }
        head("Other lines")
        Swatches(COLORS, p.lyrRest) { p.lyrRest = it }
        LabeledSlider("Visibility of other lines", p.lyrFade * 100, 10f..100f, "${Math.round(p.lyrFade * 100)}%") { p.lyrFade = it / 100 }
        LabeledSlider("Lines around the sung one", p.lyrAround.toFloat(), 0f..4f, "${p.lyrAround}") { p.lyrAround = Math.round(it) }
        LabeledSlider("Text size", p.lyrSize, 16f..48f, "${p.lyrSize.toInt()}") { p.lyrSize = Math.round(it).toFloat() }
        LabeledSlider("Line spacing", p.lyrGap * 100, 100f..200f, "${Math.round(p.lyrGap * 100)}%") { p.lyrGap = it / 100 }
        LabeledSlider("Darken background", p.lyrDim * 100, 0f..90f, "${Math.round(p.lyrDim * 100)}%") { p.lyrDim = it / 100 }
        head("Font"); pick(FONTS.map { it.first }, p.lyrFont) { p.lyrFont = it }
        head("Alignment"); pick(listOf("Left", "Center", "Right"), p.lyrAlign) { p.lyrAlign = it }
        head("Effect"); pick(listOf("None", "Shadow", "Glow"), p.lyrEffect) { p.lyrEffect = it }
        SwitchLine("Bold", null, p.lyrBold) { p.lyrBold = it }
        SwitchLine("Italic", null, p.lyrItalic) { p.lyrItalic = it }
        SwitchLine("Capital letters", null, p.lyrCaps) { p.lyrCaps = it }
        Line("Reset") { p.lyrColor = 0; p.lyrRest = -1; p.lyrFade = 0.4f; p.lyrAround = 1; p.lyrSize = 28f; p.lyrGap = 1.3f; p.lyrDim = 0f; p.lyrFont = 0; p.lyrAlign = 1; p.lyrEffect = 0; p.lyrBold = true; p.lyrItalic = false; p.lyrCaps = false }
    }
}

/** Type the song and artist, then pick the right version from the list. */
@Composable
fun LyricsSearch(app: App, m: Media, close: () -> Unit) {
    val guess = remember(m.key) { LyricsStore.guess(m) }
    var title by remember { mutableStateOf(guess.first) }
    var artist by remember { mutableStateOf(guess.second) }
    var found by remember { mutableStateOf<List<FoundLyrics>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val scope = rememberCoroutineScope()
    fun find() {
        if (title.isBlank() && artist.isBlank()) { problem = "Type the song or the artist."; return }
        job?.cancel() // the newest search wins
        busy = true; problem = null; found = null
        job = scope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { app.lyrics.search(title, artist, (m.duration / 1000).toInt()) } }
            ensureActive()
            r.onSuccess { found = it }.onFailure { problem = if (it is java.io.IOException) "Couldn't connect. Check your internet connection." else it.message }
            busy = false
        }
    }
    LaunchedEffect(Unit) { find() }
    Sheet("Choose lyrics", close, scroll = false, handle = true) {
        Entry(title, "Song", Modifier.padding(horizontal = 16.dp), label = "Song", type = KeyboardType.Text) { title = it }
        Spacer(Modifier.height(10.dp))
        Entry(artist, "Artist", Modifier.padding(horizontal = 16.dp), label = "Artist", type = KeyboardType.Text) { artist = it }
        Row(Modifier.padding(16.dp, 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Pill(if (busy) "Searching…" else "Search", true) { find() }
            Btn(Icons.Swap, "Swap song and artist") { val t = title; title = artist; artist = t; find() }
        }
        problem?.let { Text(it, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), color = Color(0xFFFF8A80), fontSize = 14.sp, textAlign = TextAlign.Center) }
        if (found?.isEmpty() == true) Text("No lyrics found for this. Try just the song name, or a few words of it.", Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
            items(found.orEmpty(), { it.id }) { f ->
                Line("${f.title} · ${f.artist}", listOf(f.album, time(f.seconds * 1000L), if (f.synced.isNotBlank()) "Follows the song" else "Text only").filter { it.isNotEmpty() }.joinToString(" · ")) {
                    scope.launch { withContext(Dispatchers.IO) { app.lyrics.save(m, f) }; app.lyricsVersion++; close() }
                }
            }
        }
    }
}
