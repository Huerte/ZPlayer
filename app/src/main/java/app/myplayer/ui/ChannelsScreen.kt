// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myplayer.MainActivity
import app.myplayer.data.Channel
import app.myplayer.data.Channels
import app.myplayer.data.Library
import app.myplayer.data.Logos
import app.myplayer.data.StreamList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** What people can sort by, with the number each has in the settings. */
private val ORDERS = listOf("Name, A to Z" to 0, "Name, Z to A" to 1, "Country" to 2, "Topic" to 3, "Shuffle" to 5)
private val OWN_ORDERS = listOf("Playlist sequence" to 4, "Group / Topic" to 3, "Name, A to Z" to 0, "Name, Z to A" to 1, "Country" to 2, "Shuffle" to 5)

/** The topics people look for first. The others follow from A to Z. */
private val TOPICS = listOf("News", "Movies", "Sports", "Kids", "Music", "Series", "Entertainment", "General")

/** Where the search results stand among the lists; the numbers before it are the tabs. */
private const val SEARCH = 4

/** The channels in order, cut into headed groups. [place] is the tab they belong to and [view] what they were picked and sorted by. */
private class Shown(val groups: List<Pair<String, List<Channel>>>, val place: Int = 0, val view: String = "") {
    val flat = groups.flatMap { it.second }
    /** Row number of every header, for the index at the side. */
    val starts = buildMap { var n = 0; groups.forEach { (h, l) -> put(h, n); n += l.size + 1 } }
    private val indexByUrl by lazy(LazyThreadSafetyMode.NONE) {
        buildMap(flat.size) { flat.forEachIndexed { idx, ch -> putIfAbsent(ch.url, idx) } }
    }
    fun indexOf(c: Channel): Int = indexByUrl[c.url]?.takeIf { flat.getOrNull(it)?.url == c.url } ?: flat.indexOf(c)
}

internal fun letter(s: String) = s.firstOrNull { it.isLetterOrDigit() }?.let { if (it.code > 127) java.text.Normalizer.normalize("$it", java.text.Normalizer.Form.NFD)[0] else it }?.uppercaseChar()?.let { if (it in 'A'..'Z') "$it" else "#" } ?: "#"

/** A to Z by the first real letter, so "&TV" and "+TV" sit under T. Names that start with a number or another alphabet come last. */
internal val NAMES = Comparator<String> { a, b ->
    val x = letter(a); val y = letter(b)
    when { x == y -> Library.natural(a.dropWhile { !it.isLetterOrDigit() }, b.dropWhile { !it.isLetterOrDigit() }); x == "#" -> 1; y == "#" -> -1; else -> x.compareTo(y) }
}

private fun arrange(list: List<Channel>, order: Int, seed: Int, home: String): Shown {
    val byName = Comparator<Channel> { a, b -> NAMES.compare(a.name, b.name) }
    return Shown(when (order) {
        1 -> list.sortedWith(byName.reversed()).groupBy { letter(it.name) }.toList()
        // The phone's own country comes first, unknown ones last.
        2 -> list.sortedWith(byName).groupBy { it.country }.toList().sortedWith(compareBy({ it.first != home }, { it.first.isEmpty() }, { it.first })).map { (k, v) -> k.ifEmpty { "Other countries" } to v }
        3 -> list.sortedWith(byName).groupBy { it.category }.toList().sortedWith(compareBy({ it.first == "Other" }, { it.first }))
        // Exact top-to-bottom sequence from the user's .m3u playlist.
        4 -> listOf("" to list)
        5 -> listOf("" to list.shuffled(kotlin.random.Random(seed)))
        else -> list.sortedWith(byName).groupBy { letter(it.name) }.toList()
    })
}

/** The country of the mobile network or the SIM card. A phone set to English often claims to be in the United States. */
private fun homeCountry(c: android.content.Context): String {
    val sim = c.getSystemService(android.telephony.TelephonyManager::class.java)
    val code = listOf(sim?.networkCountryIso, sim?.simCountryIso, Locale.getDefault().country).firstOrNull { !it.isNullOrBlank() }.orEmpty()
    return Locale("", code.uppercase()).getDisplayCountry(Locale.ENGLISH)
}

@Composable
fun ChannelsScreen(a: MainActivity) {
    val hub = a.app.hub
    var casting by remember { mutableStateOf(false) }
    if (casting) CastSheet(a, a.app) { casting = false }
    LaunchedEffect(hub.tv) { if (hub.tv != null) casting = false }
    LaunchedEffect(hub.message) { hub.message?.let { a.app.toast(it); hub.message = null } }
    LaunchedEffect(hub.error) { if (hub.tv != null) hub.error?.let { a.app.toast(it) } }
    val lib = a.app.channels
    val p = a.app.prefs
    val all by lib.all.collectAsState()
    val version by a.app.db.version.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) } // all, favorites, recent, own
    var topic by rememberSaveable { mutableStateOf("") }
    var country by rememberSaveable { mutableStateOf("") }
    var own by rememberSaveable { mutableStateOf("") } // one of the user's own lists, or all of them
    var ownTopic by rememberSaveable { mutableStateOf("") }
    var ownCountry by rememberSaveable { mutableStateOf("") }
    var ownText by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var searchAllScope by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf("") }
    var seed by rememberSaveable { mutableIntStateOf(1) }
    var dialog by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<StreamList?>(null) }
    var renameText by remember { mutableStateOf("") }
    var renameBack by remember { mutableStateOf("") }
    var manageList by remember { mutableStateOf<StreamList?>(null) }
    var deletingList by remember { mutableStateOf<StreamList?>(null) }
    var channelMenu by remember { mutableStateOf<Channel?>(null) }
    var guideChannel by remember { mutableStateOf<Channel?>(null) }
    var clearingRecent by remember { mutableStateOf(false) }
    var clearingFavorites by remember { mutableStateOf(false) }
    var pullingRefresh by remember { mutableStateOf(false) }
    var categorySheet by remember { mutableStateOf("") } // "", "all", "own", "playlists"
    val haptic = LocalHapticFeedback.current
    // Every tab and the search keep their own place, which also survives a visit to the player.
    val states = List(SEARCH + 1) { rememberLazyListState() }
    val views = rememberSaveable { Array(SEARCH + 1) { "" } }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { lib.load() }

    val favorites = lib.favorites
    val home = remember { homeCountry(a) }
    val watched = remember(version) {
        buildMap {
            for (h in a.app.db.history()) {
                if (h.uri.startsWith("http://") || h.uri.startsWith("https://")) putIfAbsent(h.uri, h.time)
            }
        }
    }
    val activeOwnName = remember(lib.lists, own) {
        lib.lists.singleOrNull()?.name ?: own.takeIf { it.isNotEmpty() } ?: "My channels"
    }
    val activeSort = if (tab == 3) p.ownStreamSort else p.streamSort
    // Searching from Favorites, Recent, or Mine scopes to that tab first, with a one-tap switch to All channels.
    val shown by produceState<Shown?>(
        null, all, tab, topic, country, own, ownTopic, ownCountry, ownText, searching, searchAllScope, text,
        p.streamSort, p.ownStreamSort, seed,
        if (tab == 2 || (searching && !searchAllScope && tab == 2)) watched else null,
        if (tab == 1 || (searching && !searchAllScope && tab == 1)) favorites else null,
    ) {
        val words = (if (searching) text else if (tab == 3) ownText else "").lowercase().split(' ').filter { it.isNotEmpty() }
        val place = if (searching) SEARCH else tab
        val view = when (place) {
            0 -> "${p.streamSort}|$topic|$country|$seed"
            1 -> "${p.streamSort}|$seed"
            2 -> "recent"
            3 -> "${p.ownStreamSort}|$own|$ownTopic|$ownCountry|$ownText|$seed"
            else -> "$text|$searchAllScope|$tab"
        }
        val scopedSearch = searching && !searchAllScope && tab != 0
        value = withContext(Dispatchers.Default) {
            fun matches(c: Channel) = words.isEmpty() || "${c.name} ${c.country} ${c.category} ${c.note} ${c.list}".lowercase().let { s -> words.all { it in s } }
            val list = all?.filter { c ->
                val inTab = when (tab) {
                    1 -> c.url in favorites
                    2 -> c.url in watched
                    3 -> c.list.isNotEmpty() && (own.isEmpty() || c.list == own)
                    else -> true
                }
                when {
                    searching -> (!scopedSearch || inTab) && matches(c)
                    tab == 0 -> (topic.isEmpty() || c.category == topic) && (country.isEmpty() || c.country == country)
                    tab == 1 -> inTab
                    tab == 2 -> inTab
                    else -> inTab && (ownTopic.isEmpty() || c.category == ownTopic) && (ownCountry.isEmpty() || c.country == ownCountry) && matches(c)
                }
            }?.distinctBy { it.url }
            when {
                tab == 2 && (!searching || scopedSearch) -> list?.let { l -> Shown(listOf("" to l.sortedByDescending { watched[it.url] })) }
                tab == 3 && (!searching || scopedSearch) -> list?.let { arrange(it, p.ownStreamSort, seed, home) }
                else -> list?.let { arrange(it, p.streamSort, seed, home) }
            }?.let { Shown(it.groups, place, view) }
        }
    }
    val state = states[shown?.place ?: tab]
    // Starts from the top when a filter or the order changed, and only then.
    DisposableEffect(shown) {
        shown?.let { s ->
            val list = states[s.place]
            // A channel that was just watched moves to the top of Recent, which should stay in view.
            if (views[s.place] != s.view || s.place == 2 && list.firstVisibleItemIndex == 0) list.requestScrollToItem(0)
            views[s.place] = s.view
        }
        onDispose { }
    }
    androidx.activity.compose.BackHandler(tab == 3 && ownText.isNotEmpty() && !searching) { ownText = ""; focusManager.clearFocus() }
    androidx.activity.compose.BackHandler(searching) { searching = false; text = "" }

    fun play(c: Channel, forceReload: Boolean = false) {
        // Otherwise the keyboard is back up when the player closes.
        focusManager.clearFocus()
        val alreadyActive = !forceReload && hub.current?.uri?.toString() == c.url && hub.error == null && (hub.playing || hub.buffering || hub.wantsPlay)
        if (alreadyActive) {
            // Tapping the already-playing channel opens the full player/remote screen instead of restarting the stream.
            a.startActivity(android.content.Intent(a, app.myplayer.PlayerActivity::class.java).setAction("return"))
            return
        }
        // The neighbours become the queue, so Next moves through the library in this order.
        val currentShown = shown ?: return
        val list = currentShown.flat
        val at = currentShown.indexOf(c)
        if (at < 0) return
        val from = (at - 100).coerceAtLeast(0)
        val near = list.subList(from, (at + 100).coerceAtMost(list.size)).map { it.media() }
        // On the TV, the list stays open here so it works like a remote.
        if (hub.tv != null) hub.play(near, at - from) else a.playVideo(near, at - from)
    }

    val filtered = topic.isNotEmpty() || country.isNotEmpty()
    val ownFiltered = ownTopic.isNotEmpty() || ownCountry.isNotEmpty()
    fun clear() { topic = ""; country = "" }
    fun clearOwnFilters() { ownTopic = ""; ownCountry = ""; ownText = "" }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val scopeLabel = when (tab) {
        1 -> "Favorites"
        2 -> "Recent"
        3 -> activeOwnName
        else -> "All channels"
    }

    Column(Modifier.fillMaxSize()) {
        if (searching) {
            Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainer)) {
                Row(Modifier.height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { if (text.isEmpty()) runCatching { focus.requestFocus() } }
                    Btn(Icons.Back, "Close search", Modifier.padding(start = 4.dp)) { searching = false; text = "" }
                    SearchField(
                        text,
                        if (!searchAllScope && tab != 0) "Search in $scopeLabel" else "Find a channel, group, or country",
                        Modifier.weight(1f).focusRequester(focus),
                    ) { text = it }
                }
                if (tab != 0) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Pill("In $scopeLabel", !searchAllScope) { searchAllScope = false }
                        Pill("All channels", searchAllScope) { searchAllScope = true }
                    }
                }
            }
        } else {
            Bar("Network Stream", a.nav::back) {
                Btn(Icons.Cast, "Cast", tint = if (hub.tv != null) MaterialTheme.colorScheme.primary else LocalContentColor.current) { casting = true }
                Btn(Icons.Search, "Search channels") { searchAllScope = tab == 0; searching = true }
                MoreMenu(listOf(
                    Triple("Open a link", Icons.Link) { dialog = "url" },
                    Triple("My channel lists", Icons.Playlist) { dialog = "lists" },
                    Triple("Refresh", Icons.Refresh) { lib.load(true) },
                ))
            }
            Tabs(listOf("ALL", "FAVORITES", "RECENT", "MINE"), tab) { if (tab == it) scope.launch { states[it].scrollToItem(0) } else { focusManager.clearFocus(); tab = it } }
            if (tab == 0) {
                val uniqueAll = remember(all) { all?.distinctBy { it.url }.orEmpty() }
                val inCountry = remember(uniqueAll, country) { if (country.isEmpty()) uniqueAll else uniqueAll.filter { it.country == country } }
                val counts = remember(inCountry) { inCountry.groupingBy { it.category }.eachCount() }
                val names = remember(counts, topic) {
                    val present = TOPICS.filter { it in counts } + counts.keys.filter { it !in TOPICS }.sortedWith(compareBy({ it == "Other" }, { it }))
                    if (topic.isNotEmpty() && topic !in counts) listOf(topic) + present else present
                }
                if (names.isNotEmpty()) {
                    // Pin at most 3 quick topics (plus any custom chosen topic) without noisy counts; full Bento grid is 1 tap away.
                    val quickTopics = remember(names, topic) {
                        val top = names.take(3)
                        if (topic.isNotEmpty() && topic !in top) listOf(topic) + top.take(2) else top
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Pill("Everything", topic.isEmpty()) { topic = "" }
                        // Ahead of the topics, or it would sit past the edge of the screen.
                        if (names.size > quickTopics.size) {
                            FilterChipBtn("Categories", active = false, icon = Icons.GridStyle) { categorySheet = "all" }
                        }
                        quickTopics.forEach { n -> Pill(n, topic == n) { topic = if (topic == n) "" else n } }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.clip(RoundedCornerShape(18.dp)).clickable { dialog = "country" }.padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val c = if (country.isEmpty()) LocalContentColor.current else MaterialTheme.colorScheme.primary
                        Icon(Icons.Globe, null, Modifier.size(17.dp), c)
                        Text(country.ifEmpty { "All countries" }, Modifier.padding(horizontal = 6.dp), color = c, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Down, null, Modifier.size(15.dp), c)
                    }
                    if (filtered) TextButton({ clear() }) { Text("Clear", fontSize = 13.5.sp) }
                    Spacer(Modifier.weight(1f))
                    if (all != null && shown != null && shown!!.flat.isNotEmpty()) {
                        Text(fmtCount(shown!!.flat.size), fontSize = 12.sp, color = quiet)
                    }
                    Btn(Icons.UpDown, "Sort", size = 20) { dialog = "order" }
                }
            } else if (tab == 3 && lib.lists.isNotEmpty()) {
                val activeList = lib.lists.singleOrNull() ?: lib.lists.find { it.name == own }
                val ownItems = remember(all, own) {
                    all.orEmpty().filter { it.list.isNotEmpty() && (own.isEmpty() || it.list == own) }.distinctBy { it.url }
                }
                val inOwnCountry = remember(ownItems, ownCountry) {
                    if (ownCountry.isEmpty()) ownItems else ownItems.filter { it.country == ownCountry }
                }
                val groupCounts = remember(inOwnCountry) { inOwnCountry.groupingBy { it.category }.eachCount() }
                val groupNames = remember(groupCounts, ownTopic) {
                    val ordered = inOwnCountry.map { it.category }.distinct()
                    val base = if (ordered.size > 1 || (ordered.size == 1 && ordered[0] != "Other")) ordered else emptyList()
                    if (ownTopic.isNotEmpty() && ownTopic !in base) listOf(ownTopic) + base else base
                }
                val hasOwnCountries = remember(ownItems) { ownItems.map { it.country }.filter { it.isNotEmpty() }.distinct().size > 1 }

                // Row 1: Clean playlist switcher (uses a searchable sheet when >3 lists so you never scroll endlessly).
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (lib.lists.size in 2..3) {
                            Pill("All lists", own.isEmpty()) { own = ""; clearOwnFilters() }
                            lib.lists.forEach { l ->
                                Pill(l.name, own == l.name, onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    manageList = l
                                }) { if (own != l.name) { own = l.name; clearOwnFilters() } }
                            }
                        } else if (lib.lists.size == 1) {
                            val only = lib.lists[0]
                            Pill(only.name, true, onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                manageList = only
                            }) { }
                        } else {
                            FilterChipBtn(
                                text = if (own.isEmpty()) "All lists (${lib.lists.size})" else own,
                                active = own.isNotEmpty(),
                                icon = Icons.Playlist,
                            ) { categorySheet = "playlists" }
                        }
                        Pill("+ Add", false) { dialog = "add" }
                    }
                    Btn(Icons.More, if (activeList != null) "Manage ${activeList.name}" else "Manage channel lists", size = 20) {
                        if (activeList != null) manageList = activeList else dialog = "lists"
                    }
                }
                // Row 2: the biggest groups one tap away, like the topics in ALL. The sheet has the rest.
                val someGroups = groupNames.size > 1 || ownTopic.isNotEmpty()
                val someCountries = hasOwnCountries || ownCountry.isNotEmpty()
                if (someGroups || someCountries) Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val quickGroups = remember(groupNames, groupCounts, ownTopic) {
                        val top = groupNames.sortedWith(compareBy({ it == "Other" }, { -(groupCounts[it] ?: 0) })).take(3)
                        if (ownTopic.isNotEmpty() && ownTopic !in top) listOf(ownTopic) + top.take(2) else top
                    }
                    Pill(if (someGroups) "All groups" else "All countries", !ownFiltered) { ownTopic = ""; ownCountry = "" }
                    if (someGroups) {
                        if (groupNames.size > quickGroups.size) FilterChipBtn("Groups (${groupNames.size})", active = false, icon = Icons.GridStyle) { categorySheet = "own" }
                        quickGroups.forEach { n -> Pill(n, ownTopic == n) { ownTopic = if (ownTopic == n) "" else n } }
                    }
                    if (someCountries) FilterChipBtn(ownCountry.ifEmpty { "Country" }, active = ownCountry.isNotEmpty(), icon = Icons.Globe) { dialog = "ownCountry" }
                }
                // Row 3: type to narrow the list down. This also works for playlists that come without groups.
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SearchField(
                        ownText,
                        "Filter ${ownTopic.ifEmpty { activeOwnName }}",
                        Modifier.weight(1f).clip(RoundedCornerShape(21.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 8.dp),
                    ) { ownText = it }
                    Text(fmtCount(shown?.takeIf { it.place == 3 }?.flat?.size ?: ownItems.size), fontSize = 12.sp, color = quiet, maxLines = 1)
                    Btn(Icons.UpDown, "Sort $activeOwnName", size = 20) { dialog = "ownOrder" }
                }
            } else if ((tab == 1 || tab == 2) && shown?.flat?.isNotEmpty() == true) {
                val count = shown!!.flat.size
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (tab == 1) "${fmtCount(count)} ${if (count == 1) "favorite" else "favorites"}" else "${fmtCount(count)} recent",
                        Modifier.weight(1f),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton({ if (tab == 1) clearingFavorites = true else clearingRecent = true }) {
                        Text(if (tab == 1) "Clear favorites" else "Clear recent", fontSize = 14.sp)
                    }
                }
            }
        }
        lib.problem?.let { Text(it, Modifier.fillMaxWidth().clickable { lib.problem = null }.padding(16.dp, 8.dp), color = Color(0xFFFF8A80), fontSize = 13.sp, textAlign = TextAlign.Center) }
        if (lib.loading && shown != null && !pullingRefresh) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        // Hide the background connecting spinner while CastSheet is open and already displaying its own connecting row.
        val showConnectingBanner = hub.connecting != null && !casting
        val showConnectedBanner = hub.tv != null && hub.current == null
        if (showConnectingBanner || showConnectedBanner) {
            Row(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)).clickable { casting = true }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (showConnectingBanner) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                    Text("Connecting to ${hub.connecting}…", Modifier.weight(1f), fontSize = 13.5.sp)
                    Text("Cancel", Modifier.clip(RoundedCornerShape(10.dp)).clickable { hub.cancelCast() }.padding(horizontal = 8.dp, vertical = 4.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                } else if (hub.tv != null) {
                    Icon(Icons.Cast, null, Modifier.size(18.dp), MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f)) {
                        Text("Connected to ${hub.tv!!.name}", fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                        Text("Tap any channel to play on TV", fontSize = 12.sp, color = quiet)
                    }
                    Text("TV controls", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        val now = shown
        Pull(Modifier.weight(1f).fillMaxWidth(), lib::reload, onBusyChange = { pullingRefresh = it }) {
            when {
                all == null || now == null -> SkeletonList(12, 72.dp, 46.dp)
                now.flat.isEmpty() -> when {
                    searching -> Empty(
                        if (!searchAllScope && tab != 0) "No channel matching \"$text\" in $scopeLabel." else "No channel called \"$text\".",
                        if (!searchAllScope && tab != 0) "Search all channels" else null,
                    ) { searchAllScope = true }
                    tab == 1 -> Empty("Tap the heart next to a channel to keep it here.", pull = true)
                    tab == 2 -> Empty("Channels you watch show up here.", pull = true)
                    tab == 3 && (ownFiltered || ownText.isNotBlank()) -> Empty("No channels in $activeOwnName match this filter.", "Clear filter", pull = true) { clearOwnFilters() }
                    tab == 3 -> Empty("Have channels from a TV provider or an .m3u file? Add them here.", "Add my channels", pull = true) { dialog = "add" }
                    else -> Empty("No channels here.", if (filtered) "Show all channels" else null, pull = true) { clear() }
                }
                else -> {
                    val canSwipeRemove = !searching && (tab == 1 || tab == 2)
                    val swipeLabel = if (tab == 1) "Unfavorite" else "Remove"
                    val seqLookup = remember(now.flat, tab, activeSort, searching) {
                        if (tab == 3 && activeSort == 4 && !searching) {
                            buildMap(now.flat.size) { now.flat.forEachIndexed { idx, ch -> put(ch.url, idx + 1) } }
                        } else emptyMap()
                    }
                    LazyColumn(Modifier.fillMaxSize(), state) {
                        now.groups.forEach { (head, list) ->
                            if (head.isNotEmpty()) stickyHeader(key = "head $head", contentType = 0) { Text(head, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(16.dp, 6.dp), color = MaterialTheme.colorScheme.primary, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                            items(list, { it.url }, { 1 }) { c ->
                                SwipeLeftToRemove(
                                    itemKey = "${tab}_${c.url}",
                                    enabled = canSwipeRemove,
                                    label = swipeLabel,
                                    onRemove = {
                                        if (tab == 1) {
                                            if (c.url in favorites) lib.toggleFavorite(c.url)
                                            a.app.toast("Removed ${c.name} from favorites", "Undo") {
                                                if (c.url !in lib.favorites) lib.toggleFavorite(c.url)
                                            }
                                        } else if (tab == 2) {
                                            val prevTime = watched[c.url] ?: System.currentTimeMillis()
                                            a.app.db.removeProgressByUri(c.url)
                                            a.app.toast("Removed ${c.name} from recent", "Undo") {
                                                a.app.db.saveProgress(app.myplayer.data.Progress(c.url, c.url, c.name, 0, 0, prevTime, false))
                                            }
                                        }
                                    },
                                ) {
                                    ChannelRow(
                                        c,
                                        c.url in favorites,
                                        a.app.hub.current?.uri?.toString() == c.url,
                                        seqNumber = seqLookup[c.url],
                                        onLike = { lib.toggleFavorite(c.url) },
                                        onLongClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            channelMenu = c
                                        },
                                    ) { play(c) }
                                }
                            }
                        }
                    }
                    if (!searching && activeSort < 2 && now.groups.size > 5) {
                        Index(now.groups.map { it.first }, Modifier.align(Alignment.CenterEnd)) { h ->
                            scope.launch { state.scrollToItem(now.starts[h] ?: 0) }
                        }
                    } else if (!searching && now.flat.size >= 40) {
                        FastScrubber(now, state, Modifier.align(Alignment.CenterEnd)) { rowIdx ->
                            scope.launch { state.scrollToItem(rowIdx) }
                        }
                    }
                }
            }
        }
        MiniPlayer(a)
    }

    if (categorySheet == "all") {
        val uniqueAll = remember(all) { all?.distinctBy { it.url }.orEmpty() }
        val inCountry = remember(uniqueAll, country) { if (country.isEmpty()) uniqueAll else uniqueAll.filter { it.country == country } }
        val counts = remember(inCountry) { inCountry.groupingBy { it.category }.eachCount() }
        val names = remember(counts) {
            TOPICS.filter { it in counts } + counts.keys.filter { it !in TOPICS }.sortedWith(compareBy({ it == "Other" }, { it }))
        }
        CategoryBentoSheet(
            title = "Categories",
            allLabel = "Everything",
            totalCount = inCountry.size,
            items = names.map { it to (counts[it] ?: 0) },
            chosen = topic,
            close = { categorySheet = "" },
        ) { picked -> topic = picked; categorySheet = "" }
    } else if (categorySheet == "own") {
        val ownItems = remember(all, own, ownCountry) {
            all.orEmpty().filter { it.list.isNotEmpty() && (own.isEmpty() || it.list == own) && (ownCountry.isEmpty() || it.country == ownCountry) }.distinctBy { it.url }
        }
        val counts = remember(ownItems) { ownItems.groupingBy { it.category }.eachCount() }
        val names = remember(ownItems) { ownItems.map { it.category }.distinct() }
        CategoryBentoSheet(
            title = "Groups in $activeOwnName",
            allLabel = "All groups",
            totalCount = ownItems.size,
            items = names.map { it to (counts[it] ?: 0) },
            chosen = ownTopic,
            close = { categorySheet = "" },
        ) { picked -> ownTopic = picked; categorySheet = "" }
    } else if (categorySheet == "playlists") {
        val ownCounts = remember(all) {
            all.orEmpty().filter { it.list.isNotEmpty() }.groupBy { it.list }.mapValues { (_, list) -> list.distinctBy { it.url }.size }
        }
        val ownTotal = remember(all) {
            all.orEmpty().filter { it.list.isNotEmpty() }.distinctBy { it.url }.size
        }
        CategoryBentoSheet(
            title = "My channel lists",
            allLabel = "All lists",
            totalCount = ownTotal,
            items = lib.lists.map { it.name to (ownCounts[it.name] ?: 0) },
            chosen = own,
            close = { categorySheet = "" },
        ) { picked ->
            if (own != picked) { own = picked; clearOwnFilters() }
            categorySheet = ""
        }
    }

    when (dialog) {
        "order" -> Box2("Sort by", { dialog = "" }, null) { Choices(ORDERS.map { it.first }, ORDERS.indexOfFirst { it.second == p.streamSort }.coerceAtLeast(0)) { p.streamSort = ORDERS[it].second; if (ORDERS[it].second == 5) seed++; dialog = "" } }
        "ownOrder" -> Box2("Sort $activeOwnName", { dialog = "" }, null) { Choices(OWN_ORDERS.map { it.first }, OWN_ORDERS.indexOfFirst { it.second == p.ownStreamSort }.coerceAtLeast(0)) { p.ownStreamSort = OWN_ORDERS[it].second; if (OWN_ORDERS[it].second == 5) seed++; dialog = "" } }
        "country" -> CountryDialog(remember(all, topic) { all.orEmpty().filter { it.country.isNotEmpty() && (topic.isEmpty() || it.category == topic) }.map { it.country }.toSet() }, country, { dialog = "" }) { country = it }
        "ownCountry" -> CountryDialog(remember(all, own, ownTopic) { all.orEmpty().filter { it.list.isNotEmpty() && (own.isEmpty() || it.list == own) && it.country.isNotEmpty() && (ownTopic.isEmpty() || it.category == ownTopic) }.map { it.country }.toSet() }, ownCountry, { dialog = "" }) { ownCountry = it }
        "url" -> LinkDialog(a) { dialog = "" }
        "add" -> AddDialog(a, { dialog = "" }) { tab = 3; clearOwnFilters(); own = if (lib.lists.size > 1) it else ""; dialog = "" }
        "lists" -> Box2("My channel lists", { dialog = "" }, "Add", "Close", onYes = { dialog = "add" }) {
            if (lib.lists.isEmpty()) Text("Channels you add from a TV provider are listed here.", Modifier.padding(22.dp, 6.dp), color = quiet)
            lib.lists.forEach { l ->
                val count = remember(all, l.name) { lib.countInList(l.name) }
                Line(l.name, sub = listSummary(l, count), icon = Icons.Playlist, end = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Btn(Icons.Pencil, "Rename ${l.name}", size = 20) { renaming = l; renameText = l.name; renameBack = "lists"; dialog = "rename" }
                        Btn(Icons.Trash, "Delete ${l.name}", size = 20) { deletingList = l }
                    }
                }, onLong = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    dialog = ""
                    manageList = l
                }) { val name = if (lib.lists.size > 1) l.name else ""; if (own != name) clearOwnFilters(); tab = 3; own = name; dialog = "" }
            }
        }
        "rename" -> {
            val target = renaming
            val clean = renameText.trim()
            val duplicate = target != null && lib.lists.any { it != target && it.name == clean }
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            Box2("Rename list", { dialog = renameBack }, "Save", enabled = target != null && clean.isNotEmpty() && clean != target.name && !duplicate, onYes = {
                if (target != null && lib.rename(target, clean)) {
                    if (own == target.name) own = clean
                    if (manageList == target) manageList = target.copy(name = clean)
                    dialog = renameBack
                }
            }) {
                Entry(renameText, "List name", Modifier.padding(horizontal = 22.dp, vertical = 6.dp).focusRequester(focus), "List name", type = KeyboardType.Text) { renameText = it }
                if (duplicate) Text("A list with that name already exists.", Modifier.padding(22.dp, 6.dp), color = Color(0xFFFF8A80), fontSize = 13.sp)
            }
        }
    }

    manageList?.let { l ->
        val count = remember(all, l.name) { lib.countInList(l.name) }
        val remote = l.url.startsWith("http://") || l.url.startsWith("https://")
        Sheet("${l.name} · ${listSummary(l, count)}", { manageList = null }) {
            Line("Rename", "Change the name shown in My channels", Icons.Pencil) {
                manageList = null
                renaming = l
                renameText = l.name
                renameBack = ""
                dialog = "rename"
            }
            if (remote) Line("Refresh", "Download the latest channels from this link", Icons.Refresh) {
                manageList = null
                lib.load(true)
            }
            Line("Delete", "Remove this list and its $count ${if (count == 1) "channel" else "channels"}", Icons.Trash) {
                manageList = null
                deletingList = l
            }
        }
    }

    deletingList?.let { l ->
        val count = remember(all, l.name) { lib.countInList(l.name) }
        Ask(
            "Delete \"${l.name}\"?",
            "This removes the list and its $count ${if (count == 1) "channel" else "channels"} from this phone.",
            "Delete",
            onYes = {
                if (own == l.name || lib.lists.size == 1) clearOwnFilters()
                if (own == l.name) own = ""
                lib.remove(l)
                if (lib.lists.size <= 1) own = ""
                deletingList = null
                a.app.toast("Deleted ${l.name}")
            },
            onNo = { deletingList = null },
        )
    }

    if (clearingRecent) Ask(
        "Clear recent channels?",
        "Your saved local video positions won't be affected.",
        "Clear",
        onYes = {
            a.app.db.clearStreamHistory()
            clearingRecent = false
            a.app.toast("Cleared recent channels")
        },
        onNo = { clearingRecent = false },
    )

    if (clearingFavorites) Ask(
        "Clear favorite channels?",
        "All favorite channels will be removed from favorites.",
        "Clear",
        onYes = {
            lib.clearFavorites()
            clearingFavorites = false
            a.app.toast("Cleared favorite channels")
        },
        onNo = { clearingFavorites = false },
    )

    channelMenu?.let { c ->
        val liked = c.url in favorites
        val inRecent = c.url in watched
        val isCurrent = hub.current?.uri?.toString() == c.url
        val ownerList = if (c.list.isNotEmpty()) lib.lists.find { it.name == c.list } else null
        Sheet(listOf(c.name, c.list.takeIf { it.isNotEmpty() }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "), { channelMenu = null }) {
            Line(
                if (isCurrent && hub.error == null) "Open player controls" else if (hub.tv != null) "Play on TV" else "Play",
                icon = Icons.Play,
            ) {
                channelMenu = null
                play(c)
            }
            Line("TV Guide / Schedule", icon = Icons.Clock) {
                channelMenu = null
                guideChannel = c
            }
            if (isCurrent) {
                Line("Reload stream", icon = Icons.Refresh) {
                    channelMenu = null
                    play(c, forceReload = true)
                }
            }
            Line(
                if (liked) "Remove from favorites" else "Add to favorites",
                icon = if (liked) Icons.Heart else Icons.HeartLine,
            ) {
                channelMenu = null
                lib.toggleFavorite(c.url)
                if (liked) a.app.toast("Removed ${c.name} from favorites", "Undo") { if (c.url !in lib.favorites) lib.toggleFavorite(c.url) }
            }
            Line("Copy stream link", icon = Icons.Link) {
                channelMenu = null
                a.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText(c.name, c.url))
                a.app.toast("Copied stream link")
            }
            if (inRecent) Line("Remove from recent", icon = Icons.Close) {
                val prevTime = watched[c.url] ?: System.currentTimeMillis()
                channelMenu = null
                a.app.db.removeProgressByUri(c.url)
                a.app.toast("Removed from recent", "Undo") {
                    a.app.db.saveProgress(app.myplayer.data.Progress(c.url, c.url, c.name, 0, 0, prevTime, false))
                }
            }
            if (ownerList != null) {
                Line("Manage list \"${ownerList.name}\"", "Rename, refresh, or remove list", Icons.Playlist) {
                    channelMenu = null
                    manageList = ownerList
                }
            }
        }
    }
    guideChannel?.let { c ->
        Sheet("${c.name} · TV Guide", { guideChannel = null }, scroll = false, handle = true) {
            EpgGuideBody(a.app, c)
        }
    }
}

private fun fmtCount(n: Int): String = String.format(Locale.US, "%,d", n)

@Composable
private fun FilterChipBtn(
    text: String,
    active: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val fg = if (active) primary else LocalContentColor.current
    val bg = if (active) primary.copy(alpha = 0.16f) else LocalContentColor.current.copy(alpha = 0.10f)
    Row(
        Modifier
            .height(tall(34))
            .clip(RoundedCornerShape(17.dp))
            .background(bg)
            .then(if (active) Modifier.border(1.dp, primary.copy(alpha = 0.45f), RoundedCornerShape(17.dp)) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, null, Modifier.size(15.dp), fg)
        Text(text, color = fg, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (active) FontWeight.Medium else FontWeight.Normal)
        Icon(Icons.Down, null, Modifier.size(14.dp), fg.copy(alpha = 0.8f))
    }
}

/** Searchable 2-column Bento grid bottom sheet for browsing dozens or hundreds of categories, M3U groups, or playlists cleanly. */
@Composable
private fun CategoryBentoSheet(
    title: String,
    allLabel: String,
    totalCount: Int,
    items: List<Pair<String, Int>>,
    chosen: String,
    close: () -> Unit,
    onPick: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(items, query) {
        val q = query.trim()
        if (q.isEmpty()) items else items.filter { it.first.contains(q, ignoreCase = true) }
    }
    Sheet(title, close, scroll = false, handle = true) {
        if (items.size > 6) {
            SearchField(
                query,
                "Filter ${title.lowercase()}…",
                Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 8.dp),
            ) { query = it }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (query.isBlank()) {
                item(span = { GridItemSpan(2) }) {
                    BentoCategoryCard(allLabel, totalCount, chosen.isEmpty()) { onPick("") }
                }
            }
            items(filtered, key = { it.first }) { (name, count) ->
                BentoCategoryCard(name, count, chosen == name) { onPick(if (chosen == name) "" else name) }
            }
            if (filtered.isEmpty()) {
                item(span = { GridItemSpan(2) }) {
                    Text(
                        "No match for \"$query\"",
                        Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 14.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun BentoCategoryCard(name: String, count: Int, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val bg = if (selected) scheme.primary.copy(alpha = 0.18f) else scheme.onSurface.copy(alpha = 0.07f)
    val borderMod = if (selected) Modifier.border(1.dp, scheme.primary, RoundedCornerShape(12.dp)) else Modifier
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .then(borderMod)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            name,
            Modifier.weight(1f).padding(end = 6.dp),
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) scheme.primary else scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            fmtCount(count),
            fontSize = 12.sp,
            color = if (selected) scheme.primary else scheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

private fun listSummary(l: StreamList, count: Int): String {
    val channels = "$count ${if (count == 1) "channel" else "channels"}"
    val source = when {
        l.url.startsWith("http://") || l.url.startsWith("https://") -> l.url.substringAfter("://").substringBefore('/').substringBefore(':')
        else -> "Local file"
    }
    return if (source.isNotEmpty()) "$channels · $source" else channels
}

@Composable
private fun ChannelRow(
    c: Channel,
    liked: Boolean,
    playing: Boolean,
    onLike: () -> Unit,
    onLongClick: () -> Unit,
    seqNumber: Int? = null,
    onClick: () -> Unit,
) = Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick).height(tall(64)).padding(start = 16.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically) {
    val scheme = MaterialTheme.colorScheme
    if (seqNumber != null) {
        Text(
            "$seqNumber",
            Modifier.widthIn(min = 26.dp).padding(end = 8.dp),
            fontSize = 12.sp,
            color = if (playing) scheme.primary else scheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
        )
    }
    ChannelLogo(c.logo, c.name, Modifier.size(72.dp, 46.dp))
    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        val hd = (Regex("""(\d{3,4})[pi]""").find(c.note)?.groupValues?.get(1)?.toInt() ?: 0) >= 720 && !Regex("""\b(SD|HD|FHD|UHD|4K)\b""").containsMatchIn(c.name)
        Text(c.name, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (playing) scheme.primary else Color.Unspecified)
        Text(listOf(if ("geo" in c.note.lowercase()) "May not work here" else "", c.country, c.category, if (hd) "HD" else "").filter { it.isNotEmpty() }.joinToString(" · "), Modifier.padding(top = 2.dp), fontSize = 12.sp, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Btn(if (liked) Icons.Heart else Icons.HeartLine, if (liked) "Remove ${c.name} from favorites" else "Add ${c.name} to favorites", tint = if (liked) scheme.primary else scheme.onSurfaceVariant, size = 22, onClick = onLike)
}

/** Logos come in every colour, so they sit on a mid grey that keeps black and white ones visible. */
@Composable
fun ChannelLogo(url: String, name: String, modifier: Modifier) {
    val c = LocalContext.current
    val image by produceState(Logos.cached(url), url) { if (value == null) value = Logos.load(c, url) }
    Box(modifier.clip(RoundedCornerShape(3.dp)).background(Color(0xFF6E7378)).padding(4.dp), Alignment.Center) {
        val b = image
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else Text(name.take(1).uppercase(), color = Color.White, fontSize = 18.sp)
    }
}

/** Letters down the side with a floating preview badge while dragging. */
@Composable
private fun Index(letters: List<String>, modifier: Modifier, jump: (String) -> Unit) {
    val go by rememberUpdatedState(jump)
    var activeLetter by remember { mutableStateOf<String?>(null) }
    Box(modifier.fillMaxHeight()) {
        activeLetter?.let { ch ->
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 28.dp)
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(ch, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }
        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(18.dp).pointerInput(letters) {
                awaitPointerEventScope {
                    while (true) {
                        val c = awaitPointerEvent().changes.first()
                        if (c.pressed) {
                            c.consume()
                            val idx = (c.position.y / size.height.coerceAtLeast(1) * letters.size).toInt().coerceIn(0, letters.lastIndex)
                            val picked = letters[idx]
                            if (activeLetter != picked) {
                                activeLetter = picked
                                go(picked)
                            }
                        } else if (activeLetter != null) {
                            activeLetter = null
                        }
                    }
                }
            },
            Arrangement.SpaceEvenly,
            Alignment.CenterHorizontally,
        ) {
            letters.forEach { l ->
                Text(
                    l,
                    fontSize = 10.sp,
                    lineHeight = 11.sp,
                    fontWeight = if (activeLetter == l) FontWeight.Bold else FontWeight.Normal,
                    color = if (activeLetter == l) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Right-edge fast-scroll thumb for non-alphabetical lists (Playlist sequence, Groups, Countries) with thousands of channels. */
@Composable
private fun FastScrubber(shown: Shown, listState: androidx.compose.foundation.lazy.LazyListState, modifier: Modifier, jumpToRow: (Int) -> Unit) {
    val go by rememberUpdatedState(jumpToRow)
    var draggingFrac by remember { mutableStateOf<Float?>(null) }
    var previewLabel by remember { mutableStateOf<String?>(null) }

    val rowMeta = remember(shown) {
        // Maps each LazyColumn item index to a concise preview label (Group header or "#N · Channel").
        val labels = ArrayList<String>(shown.flat.size + shown.groups.size)
        var chNum = 0
        for ((head, list) in shown.groups) {
            if (head.isNotEmpty()) labels += head
            for (ch in list) {
                chNum++
                labels += if (head.isNotEmpty()) "$head · ${ch.name}" else "#$chNum · ${ch.name}"
            }
        }
        labels
    }
    val totalRows = rowMeta.size.coerceAtLeast(1)
    val scrollFrac by remember(totalRows) {
        derivedStateOf {
            (listState.firstVisibleItemIndex.toFloat() / (totalRows - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
        }
    }
    val shownFrac = draggingFrac ?: scrollFrac

    BoxWithConstraints(modifier.fillMaxHeight().padding(vertical = 8.dp)) {
        val trackHeight = maxHeight
        val thumbHeight = 36.dp
        val travel = (trackHeight - thumbHeight).coerceAtLeast(0.dp)

        previewLabel?.let { label ->
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = (travel * shownFrac).coerceIn(0.dp, travel), end = 26.dp)
                    .widthIn(max = 220.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xEB1E2126))
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(18.dp)
                .pointerInput(totalRows) {
                    awaitPointerEventScope {
                        while (true) {
                            val c = awaitPointerEvent().changes.first()
                            if (c.pressed) {
                                c.consume()
                                val frac = (c.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val targetIdx = (frac * (totalRows - 1)).toInt().coerceIn(0, totalRows - 1)
                                draggingFrac = frac
                                previewLabel = rowMeta[targetIdx]
                                go(targetIdx)
                            } else if (draggingFrac != null) {
                                draggingFrac = null
                                previewLabel = null
                            }
                        }
                    }
                },
        ) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = travel * shownFrac, end = 3.dp)
                    .size(if (draggingFrac != null) 6.dp else 4.dp, thumbHeight)
                    .clip(RoundedCornerShape(3.dp))
                    .background(
                        if (draggingFrac != null) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    ),
            )
        }
    }
}

/** All countries with a search box, since the list is long. The phone's own country comes first. */
@Composable
private fun CountryDialog(all: Set<String>, chosen: String, close: () -> Unit, pick: (String) -> Unit) = Box2("Country", close, null) {
    var text by remember { mutableStateOf("") }
    val c = androidx.compose.ui.platform.LocalContext.current
    val home = remember { homeCountry(c) }
    val names = all.filter { it.contains(text.trim(), true) }.sortedWith(compareBy({ it != home }, { it }))
    Entry(text, "Type a country", Modifier.padding(horizontal = 22.dp, vertical = 4.dp), type = KeyboardType.Text) { text = it }
    LazyColumn(Modifier.heightIn(max = 380.dp).padding(horizontal = 6.dp)) {
        if (text.isBlank()) item { Line("All countries", selected = chosen.isEmpty()) { pick(""); close() } }
        items(names) { n -> Line(n, selected = n == chosen) { pick(n); close() } }
    }
}

@Composable
private fun Field(value: String, label: String, secret: Boolean = false, type: KeyboardType = KeyboardType.Uri, hint: String = "", allowPaste: Boolean = !secret && type == KeyboardType.Uri, onChange: (String) -> Unit) {
    val context = LocalContext.current
    Entry(
        value,
        hint,
        Modifier.padding(horizontal = 22.dp, vertical = 6.dp),
        label,
        secret,
        type,
        end = {
            if (allowPaste && value.isEmpty()) {
                Text(
                    "Paste",
                    Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                        val clip = context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
                        val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                        if (pasted.isNotEmpty()) onChange(pasted)
                    }.padding(horizontal = 8.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            } else if (value.isNotEmpty() && !secret) {
                Btn(Icons.Close, "Clear", size = 18) { onChange("") }
            }
        },
        onChange = onChange,
    )
}

@Composable
private fun LinkDialog(a: MainActivity, close: () -> Unit) {
    val lib = a.app.channels
    var url by remember { mutableStateOf("") }
    fun go(u: String) { val full = Channels.normalizeUrl(u); lib.rememberLink(full); close(); a.playLink(full) }
    Box2("Open a link", close, "Play", enabled = url.isNotBlank(), onYes = { go(url) }) {
        Field(url, "Single video or live stream (.m3u8, .ts, .mp4)", hint = "Paste it here") { url = it }
        if (lib.links.size > 1) Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), Arrangement.End) {
            TextButton({ lib.clearLinks() }) { Text("Clear saved links", fontSize = 13.sp) }
        }
        lib.links.forEach { l -> Line(l, icon = Icons.History, end = { Btn(Icons.Close, "Remove", size = 18) { lib.forgetLink(l) } }) { go(l) } }
    }
}

/** A provider hands out a playlist link, a local .m3u file, or a server with a login. */
@Composable
private fun AddDialog(a: MainActivity, close: () -> Unit, done: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var mode by remember { mutableIntStateOf(0) } // 0 link, 1 login, 2 file
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var fileLabel by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val ready = !busy && when (mode) {
        1 -> url.isNotBlank() && user.isNotBlank() && pass.isNotBlank()
        else -> url.isNotBlank()
    }
    Box2("Add my channels", close, "Add", enabled = ready, onYes = {
        busy = true; problem = null
        scope.launch {
            val target = when (mode) {
                1 -> Channels.login(url, user, pass)
                2 -> url
                else -> Channels.normalizeUrl(url)
            }
            val n = name.trim().ifEmpty { Channels.displayName(target) }
            problem = a.app.channels.add(n, target)
            busy = false
            if (problem == null) {
                a.app.toast("Added ${a.app.channels.countInList(n)} channels to $n")
                done(n)
            }
        }
    }) {
        Row(Modifier.padding(22.dp, 6.dp), Arrangement.spacedBy(8.dp)) {
            Pill("Link", mode == 0) { mode = 0; problem = null }
            Pill("Login", mode == 1) { mode = 1; problem = null }
            Pill("File", mode == 2) { mode = 2; problem = null }
        }
        when (mode) {
            2 -> {
                Line(if (fileLabel.isNotEmpty()) fileLabel else "Choose an .m3u or .m3u8 file", icon = Icons.Playlist, end = { Text("Browse", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp) }) {
                    a.choosePlaylist { uri, pickedName ->
                        url = uri.toString()
                        fileLabel = pickedName ?: Channels.displayName(url)
                        if (name.isBlank()) name = fileLabel.substringBeforeLast('.')
                        problem = null
                    }
                }
            }
            1 -> {
                Field(url, "Server address", hint = "http://example.com:8080") { url = it; problem = null }
                Field(user, "Username") { user = it; problem = null }
                Field(pass, "Password", secret = true) { pass = it; problem = null }
            }
            else -> Field(url, "Playlist link (.m3u)", hint = "Paste it here") { url = it; problem = null }
        }
        Field(name, "Name (you can leave this empty)", type = KeyboardType.Text) { name = it }
        if (busy) {
            Column(Modifier.fillMaxWidth().padding(22.dp, 10.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp))
                Text(if (mode == 2) "Reading playlist file…" else "Downloading playlist…", Modifier.padding(top = 6.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        problem?.let { err ->
            Text(err, Modifier.padding(22.dp, 10.dp), color = Color(0xFFFF8A80), fontSize = 14.sp, textAlign = TextAlign.Start)
            if (mode == 0 && (Channels.looksLikeSingleStream(url) || "single stream" in err.lowercase())) {
                TextButton({ val full = Channels.normalizeUrl(url); a.app.channels.rememberLink(full); close(); a.playLink(full) }, Modifier.padding(horizontal = 14.dp)) {
                    Text("Open as single stream instead")
                }
            }
        }
        Text("Saved only on this phone.", Modifier.padding(22.dp, 10.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
