// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.Orientation
import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.blur
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myplayer.App
import app.myplayer.MainActivity
import app.myplayer.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

sealed interface Screen : java.io.Serializable {
    data object Home : Screen
    data object Search : Screen
    data class FolderView(val path: String, val audio: Boolean) : Screen
    data class Directory(val path: String) : Screen
    data object Recent : Screen
    data object Movies : Screen
    data object Channels : Screen
    data class MusicGroup(val kind: Int, val name: String) : Screen
    data class PlaylistView(val id: Long, val name: String) : Screen
    data object History : Screen
    data object Trash : Screen
    data object Private : Screen
    data object Cleaner : Screen
    data object Settings : Screen
    data class SettingsPage(val name: String) : Screen
    data object HiddenFolders : Screen
    data object EqualizerView : Screen
    data object Themes : Screen
    data object NowPlaying : Screen
}

class Nav {
    val stack = mutableStateListOf<Screen>(Screen.Home)
    var tab by mutableIntStateOf(0)
    var selecting by mutableStateOf(false)
    fun go(s: Screen) { selecting = false; if (stack.last() != s) stack.add(s) }
    fun back() { selecting = false; if (stack.size > 1) stack.removeAt(stack.size - 1) }

    /** Stored as bytes, so a state saved by another version of the app is skipped instead of crashing. */
    fun save(to: android.os.Bundle) {
        // The private folder asks to be unlocked again, so it isn't kept.
        val open = ArrayList(stack.takeWhile { it !is Screen.Private })
        to.putByteArray("screens", java.io.ByteArrayOutputStream().also { o -> java.io.ObjectOutputStream(o).use { it.writeObject(open) } }.toByteArray())
        to.putInt("tab", tab)
    }

    fun restore(from: android.os.Bundle) {
        val bytes = from.getByteArray("screens") ?: return
        val open = runCatching { (java.io.ObjectInputStream(bytes.inputStream()).use { it.readObject() } as List<*>).map { it as Screen } }.getOrNull()
        if (open.isNullOrEmpty()) return
        stack.clear(); stack.addAll(open)
        tab = from.getInt("tab")
    }
}

private const val DAY = 86_400_000L
private fun isNew(m: Media, p: Progress?) = p == null && System.currentTimeMillis() - m.date < 7 * DAY
private fun shortDate(t: Long): String {
    val now = java.util.Calendar.getInstance()
    val c = java.util.Calendar.getInstance().apply { timeInMillis = t }
    val year = c.get(java.util.Calendar.YEAR)
    val md = "${c.get(java.util.Calendar.MONTH) + 1}-${c.get(java.util.Calendar.DAY_OF_MONTH)}"
    return if (year == now.get(java.util.Calendar.YEAR)) md else "$year-$md"
}

@Composable
fun ShowScreen(a: MainActivity, s: Screen) {
    when (s) {
        Screen.Home -> HomeScreen(a)
        Screen.Search -> SearchScreen(a)
        is Screen.FolderView -> {
            val all by (if (s.audio) a.app.library.music else a.app.library.videos).collectAsState()
            MediaScreen(a, Folder(s.path, emptyList()).name, all.orEmpty().filter { it.folder == s.path })
        }
        Screen.Channels -> ChannelsScreen(a)
        Screen.Recent -> {
            val all by a.app.library.videos.collectAsState()
            MediaScreen(a, "Recent", all.orEmpty().filter { System.currentTimeMillis() - it.date < 30 * DAY })
        }
        Screen.Movies -> {
            val all by a.app.library.videos.collectAsState()
            val version by a.app.db.version.collectAsState()
            val hidden = remember(version) { a.app.db.hidden() }
            val list = remember(all, hidden, a.app.prefs.movieYes, a.app.prefs.movieNo) { all?.let { l -> a.app.movies.pick(l.filter { it.folder !in hidden }) } }
            if (list != null) MediaScreen(a, "Movies", list, "No movies found. To add one yourself, tap ⋮ next to a video and choose Add to Movies.")
        }
        is Screen.Directory -> DirectoryScreen(a, s.path)
        is Screen.MusicGroup -> {
            val all by a.app.library.music.collectAsState()
            MediaScreen(a, s.name, all.orEmpty().filter { groupName(it, s.kind) == s.name })
        }
        is Screen.PlaylistView -> PlaylistScreen(a, s)
        Screen.History -> HistoryScreen(a)
        Screen.Trash -> TrashScreen(a)
        Screen.Private -> PrivateScreen(a)
        Screen.Cleaner -> CleanerScreen(a)
        Screen.Settings -> SettingsScreen(a)
        is Screen.SettingsPage -> SettingsPage(a, s.name)
        Screen.HiddenFolders -> HiddenFoldersScreen(a)
        Screen.EqualizerView -> Column { Bar("Equalizer", a.nav::back); EqualizerPanel(a.app, Modifier.weight(1f)) }
        Screen.Themes -> ThemesScreen(a)
        Screen.NowPlaying -> NowPlayingScreen(a)
    }
}

@Composable
fun AccessScreen(a: MainActivity) = Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
    Icon(Icons.Folder, null, Modifier.size(72.dp), MaterialTheme.colorScheme.primary)
    Text("Allow access to all files", Modifier.padding(top = 24.dp), fontSize = 20.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    Text("ZPlayer needs it to find your videos and subtitles.", Modifier.padding(top = 12.dp, bottom = 28.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    GreenButton("Allow", onClick = a::askAllFiles)
    TextButton(a::askMedia, Modifier.padding(top = 8.dp)) { Text("Only videos and music") }
}

// Home

@Composable
private fun HomeScreen(a: MainActivity) {
    val music = a.app.prefs.showMusic
    val tabs = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    // Back goes to the first tab before it leaves the app.
    BackHandler(a.nav.tab != 0) { a.nav.selecting = false; a.nav.tab = 0 }
    Column {
        Box(Modifier.weight(1f)) {
            tabs.SaveableStateProvider(a.nav.tab) {
                when (a.nav.tab) { 0 -> VideoHome(a); 1 -> MusicHome(a); else -> PlaylistHome(a) }
            }
        }
        MiniPlayer(a)
        Row(Modifier.fillMaxWidth().height(tall(56))) {
            listOf(Triple(0, "Video", Icons.Clapper), Triple(1, "Music", Icons.Music), Triple(2, "Playlist", Icons.Playlist)).filter { music || it.first != 1 }.forEach { (i, n, icon) ->
                val c = if (a.nav.tab == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                Column(Modifier.weight(1f).fillMaxHeight().clickable { a.nav.selecting = false; a.nav.tab = i }, Arrangement.Center, Alignment.CenterHorizontally) {
                    Icon(icon, null, Modifier.size(24.dp), c)
                    Text(n, color = c, fontSize = 10.sp, lineHeight = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun VideoHome(a: MainActivity) {
    val app = a.app
    val all by app.library.videos.collectAsState()
    val version by app.db.version.collectAsState()
    val hidden = remember(version) { app.db.hidden() }
    val list = remember(all, hidden) { all?.let { l -> if (hidden.isEmpty()) l else l.filter { it.folder !in hidden } } }
    val folders = app.prefs.folderView
    var sorting by remember { mutableStateOf(false) }
    if (sorting) SortDialog(app, folders) { sorting = false }
    // Selecting needs the plain list. The folders come back once it's over.
    var foldersAgain by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(a.nav.selecting) { if (!a.nav.selecting && foldersAgain) { foldersAgain = false; app.prefs.folderView = true } }
    Column {
        if (!a.nav.selecting) Bar("Video", null) {
            Btn(Icons.Search, "Search") { a.nav.go(Screen.Search) }
            MoreMenu(listOfNotNull(
                Triple("Select", Icons.Select) { foldersAgain = app.prefs.folderView; app.prefs.folderView = false; a.nav.selecting = true },
                Triple("Network Stream", Icons.Signal) { a.nav.go(Screen.Channels) },
                Triple("Open File", Icons.Folder) { a.openFile() },
                Triple("Theme", Icons.Shirt) { a.nav.go(Screen.Themes) },
                Triple("Refresh", Icons.Refresh) { app.library.refresh() },
                Triple("Equalizer", Icons.Equalizer) { a.nav.go(Screen.EqualizerView) },
                Triple("Settings", Icons.Settings) { a.nav.go(Screen.Settings) },
                Triple("Buy me a coffee", Icons.Coffee) { a.openLink(COFFEE) },
            ))
        }
        val sortedVideos = remember(list, app.prefs.sort, app.prefs.sortDesc) { list?.let(app.library::sorted).orEmpty() }
        val folderCount = remember(list) { list?.let { Library.folders(it).size } ?: 0 }
        val totalSize = remember(list) { list?.let { bytes(it.sumOf { m -> m.size }) } }
        val head: @Composable () -> Unit = {
            Column {
                if (!a.canWrite) Text("Allow access to all files to see every video, use Trash and load subtitles.", Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)).clickable { a.askAllFiles() }.padding(16.dp, 10.dp), fontSize = 13.sp)
                Chips(a)
                RecentStrip(a, version)
                if (list != null) CountLine(a, if (folders) "$folderCount FOLDERS" else "${list.size} VIDEOS", if (folders) null else totalSize, !folders) { sorting = true }
            }
        }
        if (list == null) { head(); SkeletonList(10, 96.dp, 58.dp) }
        else Pull(Modifier.weight(1f), app.library::reload) { if (folders) FolderList(a, list, false, head) else MediaList(a, sortedVideos, header = head) }
    }
}

/** History and the view switch share one pill; the rest follow it. */
@Composable
private fun Chips(a: MainActivity) = Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp), Arrangement.spacedBy(4.dp)) {
    val folders = a.app.prefs.folderView
    val ink = LocalContentColor.current
    Row(Modifier.height(tall(35)).clip(RoundedCornerShape(18.dp)).background(ink.copy(alpha = 0.1f)), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(34.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)).clickable { a.nav.go(Screen.History) }, Alignment.Center) { Icon(Icons.Clock, "History", Modifier.size(16.dp), MaterialTheme.colorScheme.primary) }
        Row(Modifier.fillMaxHeight().clickable { a.app.prefs.folderView = !folders }.padding(start = 6.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (folders) Icons.AllVideos else Icons.Folder, null, Modifier.size(15.dp), ink.copy(alpha = 0.6f))
            Text(if (folders) "All Videos" else "All Folders", Modifier.padding(start = 6.dp), fontSize = 14.sp)
        }
    }
    Chip("Movies", Icons.Film) { a.nav.go(Screen.Movies) }
    Chip("Private", Icons.FolderLock) { a.nav.go(Screen.Private) }
    Chip("Trash", Icons.Trash) { a.nav.go(Screen.Trash) }
    Chip("Clean up", Icons.Broom) { a.nav.go(Screen.Cleaner) }
    Chip("Network Stream", Icons.Globe) { a.nav.go(Screen.Channels) }
}

/** What was watched last, as wide thumbnails. */
@Composable
private fun RecentStrip(a: MainActivity, version: Int) {
    val videos by a.app.library.videos.collectAsState()
    val items = remember(version, videos) {
        a.app.db.history().filter { !it.audio && it.uri.startsWith("file://") }.take(12).mapNotNull { p -> a.app.library.find(p.uri.removePrefix("file://"))?.let { it to p } }
    }
    if (items.isEmpty()) { Spacer(Modifier.height(10.dp)); return }
    LazyRow(contentPadding = PaddingValues(16.dp, 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(items, { it.second.key }) { (m, p) -> Picture(m, p, Modifier.width(144.dp).height(81.dp).clickable { a.playVideo(items.map { it.first }, items.indexOfFirst { it.first == m }) }, play = true) }
        item { Box(Modifier.height(81.dp).width(40.dp), Alignment.Center) { Btn(Icons.Right, "All history") { a.nav.go(Screen.History) } } }
    }
}

@Composable
private fun CountLine(a: MainActivity, count: String, size: String?, style: Boolean, onSort: () -> Unit) = Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(count, fontSize = 13.sp)
    if (size != null) Text(size, Modifier.padding(start = 15.dp), fontSize = 13.sp)
    Spacer(Modifier.weight(1f))
    if (style) StyleBtn(a, 20)
    Btn(Icons.UpDown, "Sort", Modifier.size(36.dp), size = 19, onClick = onSort)
}

/** Steps through list, grid and full titles. */
@Composable
private fun StyleBtn(a: MainActivity, size: Int) = Btn(listOf(Icons.ListStyle, Icons.GridStyle, Icons.TextStyle)[a.app.prefs.layout], "Change layout", Modifier.size(if (size < 24) 36.dp else 48.dp), size = size) { a.app.prefs.layout = (a.app.prefs.layout + 1) % 3 }

@Composable
private fun SortDialog(app: App, short: Boolean = false, close: () -> Unit) {
    val p = app.prefs
    var by by remember { mutableIntStateOf(p.sort) }
    var down by remember { mutableStateOf(p.sortDesc) }
    val order = listOf("A first" to "Z first", "Oldest first" to "Newest first", "Smallest first" to "Largest first", "Shortest first" to "Longest first")[by]
    Box2("Sort by", close, "OK", onYes = { p.sort = by; p.sortDesc = down; close() }) {
        Choices(if (short) listOf("Name", "Date", "Size") else listOf("Name", "Date", "Size", "Length"), by) { by = it; down = it != 0 }
        Spacer(Modifier.height(18.dp))
        // Names start with A to Z, everything else with the biggest or newest.
        if (by == 0) Choices(listOf(order.first, order.second), if (down) 1 else 0) { down = it == 1 }
        else Choices(listOf(order.second, order.first), if (down) 0 else 1) { down = it == 0 }
    }
}

@Composable
private fun FolderRow(name: String, count: String?, green: String? = null, isNew: Boolean = false, icon: ImageVector = Icons.Folder, onMore: (() -> Unit)? = null, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().height(tall(53)).combinedClickable(onClick = onClick, onLongClick = onMore).padding(start = 17.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(36.dp), LocalContentColor.current.copy(alpha = 0.32f))
        Row(Modifier.weight(1f).padding(start = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f, false), fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (count != null) Text(count, Modifier.padding(start = 9.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (green != null) Text(green, Modifier.padding(start = 6.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
            if (isNew) NewBadge(Modifier.padding(start = 9.dp))
        }
        if (onMore != null) Dots("More about $name", onClick = onMore)
    }

@Composable
private fun Dots(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) = Box(modifier.width(40.dp).height(44.dp).clickable(onClick = onClick), Alignment.Center) { Icon(Icons.More, label, Modifier.size(22.dp), MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable
private fun FolderList(a: MainActivity, list: List<Media>, audio: Boolean, head: @Composable () -> Unit = {}) {
    val p = a.app.prefs
    val version by a.app.db.version.collectAsState()
    val progress = remember(version) { a.app.db.allProgress() }
    val folders = remember(list, p.sort, p.sortDesc) {
        val by: Comparator<Folder> = when (p.sort) { 0 -> Comparator { x, y -> Library.natural(x.name, y.name) }; 2 -> compareBy { it.size }; else -> compareBy { f -> f.items.maxOf { it.date } } }
        Library.folders(list).sortedWith(if (p.sortDesc) by.reversed() else by)
    }
    var menu by remember { mutableStateOf<Folder?>(null) }
    LazyColumn(Modifier.fillMaxSize()) {
        item { head() }
        if (!audio) { val recent = list.count { System.currentTimeMillis() - it.date < 30 * DAY }; item { FolderRow("Recent", null, if (recent > 0) "$recent videos added" else null, icon = Icons.Card) { a.nav.go(Screen.Recent) } } }
        items(folders, { it.path }) { f -> FolderRow(f.name, "${f.items.size}", isNew = !audio && f.items.any { isNew(it, progress[it.key]) }, onMore = { menu = f }) { a.nav.go(Screen.FolderView(f.path, audio)) } }
        if (!audio) item { FolderRow("Browse files", null, icon = Icons.FindFile) { a.nav.go(Screen.Directory(android.os.Environment.getExternalStorageDirectory().path)) } }
    }
    menu?.let { FolderMenu(a, it, audio) { menu = null } }
}

@Composable
private fun FolderMenu(a: MainActivity, f: Folder, audio: Boolean, close: () -> Unit) {
    val app = a.app
    var page by remember { mutableStateOf("") }
    val need = { then: String -> if (a.canWrite) page = then else { close(); a.askAllFiles() } }
    when (page) {
        "delete" -> Ask("Delete", "Move ${f.items.size} files from ${f.name} to Trash? You can restore them for ${FileOps.KEEP_DAYS} days.", "Delete", { app.trash(f.items); close() }, close)
        "rename" -> AskText("Rename", f.name, "OK", onNo = close) { n -> app.run { app.files.renameFolder(f.path, n) }; close() }
        "playlist" -> PlaylistPicker(app, f.items, close)
        "lock" -> LockAsk(a, f.items, close, close)
        else -> Sheet(f.name, close) {
            if (!audio) Line("Move to Private Folder", icon = Icons.FolderLock) { need("lock") }
            Line(if (audio) "Play" else "Background Play", icon = if (audio) Icons.Play else Icons.Headphones) {
                close(); val s = app.library.sorted(f.items)
                if (audio) a.playMusic(s, 0) else { app.prefs.backgroundPlay = true; app.hub.play(s, 0) }
            }
            Line("Hide this folder", icon = Icons.EyeOff) { app.db.setHidden(f.path, true); close() }
            Line("Add to playlist", icon = Icons.PlusBox) { page = "playlist" }
            Line("Rename", icon = Icons.Pencil) { need("rename") }
            Line("Delete", icon = Icons.Trash) { need("delete") }
            Line("Share", icon = Icons.Share) { a.share(f.items); close() }
        }
    }
}

/** Plain file browser for videos the scanner misses. */
@Composable
private fun DirectoryScreen(a: MainActivity, path: String) {
    val list by produceState<List<java.io.File>?>(null, path) {
        value = withContext(Dispatchers.IO) { java.io.File(path).listFiles().orEmpty().filter { (it.isDirectory || it.extension.lowercase() in Library.VIDEO_EXT) && (a.app.prefs.showHidden || !it.name.startsWith(".")) }.sortedWith(compareBy<java.io.File> { !it.isDirectory }.thenComparator { x, y -> Library.natural(x.name, y.name) }) }
    }
    Column {
        Bar(if (path == android.os.Environment.getExternalStorageDirectory().path) "Internal storage" else path.substringAfterLast('/'), a.nav::back)
        if (path != android.os.Environment.getExternalStorageDirectory().path) Text(place(path), Modifier.padding(16.dp, 8.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val files = list
        if (files != null && files.isEmpty()) Empty("No videos or folders here.") else LazyColumn(Modifier.weight(1f)) {
            items(files.orEmpty(), { it.path }) { f ->
                FolderRow(f.name, null, icon = if (f.isDirectory) Icons.Folder else Icons.AllVideos) {
                    if (f.isDirectory) a.nav.go(Screen.Directory(f.path)) else {
                        val videos = files.orEmpty().filter { it.isFile }.map { x -> a.app.library.find(x.path) ?: Media(android.net.Uri.fromFile(x), x.path, x.name, x.length(), 0, x.lastModified(), false) }
                        a.playVideo(videos, videos.indexOfFirst { it.path == f.path })
                    }
                }
            }
        }
        MiniPlayer(a)
    }
}

@Composable
fun MediaScreen(a: MainActivity, title: String, items: List<Media>, empty: String? = null) {
    var sorting by remember { mutableStateOf(false) }
    val audio = items.any { it.audio }
    Column {
        if (!a.nav.selecting) Bar(title, a.nav::back) {
            if (!audio) StyleBtn(a, 24)
            MoreMenu(listOf(Triple("Select", Icons.Select) { a.nav.selecting = true }, Triple("Sort by", Icons.UpDown) { sorting = true }, Triple("Refresh", Icons.Refresh) { a.app.library.refresh() }))
        }
        Pull(Modifier.weight(1f), a.app.library::reload) {
            if (items.isEmpty()) Empty(empty ?: if (audio) "No music" else "No Video", pull = true)
            else {
                val sortedItems = remember(items, a.app.prefs.sort, a.app.prefs.sortDesc) { a.app.library.sorted(items) }
                val totalSize = remember(items) { bytes(items.sumOf { it.size }) }
                MediaList(a, sortedItems) {
                    Text("${items.size} ${if (audio) "SONGS" else "VIDEOS"}     $totalSize", Modifier.padding(16.dp, 8.dp, 16.dp, 0.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        MiniPlayer(a)
    }
    if (sorting) SortDialog(a.app) { sorting = false }
}

// Lists of media

@Composable
fun MediaList(a: MainActivity, items: List<Media>, playlist: Long? = null, cover: Boolean = false, header: (@Composable () -> Unit)? = null) {
    val app = a.app
    val version by app.db.version.collectAsState()
    val progress = remember(version) { app.db.cachedProgress() }
    val formatsByPath by app.library.subBadges.collectAsState()
    var chosen by remember { mutableStateOf(setOf<String>()) }
    LaunchedEffect(a.nav.selecting) { if (!a.nav.selecting) chosen = emptySet() }
    var menu by remember { mutableStateOf<List<Media>?>(null) }
    val selecting = a.nav.selecting
    val open = { m: Media ->
        if (selecting) chosen = if (m.path in chosen) chosen - m.path else chosen + m.path
        else { val same = items.filter { it.audio == m.audio }; if (m.audio) a.playMusic(same, same.indexOf(m)) else a.playVideo(same, same.indexOf(m)) }
    }
    val long = { m: Media -> a.nav.selecting = true; chosen = chosen + m.path }
    androidx.activity.compose.BackHandler(selecting) { a.nav.selecting = false }
    Column {
        if (selecting) Row(Modifier.fillMaxWidth().height(56.dp).background(MaterialTheme.colorScheme.surfaceContainer), verticalAlignment = Alignment.CenterVertically) {
            Btn(Icons.Close, "Stop selecting", Modifier.padding(start = 4.dp)) { a.nav.selecting = false }
            Text("${chosen.size}/${items.size}", Modifier.weight(1f).padding(start = 16.dp), fontSize = 20.sp)
            Btn(Icons.Share, "Share selected") { if (chosen.isNotEmpty()) a.share(items.filter { it.path in chosen }) }
            Btn(Icons.More, "Actions for selected") { if (chosen.isNotEmpty()) menu = items.filter { it.path in chosen } }
            Checkbox(chosen.size == items.size && items.isNotEmpty(), { chosen = if (it) items.map { m -> m.path }.toSet() else emptySet() })
        }
        if (app.prefs.layout == 1 && (cover || items.none { it.audio })) LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
            if (header != null) item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { header() }
            items(items, key = { it.path }, contentType = { 1 }) { m ->
                Column(Modifier.combinedClickable(onClick = { open(m) }, onLongClick = { long(m) }).padding(8.dp, 6.dp)) {
                    Box { Picture(m, progress[m.key], Modifier.fillMaxWidth().aspectRatio(16f / 9)); if (selecting) Checkbox(m.path in chosen, null, Modifier.align(Alignment.TopEnd).padding(6.dp)) }
                    Row(Modifier.padding(top = 7.dp)) {
                        Text(m.label, Modifier.weight(1f), fontSize = 14.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!selecting) Icon(Icons.More, "More about ${m.name}", Modifier.size(22.dp).clickable { menu = listOf(m) }, MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!m.audio && isNew(m, progress[m.key])) NewBadge(Modifier.padding(end = 4.dp))
                        formatsByPath[m.path].orEmpty().take(1).forEach { FormatBadge(it) }
                        if (m.audio) Text(songLine(m), Modifier.weight(1f).padding(end = 6.dp), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant) else Spacer(Modifier.weight(1f))
                        Text(if (if (cover) app.prefs.listSort == 3 else app.prefs.sort == 2) bytes(m.size) else shortDate(m.date), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
            if (header != null) item { header() }
            items(items, key = { it.path }, contentType = { 1 }) { m ->
                SwipeLeftToRemove(
                    itemKey = "${playlist ?: 0L}_${m.path}",
                    enabled = playlist != null && !selecting,
                    label = if (playlist == Db.FAVORITES) "Unfavorite" else "Remove",
                    onRemove = {
                        if (playlist != null) {
                            app.db.removeFromPlaylist(playlist, listOf(m.path))
                            val msg = if (playlist == Db.FAVORITES) "Removed from favorites" else "Removed from playlist"
                            app.toast(msg, "Undo") { app.db.addToPlaylist(playlist, listOf(m.path)) }
                        }
                    },
                ) {
                    MediaRow(a, m, progress[m.key], if (selecting) m.path in chosen else null, formatsByPath[m.path].orEmpty(), { long(m) }, { menu = listOf(m) }, cover) { open(m) }
                }
            }
        }
    }
    menu?.let { MediaMenu(a, it, playlist, { menu = null }) { menu = null; a.nav.selecting = false } }
}

private fun songLine(m: Media) = listOf(time(m.duration), m.artist).filter { it.isNotEmpty() }.joinToString(" · ")

/** [selected] is null when nothing is being selected. With [cover] songs look like videos do. */
@Composable
fun MediaRow(a: MainActivity, m: Media, p: Progress?, selected: Boolean?, formats: List<String>, onLong: () -> Unit, onMore: () -> Unit, cover: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val current = a.app.hub.current?.path == m.path
    val ink = if (current) scheme.primary else scheme.onSurface
    val side = if (if (cover) a.app.prefs.listSort == 3 else a.app.prefs.sort == 2) bytes(m.size) else shortDate(m.date)
    val touch = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLong)
    @Composable fun End(modifier: Modifier = Modifier) = if (selected != null) Checkbox(selected, null, modifier.padding(end = 12.dp, top = 4.dp)) else Dots("More about ${m.name}", modifier, onMore)
    when {
        m.audio && !cover -> Row(touch.height(tall(64)).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(m.label, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = ink)
                Text(listOf(time(m.duration), m.artist).filter { it.isNotEmpty() }.joinToString(" · "), Modifier.padding(top = 1.dp), fontSize = 12.sp, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) { End(Modifier.height(30.dp)); Text(side, Modifier.padding(end = 16.dp), fontSize = 10.sp, lineHeight = 13.sp, color = scheme.onSurfaceVariant) }
        }
        a.app.prefs.layout == 2 -> Column(touch) {
            Row(Modifier.padding(start = 16.dp, top = 12.dp)) { Text(m.label, Modifier.weight(1f).padding(top = 4.dp), fontSize = 14.sp, lineHeight = 19.sp, color = ink); End(Modifier.height(30.dp)) }
            Row(Modifier.padding(start = 16.dp, end = 22.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!m.audio && isNew(m, p)) NewBadge(Modifier.padding(end = 4.dp))
                formats.forEach { FormatBadge(it, Modifier.padding(end = 4.dp)) }
                if (!m.audio && p != null && p.duration > 0) LinearProgressIndicator({ (p.position.toFloat() / p.duration).coerceIn(0f, 1f) }, Modifier.width(120.dp).height(3.dp).padding(end = 8.dp), trackColor = Color(0x4D979797), drawStopIndicator = {})
                Text(if (m.audio) songLine(m) else time(m.duration), Modifier.weight(1f).padding(end = 8.dp), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = scheme.onSurfaceVariant)
                Text(side, fontSize = 13.sp, color = scheme.onSurfaceVariant)
            }
            HorizontalDivider(thickness = 0.5.dp)
        }
        else -> Row(touch.padding(start = 16.dp, top = 10.dp, bottom = 10.dp).height(tall(77))) {
            Picture(m, p, Modifier.size(85.dp, 77.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Row(Modifier.weight(1f)) { Text(m.label, Modifier.weight(1f).padding(top = 1.dp), fontSize = 14.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = ink); End(Modifier.height(26.dp)) }
                Row(Modifier.padding(end = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!m.audio && isNew(m, p)) NewBadge(Modifier.padding(end = 4.dp))
                    formats.forEach { FormatBadge(it, Modifier.padding(end = 4.dp)) }
                    if (m.audio) Text(songLine(m), Modifier.weight(1f).padding(end = 8.dp), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = scheme.onSurfaceVariant) else Spacer(Modifier.weight(1f))
                    Text(side, fontSize = 13.sp, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun Picture(m: Media, p: Progress?, modifier: Modifier, play: Boolean = false) {
    val c = LocalContext.current
    val image by produceState(Thumbs.cached(m), m.key) { if (value == null) value = Thumbs.load(c, m, App.get(c).vault) }
    Box(modifier.clip(RoundedCornerShape(2.dp)).background(LocalContentColor.current.copy(alpha = 0.1f)), Alignment.Center) {
        val b = image
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(if (m.audio) Icons.Music else Icons.Clapper, null, Modifier.fillMaxSize(0.4f), LocalContentColor.current.copy(alpha = 0.3f))
        if (!m.audio && m.duration > 0) Tag(time(m.duration), Modifier.align(Alignment.BottomEnd).padding(end = 2.dp, bottom = 4.dp), play)
        if (!m.audio && p != null && p.duration > 0) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x66979797))) { Box(Modifier.fillMaxWidth((p.position.toFloat() / p.duration).coerceIn(0f, 1f)).fillMaxHeight().background(MaterialTheme.colorScheme.primary)) }
    }
}

@Composable
private fun LockAsk(a: MainActivity, items: List<Media>, onDone: () -> Unit, onClose: () -> Unit) =
    if (!a.app.vault.hasPin) Ask("Private folder", "Set a PIN first. You also get a recovery code in case you forget it.", "Set PIN", { onDone(); a.nav.go(Screen.Private) }, onClose)
    else Ask("Move to Private Folder", "${if (items.size == 1) "This video" else "${items.size} videos"} will be encrypted and only open in your private folder.", "Lock", { a.app.vaultMove(items, true); onDone() }, onClose)

/** Everything that can be done with one or several files. */
@Composable
fun MediaMenu(a: MainActivity, items: List<Media>, playlist: Long?, onClose: () -> Unit, onDone: () -> Unit) {
    val app = a.app
    var page by remember { mutableStateOf("") }
    val one = items.singleOrNull()
    val needWrite = { then: String -> if (a.canWrite) page = then else { onClose(); a.askAllFiles() } }
    when (page) {
        "playlist" -> PlaylistPicker(app, items, onDone)
        "rename" -> AskText("Rename", one!!.title, "OK", onNo = onClose) { n -> app.run { app.files.rename(one, n) }; onDone() }
        "trash" -> Ask("Delete", "Move ${if (one != null) one.name else "${items.size} files"} to Trash? You can restore it for ${FileOps.KEEP_DAYS} days.", "Delete", { app.trash(items); onDone() }, onClose)
        "lock" -> LockAsk(a, items, onDone, onClose)
        "info" -> Box2("Properties", onClose, null, "Close") {
            (if (one != null) listOf(
                "File" to one.name, "Location" to place(one.folder), "Size" to bytes(one.size), "Date" to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(one.date)),
                "Format" to one.name.substringAfterLast('.', "").uppercase(), "Resolution" to if (one.height > 0) "${one.width} × ${one.height}" else "", "Length" to time(one.duration), "Artist" to one.artist, "Album" to if (one.audio) one.album else "",
            ) else listOf("Files" to "${items.size}", "Size" to bytes(items.sumOf { it.size }), "Length" to time(items.sumOf { it.duration }))).filter { it.second.isNotEmpty() }.forEach { (k, v) -> Property(k, v) }
        }
        else -> Sheet(one?.name ?: "${items.size} selected", onClose) {
            if (items.none { it.audio }) Line("Move to Private Folder", icon = Icons.FolderLock) { needWrite("lock") }
            if (items.any { it.audio }) { Line("Play next", icon = Icons.Order) { app.hub.addToQueue(items, true); onDone() }; Line("Add to queue", icon = Icons.Playlist) { app.hub.addToQueue(items, false); onDone() } }
            Line("Add to playlist", icon = Icons.PlusBox) { page = "playlist" }
            if (items.none { it.audio }) {
                val all by app.library.videos.collectAsState()
                val movie = remember(items, all) { items.all { app.movies.isMovie(it, all.orEmpty()) } }
                Line(if (movie) "Remove from Movies" else "Add to Movies", icon = Icons.Film) { app.movies.mark(items, !movie); app.toast(if (movie) "Removed from Movies. The file stays on your phone." else "Added to Movies"); onDone() }
            }
            if (playlist != null) Line(if (playlist == Db.FAVORITES) "Remove from favorites" else "Remove from playlist", icon = Icons.Close) { app.db.removeFromPlaylist(playlist, items.map { it.path }); onDone() }
            Line("Delete", icon = Icons.Trash) { needWrite("trash") }
            Line("Share", icon = Icons.Share) { a.share(items); onDone() }
            if (one != null) Line("Rename", icon = Icons.Pencil) { needWrite("rename") }
            Line("Properties", icon = Icons.Info) { page = "info" }
        }
    }
}

@Composable
fun Property(k: String, v: String) = Row(Modifier.padding(horizontal = 22.dp, vertical = 6.dp)) { Text(k, Modifier.width(86.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp); Text(v, fontSize = 14.sp) }

@Composable
private fun PlaylistPicker(app: App, items: List<Media>, onDone: () -> Unit) {
    val version by app.db.version.collectAsState()
    val lists = remember(version) { app.db.playlists() }
    var create by remember { mutableStateOf(false) }
    val add = { id: Long -> app.db.addToPlaylist(id, items.map { it.path }); app.toast("Added to playlist"); onDone() }
    if (create) AskText("New playlist", "", "Create", onNo = { create = false }) { n -> val id = app.db.createPlaylist(n); if (id > 0) add(id) else app.toast("You already have a playlist with this name.") }
    else Sheet("Add to playlist", onDone) {
        Line("New playlist", icon = Icons.Add) { create = true }
        lists.forEach { l -> Line(l.name, "${l.count} items", if (l.id == Db.FAVORITES) Icons.Heart else Icons.Queue) { add(l.id) } }
    }
}

// Playlists

@Composable
private fun PlaylistHome(a: MainActivity) {
    val db = a.app.db
    val version by db.version.collectAsState()
    val lists = remember(version) { db.playlists() }
    var create by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<Playlist?>(null) }
    var rename by remember { mutableStateOf<Playlist?>(null) }
    Column {
        Bar("Playlist", null)
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${lists.size} ${if (lists.size == 1) "Playlist" else "Playlists"}", Modifier.weight(1f), fontSize = 14.sp)
            Btn(Icons.Add, "New playlist", size = 26) { create = true }
        }
        Pull(Modifier.weight(1f), a.app.library::reload) { LazyColumn(Modifier.fillMaxSize()) {
            items(lists, { it.id }) { l ->
                val fav = l.id == Db.FAVORITES
                Row(Modifier.fillMaxWidth().combinedClickable(onClick = { a.nav.go(Screen.PlaylistView(l.id, l.name)) }, onLongClick = { menu = l }).padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(43.dp).clip(RoundedCornerShape(3.dp)).background(LocalContentColor.current.copy(alpha = 0.1f)), Alignment.Center) { Icon(if (fav) Icons.Heart else Icons.Playlist, null, Modifier.size(22.dp), if (fav) MaterialTheme.colorScheme.primary else LocalContentColor.current.copy(alpha = 0.5f)) }
                    Column(Modifier.weight(1f).padding(start = 13.dp)) { Text(l.name, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis); Text("${l.count} ${if (l.count == 1) "item" else "items"}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Dots("More about ${l.name}") { menu = l }
                }
            }
        } }
    }
    if (create) AskText("New playlist", "", "OK", onNo = { create = false }) { if (db.createPlaylist(it) < 0) a.app.toast("You already have a playlist with this name."); create = false }
    rename?.let { l -> AskText("Rename", l.name, "OK", onNo = { rename = null }) { if (!db.renamePlaylist(l.id, it)) a.app.toast("You already have a playlist with this name."); rename = null } }
    menu?.let { l ->
        Sheet(l.name, { menu = null }) {
            Line("Play", icon = Icons.Play) {
                menu = null
                val s = playlistItems(a.app, l.id)
                val first = s.firstOrNull() ?: run { a.app.toast("This playlist is empty."); return@Line }
                val same = s.filter { it.audio == first.audio }
                if (same[0].audio) a.playMusic(same, 0) else a.playVideo(same, 0)
            }
            if (l.id != Db.FAVORITES) { Line("Rename", icon = Icons.Pencil) { rename = l; menu = null }; Line("Delete", "The files themselves are kept", Icons.Trash) { db.deletePlaylist(l.id); menu = null } }
        }
    }
}

private fun playlistItems(app: App, id: Long): List<Media> {
    val byPath = (app.library.videos.value.orEmpty() + app.library.music.value.orEmpty()).associateBy { it.path }
    return app.db.playlistPaths(id).mapNotNull(byPath::get)
}

private val LIST_ORDERS = listOf("Oldest first" to "Newest first", "A first" to "Z first", "Oldest first" to "Newest first", "Smallest first" to "Largest first", "Shortest first" to "Longest first")

@Composable
private fun ListSortDialog(p: app.myplayer.data.Prefs, close: () -> Unit) {
    var by by remember { mutableIntStateOf(p.listSort) }
    var down by remember { mutableStateOf(p.listDesc) }
    Box2("Sort by", close, "OK", onYes = { p.listSort = by; p.listDesc = down; close() }) {
        Choices(listOf("Date added", "Name", "File date", "Size", "Length"), by) { by = it; down = it != 1 }
        Spacer(Modifier.height(18.dp))
        val (up, low) = LIST_ORDERS[by]
        if (by == 1) Choices(listOf(up, low), if (down) 1 else 0) { down = it == 1 } else Choices(listOf(low, up), if (down) 0 else 1) { down = it == 0 }
    }
}

/** Items come in the order they were added. */
fun arranged(items: List<Media>, by: Int, down: Boolean): List<Media> {
    val sorted = when (by) { 1 -> items.sortedWith { x, y -> Library.natural(x.label, y.label) }; 2 -> items.sortedBy { it.date }; 3 -> items.sortedBy { it.size }; 4 -> items.sortedBy { it.duration }; else -> items }
    return if (down) sorted.asReversed() else sorted
}

/** Favorites and playlists hold videos and songs side by side, so both look the same here. */
@Composable
private fun PlaylistScreen(a: MainActivity, s: Screen.PlaylistView) {
    val p = a.app.prefs
    val version by a.app.db.version.collectAsState()
    val videos by a.app.library.videos.collectAsState()
    val music by a.app.library.music.collectAsState()
    val items = remember(version, videos, music) { playlistItems(a.app, s.id) }
    var kind by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) } // 0 all, 1 videos, 2 music
    var words by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var sorting by remember { mutableStateOf(false) }
    val songs = items.count { it.audio }
    val mixed = songs in 1 until items.size
    val shown = remember(items, kind, words, p.listSort, p.listDesc) {
        val w = words.orEmpty().lowercase().split(' ').filter { it.isNotEmpty() }
        arranged(items.filter { m -> (!mixed || kind == 0 || m.audio == (kind == 2)) && w.all { x -> x in "${m.name} ${m.artist} ${m.album}".lowercase() } }, p.listSort, p.listDesc)
    }
    fun play(audio: Boolean, shuffle: Boolean = false) { val l = shown.filter { it.audio == audio }.let { if (shuffle) it.shuffled() else it }; if (l.isNotEmpty()) { if (audio) a.playMusic(l, 0) else a.playVideo(l, 0) } }
    androidx.activity.compose.BackHandler(words != null && !a.nav.selecting) { words = null }
    Column {
        if (!a.nav.selecting) Bar(s.name, a.nav::back) {
            if (items.isNotEmpty()) {
                Btn(Icons.Search, "Search this list", size = 24) { words = if (words == null) "" else null }
                StyleBtn(a, 24)
                MoreMenu(listOf(Triple("Select", Icons.Select) { a.nav.selecting = true }, Triple("Sort by", Icons.UpDown) { sorting = true }, Triple("Refresh", Icons.Refresh) { a.app.library.refresh() }))
            }
        }
        if (items.isNotEmpty() && !a.nav.selecting) {
            words?.let { Entry(it, "Search ${s.name}", Modifier.padding(16.dp, 8.dp), type = androidx.compose.ui.text.input.KeyboardType.Text, end = { if (it.isNotEmpty()) Btn(Icons.Close, "Clear", size = 18) { words = "" } }) { t -> words = t } }
            if (mixed) Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), Arrangement.spacedBy(8.dp)) { listOf("All ${items.size}", "Videos ${items.size - songs}", "Music $songs").forEachIndexed { i, n -> Pill(n, kind == i) { kind = i } } }
        }
        Pull(Modifier.weight(1f), a.app.library::reload) {
            if (items.isEmpty()) Empty(if (s.id == Db.FAVORITES) "No favorites yet. Tap the heart while something plays, or choose Add to playlist from its menu." else "This playlist is empty. Add videos or songs from their menu.", pull = true)
            else if (shown.isEmpty()) Empty("Nothing here matches.", pull = true)
            else MediaList(a, shown, s.id, cover = true) {
                val both = shown.any { it.audio } && shown.any { !it.audio }
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    @Composable fun Do(icon: ImageVector, name: String, act: () -> Unit) = Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = act).padding(8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, Modifier.size(20.dp), MaterialTheme.colorScheme.primary); Text(name, Modifier.padding(start = 6.dp), fontSize = 15.sp, maxLines = 1) }
                    if (both) { Do(Icons.Play, "Videos") { play(false) }; Do(Icons.Play, "Music") { play(true) } }
                    else { Do(Icons.Play, "Play") { play(shown[0].audio) }; Do(Icons.Shuffle, "Shuffle") { play(shown[0].audio, true) } }
                    Spacer(Modifier.weight(1f))
                    Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Sort by") { sorting = true }.padding(8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) { Text(listOf("Date added", "Name", "File date", "Size", "Length")[p.listSort], fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant); Icon(Icons.UpDown, null, Modifier.padding(start = 4.dp).size(16.dp), MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
        MiniPlayer(a)
    }
    if (sorting) ListSortDialog(p) { sorting = false }
}

// Music

fun groupName(m: Media, kind: Int) = if (kind == 0) m.album.ifEmpty { "Unknown album" } else m.artist.ifEmpty { "Unknown artist" }

@Composable
private fun MusicHome(a: MainActivity) {
    val app = a.app
    val all by app.library.music.collectAsState()
    val version by app.db.version.collectAsState()
    val list = remember(all, version) { val h = app.db.hidden(); all?.let { l -> if (h.isEmpty()) l else l.filter { it.folder !in h } } }
    var sorting by remember { mutableStateOf(false) }
    val state = rememberPagerState { 4 }
    val scope = rememberCoroutineScope()
    Column {
        if (!a.nav.selecting) Bar("Music", null) {
            Btn(Icons.Search, "Search") { a.nav.go(Screen.Search) }
            MoreMenu(listOf(Triple("Select", Icons.Select) { scope.launch { state.scrollToPage(0) }; a.nav.selecting = true }, Triple("Sort by", Icons.UpDown) { sorting = true }, Triple("Refresh", Icons.Refresh) { app.library.refresh() }, Triple("Equalizer", Icons.Equalizer) { a.nav.go(Screen.EqualizerView) }, Triple("Settings", Icons.Settings) { a.nav.go(Screen.Settings) }))
        }
        Tabs(listOf("SONGS", "FOLDERS", "ALBUMS", "ARTISTS"), state.currentPage) { scope.launch { state.animateScrollToPage(it) } }
        if (list == null) SkeletonList(12, 48.dp, 48.dp, roundThumb = true)
        else HorizontalPager(state, Modifier.weight(1f), userScrollEnabled = !a.nav.selecting) { page -> Pull(Modifier.fillMaxSize(), app.library::reload) {
            when (page) {
                0 -> if (list.isEmpty()) Empty("No music. Short sounds are hidden in Settings.", pull = true) else {
                    val s = remember(list, app.prefs.sort, app.prefs.sortDesc) { app.library.sorted(list) }
                    MediaList(a, s) {
                        Row(Modifier.fillMaxWidth().clickable { a.playMusic(s, 0) }.padding(16.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) { Icon(Icons.Play, null, Modifier.size(15.dp), MaterialTheme.colorScheme.background) }
                            Text("Play", Modifier.padding(start = 7.dp), fontSize = 16.sp); Text("${s.size}", Modifier.padding(start = 8.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                1 -> FolderList(a, list, true)
                else -> {
                    val groups = remember(list, page) { list.groupBy { groupName(it, page - 2) }.toList().sortedBy { it.first.lowercase() } }
                    LazyColumn(Modifier.fillMaxSize()) { items(groups, { it.first }) { (n, s) ->
                        Row(Modifier.fillMaxWidth().clickable { a.nav.go(Screen.MusicGroup(page - 2, n)) }.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Picture(s[0], null, Modifier.size(43.dp))
                            Column(Modifier.padding(start = 13.dp)) { Text(n, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis); Text("${s.size} ${if (s.size == 1) "song" else "songs"}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    } }
                }
            }
        } }
    }
    if (sorting) SortDialog(app) { sorting = false }
}

/** Shown while something plays, on every list screen. */
@Composable
fun MiniPlayer(a: MainActivity) {
    val hub = a.app.hub
    val m = hub.current ?: return
    if (hub.floating) return
    val loadingLive = (hub.buffering || hub.reconnecting) && hub.error == null && (m.live || hub.duration <= 0)
    val subText = when {
        hub.reconnecting -> "Low signal · Reconnecting (${hub.reconnectAttempt}/${hub.reconnectMax})…"
        hub.error != null -> if (hub.tv != null) "Unreachable on ${hub.tv!!.name} · Tap retry" else "Unavailable · Tap retry"
        hub.tv != null && !hub.tvLinked -> "Reconnecting to ${hub.tv!!.name}…"
        hub.tv != null && hub.buffering -> "Loading on ${hub.tv!!.name}…"
        hub.tv != null && hub.signalWeak -> "Playing on ${hub.tv!!.name} · Weak signal"
        hub.tv != null && !hub.wantsPlay -> "Paused on ${hub.tv!!.name}"
        hub.tv != null -> "Playing on ${hub.tv!!.name}"
        m.live && hub.buffering -> "Loading…"
        m.live && !hub.wantsPlay -> "Live · Paused"
        m.live -> "Live"
        else -> listOf("${time(hub.position)}/${time(hub.duration)}", m.artist).filter { it.isNotEmpty() }.joinToString(" · ")
    }
    val subColor = when {
        hub.error != null -> Color(0xFFFF8A80)
        hub.reconnecting || hub.signalWeak -> Color(0xFFFFB300)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainer).clickable {
        if (m.audio) a.nav.go(Screen.NowPlaying)
        else a.startActivity(android.content.Intent(a, app.myplayer.PlayerActivity::class.java).setAction("return"))
    }) {
        if (loadingLive) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), trackColor = Color(0x4D979797))
        } else {
            LinearProgressIndicator({ if (hub.duration > 0) (hub.position.toFloat() / hub.duration).coerceIn(0f, 1f) else 0f }, Modifier.fillMaxWidth().height(2.dp), trackColor = Color(0x4D979797), drawStopIndicator = {})
        }
        Row(Modifier.padding(start = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (m.live) ChannelLogo(a.app.channels.find(m.uri.toString())?.logo.orEmpty(), m.name, Modifier.size(52.dp, 36.dp))
            else Picture(m, null, Modifier.size(40.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(if (m.uri.scheme == "vault") "Private video" else m.label, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subText, fontSize = 12.sp, color = subColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (hub.error != null || hub.reconnecting) {
                Btn(Icons.Refresh, "Retry", tint = MaterialTheme.colorScheme.primary) { hub.retryNow() }
            } else {
                Btn(if (hub.wantsPlay && !hub.ended) Icons.Pause else Icons.Play, if (hub.wantsPlay) "Pause" else "Play", size = 28) { hub.toggle() }
            }
            if (hub.queue.size > 1) Btn(Icons.Next, "Next") { hub.next() }
            Btn(Icons.Close, "Stop", size = 20) { if (hub.tv != null) hub.stopMedia() else hub.stop() }
        }
    }
}

@Composable
private fun NowPlayingScreen(a: MainActivity) {
    val hub = a.app.hub
    val m = hub.current
    if (m == null) { LaunchedEffect(Unit) { a.nav.back() }; return }
    var sheet by remember { mutableStateOf("") }
    var drag by remember { mutableStateOf<Float?>(null) }
    var words by rememberSaveable { mutableStateOf(false) }
    var small by rememberSaveable { mutableStateOf(false) } // only the lyrics, with the buttons put away
    BackHandler(words && small) { small = false }
    // How far the buttons are pulled out of view: 0 is all there, 1 is gone. They follow the finger.
    val away = remember { androidx.compose.animation.core.Animatable(if (words && small) 1f else 0f) }
    val gone by remember { androidx.compose.runtime.derivedStateOf { away.value >= 1f } }
    var covered by remember { mutableIntStateOf(0) }
    val free by androidx.compose.animation.core.animateDpAsState(with(androidx.compose.ui.platform.LocalDensity.current) { covered.toDp() }.coerceAtMost(300.dp), label = "free")
    val tallness = remember { floatArrayOf(900f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(words, small) { away.animateTo(if (words && small) 1f else 0f) }
    val hasLyrics by produceState(false, m.key, words, a.app.lyricsVersion) { value = words && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { a.app.lyrics.saved(m) != null } }
    val db = a.app.db
    val version by db.version.collectAsState()
    val fav = remember(version, m.path) { m.path.isNotEmpty() && db.isFavorite(m.path) }
    val art by produceState(Thumbs.cached(m), m.key) { if (value == null) value = Thumbs.load(a, m, a.app.vault) }
    Box(Modifier.fillMaxSize().background(Color(0xFF2B2B2D))) {
        // The cover, blurred and darkened. Before Android 12 there is no blur, so it is only enlarged from a tiny copy.
        art?.let { b -> Image(remember(b) { android.graphics.Bitmap.createScaledBitmap(b, 12, 12, true).asImageBitmap() }, null, Modifier.fillMaxSize().blur(24.dp), contentScale = ContentScale.Crop, alpha = 0.55f) }
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(Modifier.fillMaxSize().background(Color(0x66202020)).background(Color.Black.copy(alpha = if (words) a.app.prefs.lyrDim else 0f)), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Btn(Icons.Back, "Back", onClick = a.nav::back); Spacer(Modifier.weight(1f))
                    if (words && hasLyrics) LyricsMenu(a.app, m, { covered = it }) { sheet = "lyrics" }
                    Pill("Lyrics", words) { words = !words }
                    Btn(Icons.Equalizer, "Equalizer") { a.nav.go(Screen.EqualizerView) }
                }
                if (words) LyricsView(a.app, m, Modifier.weight(1f).padding(top = free), { small = it }) { sheet = "lyrics" }
                else Box(Modifier.weight(1f).clickable(null, null) { words = true }, Alignment.Center) { Box(Modifier.size(190.dp).background(Color(0x33FFFFFF), CircleShape).padding(5.dp).clip(CircleShape)) { Picture(m, null, Modifier.fillMaxSize()) } }
                Column(Modifier.draggable(rememberDraggableState { d -> scope.launch { away.snapTo((away.value + d / tallness[0]).coerceIn(0f, 1f)) } }, Orientation.Vertical, enabled = words, onDragStopped = { v ->
                    val hide = if (v > 900) true else if (v < -900) false else away.value > if (small) 0.75f else 0.25f
                    if (hide == small) away.animateTo(if (hide) 1f else 0f) else small = hide
                })) {
                // What stays when the buttons are put away: the song, play and a button to bring them back.
                AnimatedVisibility(words && small, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    Row(Modifier.fillMaxWidth().padding(16.dp, 6.dp, 16.dp, 14.dp).clip(RoundedCornerShape(28.dp)).background(Color(0x24FFFFFF)).clickable { small = false }.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(m.label, Modifier.weight(1f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Btn(if (hub.wantsPlay && !hub.ended) Icons.Pause else Icons.Play, if (hub.wantsPlay && !hub.ended) "Pause" else "Play", size = 26) { hub.toggle() }
                        Box(Modifier.padding(start = 6.dp).size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).clickable { small = false }, Alignment.Center) { Icon(Icons.Up, "Show player buttons", Modifier.size(24.dp), Color.White) }
                    }
                }
                if (!gone) Column(Modifier.clipToBounds().layout { it, c ->
                    val box = it.measure(c.copy(minHeight = 0)); tallness[0] = box.height.coerceAtLeast(1).toFloat()
                    layout(box.width, (box.height * (1f - away.value)).toInt()) { box.place(0, 0) }
                }.graphicsLayer { alpha = 1f - away.value }, horizontalAlignment = Alignment.CenterHorizontally) {
                // The line that says this can be pulled down.
                if (words) Box(Modifier.padding(bottom = 6.dp).size(96.dp, 28.dp).clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = "Hide player buttons") { small = true }.semantics { contentDescription = "Hide player buttons" }, Alignment.Center) { Box(Modifier.size(40.dp, 4.dp).background(Color(0x80FFFFFF), CircleShape)) }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Btn(Icons.Alarm, "Timer", tint = if (hub.sleepAt > 0 || hub.sleepAfterThis) MaterialTheme.colorScheme.primary else Color.White) { sheet = "sleep" }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(m.label, fontSize = 16.sp, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                        if (m.artist.isNotEmpty()) Text(m.artist, Modifier.padding(top = 6.dp), fontSize = 13.sp, maxLines = 1, color = Color(0xB3FFFFFF))
                    }
                    Btn(if (fav) Icons.Heart else Icons.HeartLine, "Favorite", tint = if (fav) MaterialTheme.colorScheme.primary else Color.White) { if (fav) db.removeFromPlaylist(Db.FAVORITES, listOf(m.path)) else db.addToPlaylist(Db.FAVORITES, listOf(m.path)) }
                }
                hub.error?.let { Text(it, Modifier.padding(16.dp), color = Color(0xFFFF8A80)) }
                val length = hub.duration.coerceAtLeast(1).toFloat()
                Row(Modifier.padding(start = 28.dp, end = 28.dp, top = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(time((drag ?: hub.position.toFloat()).toLong()), fontSize = 12.sp)
                    Seek(drag ?: hub.position.toFloat(), 0f..length, Modifier.weight(1f).padding(horizontal = 10.dp), onDone = { drag?.let { hub.seekTo(it.toLong()) }; drag = null }) { drag = it }
                    Text(time(hub.duration), fontSize = 12.sp)
                }
                Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Btn(repeatIcon(a.app.prefs.repeat), app.myplayer.player.Repeat.names[a.app.prefs.repeat], size = 26) { a.app.prefs.repeat = (a.app.prefs.repeat + 1) % 5; a.app.toast(app.myplayer.player.Repeat.names[a.app.prefs.repeat]) }
                    Btn(Icons.Previous, "Previous", size = 32) { hub.previous() }
                    PlayCircle(hub.wantsPlay && !hub.ended, 56) { hub.toggle() }
                    Btn(Icons.Next, "Next", size = 32) { hub.next() }
                    Btn(Icons.Playlist, "Playing queue", size = 26) { sheet = "queue" }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 26.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    SkipBtn(-a.app.prefs.seekSeconds) { hub.seekBy(-a.app.prefs.seekSeconds * 1000L) }
                    Box(
                        Modifier
                            .sizeIn(minWidth = 56.dp, minHeight = 40.dp)
                            .clip(CircleShape)
                            .clickable(onClickLabel = "Playback speed") { sheet = "speed" }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                speedText(hub.speed),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (hub.speed != 1f) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.88f),
                            )
                            Text(
                                "SPEED",
                                fontSize = 8.sp,
                                letterSpacing = 0.8.sp,
                                color = if (hub.speed != 1f) MaterialTheme.colorScheme.primary.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.45f),
                            )
                        }
                    }
                    SkipBtn(a.app.prefs.seekSeconds) { hub.seekBy(a.app.prefs.seekSeconds * 1000L) }
                }
                } }
            }
        }
    }
    when (sheet) {
        "queue" -> Sheet("Playing queue (${hub.queue.size})", { sheet = "" }, scroll = false, handle = true) { QueueOrder(a.app); QueueList(hub, Modifier.heightIn(max = 460.dp)) }
        "lyrics" -> LyricsSearch(a.app, m) { sheet = "" }
        "speed" -> Sheet("Speed", { sheet = "" }) { SpeedPanel(hub) }
        "sleep" -> Sheet("Timer", { sheet = "" }) { SleepPanel(hub) { sheet = "" } }
    }
}

// Search and history

@Composable
private fun SearchScreen(a: MainActivity) {
    var text by rememberSaveable { mutableStateOf("") }
    val videos by a.app.library.videos.collectAsState()
    val music by a.app.library.music.collectAsState()
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { if (text.isEmpty()) runCatching { focus.requestFocus() } }
    val words = text.lowercase().split(' ').filter { it.isNotEmpty() }
    val found = remember(text, videos, music) { if (words.isEmpty()) emptyList() else (videos.orEmpty() + music.orEmpty()).filter { m -> val s = "${m.name} ${m.artist} ${m.album}".lowercase(); words.all { it in s } } }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Btn(Icons.Back, "Back", onClick = a.nav::back)
            SearchField(text, "Search videos and music", Modifier.weight(1f).focusRequester(focus)) { text = it }
        }
        Box(Modifier.weight(1f)) { if (words.isNotEmpty() && found.isEmpty()) Empty("Nothing matches \"$text\".") else MediaList(a, found) }
        MiniPlayer(a)
    }
}


@Composable
private fun HistoryScreen(a: MainActivity) {
    val app = a.app
    val version by app.db.version.collectAsState()
    val items = remember(version) { app.db.history().filter { !it.uri.startsWith("vault") } }
    var clear by remember { mutableStateOf(false) }
    Column {
        Bar("History", a.nav::back) { if (items.isNotEmpty()) Btn(Icons.Trash, "Clear history") { clear = true } }
        if (items.isEmpty()) Empty("Videos you play will show up here.") else LazyColumn(Modifier.weight(1f)) {
            items(items, { it.key }) { p ->
                val m = remember(p.uri) { if (p.uri.startsWith("file://")) app.library.find(p.uri.removePrefix("file://")) else null }
                val media = m ?: app.channels.find(p.uri)?.media() ?: Media(android.net.Uri.parse(p.uri), p.uri.removePrefix("file://").takeIf { p.uri.startsWith("file://") } ?: "", p.title, 0, p.duration, p.time, p.audio, customKey = p.key, live = p.duration <= 0 && (p.uri.startsWith("http://") || p.uri.startsWith("https://")))
                SwipeLeftToRemove(
                    itemKey = p.key,
                    label = "Remove",
                    onRemove = {
                        app.db.removeProgress(p.key)
                        app.toast("Removed from history", "Undo") { app.db.saveProgress(p) }
                    },
                ) {
                    Row(Modifier.fillMaxWidth().clickable { if (media.audio) a.playMusic(listOf(media), 0) else a.playVideo(listOf(media), 0) }.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Picture(media, p, Modifier.width(124.dp).aspectRatio(16f / 9))
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(p.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
                            Text(if (p.duration <= 0) "Live" else if (p.finished) "Finished" else "${time(p.position)} of ${time(p.duration)}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Btn(Icons.Close, "Remove ${p.title} from history") { app.db.removeProgress(p.key) }
                    }
                }
            }
        }
        MiniPlayer(a)
    }
    if (clear) Ask("Clear all history?", "Saved positions are removed too.", "Clear", { app.db.clearHistory(); clear = false }, { clear = false })
}

