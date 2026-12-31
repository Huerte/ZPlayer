// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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

/** The topics people look for first. The others follow from A to Z. */
private val TOPICS = listOf("News", "Movies", "Sports", "Kids", "Music", "Series", "Entertainment", "General")

/** The channels in order, cut into headed groups. */
private class Shown(val groups: List<Pair<String, List<Channel>>>) {
    val flat = groups.flatMap { it.second }
    /** Row number of every header, for the index at the side. */
    val starts = buildMap { var n = 0; groups.forEach { (h, l) -> put(h, n); n += l.size + 1 } }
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
    var searching by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf("") }
    var seed by rememberSaveable { mutableIntStateOf(1) }
    var dialog by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<StreamList?>(null) }
    var renameText by remember { mutableStateOf("") }
    var renameBack by remember { mutableStateOf("") }
    var manageList by remember { mutableStateOf<StreamList?>(null) }
    var deletingList by remember { mutableStateOf<StreamList?>(null) }
    var channelMenu by remember { mutableStateOf<Channel?>(null) }
    var clearingRecent by remember { mutableStateOf(false) }
    var clearingFavorites by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val state = rememberLazyListState()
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
    // Searching always looks through everything, whatever was chosen before.
    val shown by produceState<Shown?>(null, all, tab, topic, country, own, searching, text, p.streamSort, watched, seed, if (tab == 1) favorites else null) {
        val words = if (searching) text.lowercase().split(' ').filter { it.isNotEmpty() } else emptyList()
        value = withContext(Dispatchers.Default) {
            val list = all?.filter { c -> when {
                searching -> words.isEmpty() || "${c.name} ${c.country} ${c.category}".lowercase().let { s -> words.all { it in s } }
                tab == 0 -> (topic.isEmpty() || c.category == topic) && (country.isEmpty() || c.country == country)
                tab == 1 -> c.url in favorites
                tab == 2 -> c.url in watched
                else -> c.list.isNotEmpty() && (own.isEmpty() || c.list == own)
            } }?.distinctBy { it.url }
            if (tab == 2 && !searching) list?.let { l -> Shown(listOf("" to l.sortedByDescending { watched[it.url] })) } else list?.let { arrange(it, p.streamSort, seed, home) }
        }
    }
    LaunchedEffect(p.streamSort, topic, country, own, tab, seed) { state.scrollToItem(0) }
    androidx.activity.compose.BackHandler(searching) { searching = false; text = "" }

    fun play(c: Channel) {
        // The neighbours become the queue, so Next moves through the library in this order.
        val list = shown?.flat ?: return
        val at = list.indexOf(c)
        val from = (at - 100).coerceAtLeast(0)
        val near = list.subList(from, (at + 100).coerceAtMost(list.size)).map { it.media() }
        // On the TV, the list stays open here so it works like a remote.
        if (hub.tv != null) hub.play(near, at - from) else a.playVideo(near, at - from)
    }

    val filtered = topic.isNotEmpty() || country.isNotEmpty()
    fun clear() { topic = ""; country = "" }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant

    Column(Modifier.fillMaxSize()) {
        if (searching) Row(Modifier.background(MaterialTheme.colorScheme.surfaceContainer).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            Btn(Icons.Back, "Close search", Modifier.padding(start = 4.dp)) { searching = false; text = "" }
            SearchField(text, "Find a channel or country", Modifier.weight(1f).focusRequester(focus)) { text = it }
        } else {
            Bar("Network Stream", a.nav::back) {
                Btn(Icons.Cast, "Cast", tint = if (hub.tv != null) MaterialTheme.colorScheme.primary else LocalContentColor.current) { casting = true }
                Btn(Icons.Search, "Search channels") { searching = true }
                MoreMenu(listOf(
                    Triple("Open a link", Icons.Link) { dialog = "url" },
                    Triple("My channel lists", Icons.Playlist) { dialog = "lists" },
                    Triple("Refresh", Icons.Refresh) { lib.load(true) },
                ))
            }
            Tabs(listOf("ALL", "FAVORITES", "RECENT", "MINE"), tab) { tab = it }
            if (tab == 0) {
                val uniqueAll = remember(all) { all?.distinctBy { it.url }.orEmpty() }
                val inCountry = remember(uniqueAll, country) { if (country.isEmpty()) uniqueAll else uniqueAll.filter { it.country == country } }
                val counts = remember(inCountry) { inCountry.groupingBy { it.category }.eachCount() }
                val names = remember(counts, topic) {
                    val present = TOPICS.filter { it in counts } + counts.keys.filter { it !in TOPICS }.sortedWith(compareBy({ it == "Other" }, { it }))
                    if (topic.isNotEmpty() && topic !in counts) listOf(topic) + present else present
                }
                if (names.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp), Arrangement.spacedBy(8.dp)) {
                    CountPill("Everything", inCountry.size, topic.isEmpty()) { topic = "" }
                    names.forEach { n -> CountPill(n, counts[n] ?: 0, topic == n) { topic = if (topic == n) "" else n } }
                }
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Row(Modifier.clip(RoundedCornerShape(18.dp)).clickable { dialog = "country" }.padding(8.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        val c = if (country.isEmpty()) LocalContentColor.current else MaterialTheme.colorScheme.primary
                        Icon(Icons.Globe, null, Modifier.size(18.dp), c)
                        Text(country.ifEmpty { "All countries" }, Modifier.weight(1f, false).padding(horizontal = 8.dp), color = c, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Down, null, Modifier.size(16.dp), c)
                    } }
                    if (filtered) TextButton({ clear() }) { Text("Clear", fontSize = 14.sp) }
                    Btn(Icons.UpDown, "Sort", size = 22) { dialog = "order" }
                }
                if (all != null && shown != null && shown!!.flat.isNotEmpty()) {
                    val count = shown!!.flat.size
                    Text(
                        "${fmtCount(count)} ${if (count == 1) "channel" else "channels"}",
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                        fontSize = 12.sp,
                        color = quiet,
                    )
                }
            } else if (tab == 3 && lib.lists.isNotEmpty()) {
                val activeList = lib.lists.singleOrNull() ?: lib.lists.find { it.name == own }
                val ownCounts = remember(all) {
                    all.orEmpty().filter { it.list.isNotEmpty() }.groupBy { it.list }.mapValues { (_, list) -> list.distinctBy { it.url }.size }
                }
                val ownTotal = remember(all) {
                    all.orEmpty().filter { it.list.isNotEmpty() }.distinctBy { it.url }.size
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), Arrangement.spacedBy(8.dp)) {
                        if (lib.lists.size > 1) CountPill("Everything", ownTotal, own.isEmpty()) { own = "" }
                        lib.lists.forEach { l ->
                            CountPill(l.name, ownCounts[l.name] ?: 0, own == l.name || lib.lists.size == 1, onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                manageList = l
                            }) { own = l.name }
                        }
                        Pill("+ Add", false) { dialog = "add" }
                    }
                    Btn(Icons.More, if (activeList != null) "Manage ${activeList.name}" else "Manage channel lists", size = 20) {
                        if (activeList != null) manageList = activeList else dialog = "lists"
                    }
                }
                if (all != null && shown != null && shown!!.flat.isNotEmpty()) {
                    val count = shown!!.flat.size
                    Text(
                        "${fmtCount(count)} ${if (count == 1) "channel" else "channels"}",
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                        fontSize = 12.sp,
                        color = quiet,
                    )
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
        if (lib.loading && shown != null) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        val now = shown
        Pull(Modifier.weight(1f).fillMaxWidth(), lib::reload) {
            when {
                all == null || now == null -> SkeletonList(12, 72.dp, 46.dp)
                now.flat.isEmpty() -> when {
                    searching -> Empty("No channel called \"$text\".")
                    tab == 1 -> Empty("Tap the heart next to a channel to keep it here.", pull = true)
                    tab == 2 -> Empty("Channels you watch show up here.", pull = true)
                    tab == 3 -> Empty("Have channels from a TV provider or an .m3u file? Add them here.", "Add my channels", pull = true) { dialog = "add" }
                    else -> Empty("No channels here.", if (filtered) "Show all channels" else null, pull = true) { clear() }
                }
                else -> {
                    LazyColumn(Modifier.fillMaxSize(), state) {
                        now.groups.forEach { (head, list) ->
                            if (head.isNotEmpty()) stickyHeader(key = "head $head", contentType = 0) { Text(head, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(16.dp, 6.dp), color = MaterialTheme.colorScheme.primary, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
                            items(list, { it.url }, { 1 }) { c -> ChannelRow(c, c.url in favorites, a.app.hub.current?.uri?.toString() == c.url, { lib.toggleFavorite(c.url) }, onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                channelMenu = c
                            }) { play(c) } }
                        }
                    }
                    if (p.streamSort < 2 && now.groups.size > 5) Index(now.groups.map { it.first }, Modifier.align(Alignment.CenterEnd)) { h -> scope.launch { state.scrollToItem(now.starts[h] ?: 0) } }
                }
            }
        }
        MiniPlayer(a)
    }

    when (dialog) {
        "order" -> Box2("Sort by", { dialog = "" }, null) { Choices(ORDERS.map { it.first }, ORDERS.indexOfFirst { it.second == p.streamSort }.coerceAtLeast(0)) { p.streamSort = ORDERS[it].second; if (it == ORDERS.lastIndex) seed++; dialog = "" } }
        "country" -> CountryDialog(remember(all, topic) { all.orEmpty().filter { it.country.isNotEmpty() && (topic.isEmpty() || it.category == topic) }.map { it.country }.toSet() }, country, { dialog = "" }) { country = it }
        "url" -> LinkDialog(a) { dialog = "" }
        "add" -> AddDialog(a, { dialog = "" }) { tab = 3; own = if (lib.lists.size > 1) it else ""; dialog = "" }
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
                }) { tab = 3; own = if (lib.lists.size > 1) l.name else ""; dialog = "" }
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
        val ownerList = if (c.list.isNotEmpty()) lib.lists.find { it.name == c.list } else null
        Sheet(listOf(c.name, c.list.takeIf { it.isNotEmpty() }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "), { channelMenu = null }) {
            Line(if (hub.tv != null) "Play on TV" else "Play", icon = Icons.Play) {
                channelMenu = null
                play(c)
            }
            Line(
                if (liked) "Remove from favorites" else "Add to favorites",
                icon = if (liked) Icons.Heart else Icons.HeartLine,
            ) {
                channelMenu = null
                lib.toggleFavorite(c.url)
            }
            if (inRecent) Line("Remove from recent", icon = Icons.Close) {
                channelMenu = null
                a.app.db.removeProgressByUri(c.url)
                a.app.toast("Removed from recent")
            }
            if (ownerList != null) {
                Line("Rename \"${ownerList.name}\"", icon = Icons.Pencil) {
                    channelMenu = null
                    renaming = ownerList
                    renameText = ownerList.name
                    renameBack = ""
                    dialog = "rename"
                }
                Line("Delete \"${ownerList.name}\"", "Remove the entire list", Icons.Trash) {
                    channelMenu = null
                    deletingList = ownerList
                }
            }
        }
    }
}

private fun fmtCount(n: Int): String = String.format(Locale.US, "%,d", n)

@Composable
private fun CountPill(
    text: String,
    count: Int,
    on: Boolean,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) = Row(
    modifier
        .height(tall(36))
        .clip(RoundedCornerShape(18.dp))
        .background(if (on) MaterialTheme.colorScheme.primary else LocalContentColor.current.copy(alpha = 0.14f))
        .combinedClickable(onClick = onClick, onLongClick = onLongClick)
        .padding(horizontal = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp),
) {
    Text(text, color = if (on) Color.White else LocalContentColor.current, fontSize = 14.sp, maxLines = 1, softWrap = false)
    Text(
        fmtCount(count),
        color = if (on) Color.White.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 12.sp,
        maxLines = 1,
        softWrap = false,
    )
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
private fun ChannelRow(c: Channel, liked: Boolean, playing: Boolean, onLike: () -> Unit, onLongClick: () -> Unit, onClick: () -> Unit) = Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick).height(tall(64)).padding(start = 16.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically) {
    val scheme = MaterialTheme.colorScheme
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

/** Letters down the side. Dragging over them jumps through the list. */
@Composable
private fun Index(letters: List<String>, modifier: Modifier, jump: (String) -> Unit) {
    val go by rememberUpdatedState(jump)
    Column(modifier.fillMaxHeight().width(18.dp).pointerInput(letters) {
        awaitPointerEventScope { while (true) {
            val c = awaitPointerEvent().changes.first()
            if (c.pressed) { c.consume(); letters.getOrNull((c.position.y / size.height * letters.size).toInt())?.let { go(it) } }
        } }
    }, Arrangement.SpaceEvenly, Alignment.CenterHorizontally) { letters.forEach { Text(it, fontSize = 10.sp, lineHeight = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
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
private fun Field(value: String, label: String, secret: Boolean = false, type: KeyboardType = KeyboardType.Uri, hint: String = "", onChange: (String) -> Unit) = Entry(value, hint, Modifier.padding(horizontal = 22.dp, vertical = 6.dp), label, secret, type, onChange = onChange)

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
    Box2("Add my channels", close, if (busy) "Loading…" else "Add", enabled = ready, onYes = {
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
