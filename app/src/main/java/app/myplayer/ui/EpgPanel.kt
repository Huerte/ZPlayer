// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myplayer.App
import app.myplayer.data.Channel
import app.myplayer.data.EpgParser
import kotlinx.coroutines.delay

/** Reusable TV Guide schedule body used inside both the live Player drawer and the Channels long-press sheet. */
@Composable
fun EpgGuideBody(
    app: App,
    channel: Channel?,
    modifier: Modifier = Modifier,
) {
    val epg = app.epg
    val p = app.prefs
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var editingUrl by remember { mutableStateOf(false) }
    var urlDraft by remember(p.epgUrl) { mutableStateOf(p.epgUrl) }

    LaunchedEffect(Unit) {
        epg.ensureLoaded(force = false)
        while (true) {
            delay(30_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val useGmt = p.epgUseGmt
    val localZone = remember { EpgParser.zoneLabel(useGmt = false) }
    val activeZone = if (useGmt) "GMT" else localZone
    val programs = remember(epg.version, channel?.tvgId, nowMs) {
        epg.programsFor(channel, nowMs)
    }

    Column(modifier.fillMaxWidth()) {
        // Timezone toggle + refresh + custom XMLTV URL trigger
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Pill(localZone, !useGmt, side = 11) { p.epgUseGmt = false }
                Pill("GMT", useGmt, side = 11) { p.epgUseGmt = true }
            }
            Text(
                if (editingUrl) "Done" else "Guide link",
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { editingUrl = !editingUrl }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                fontSize = 12.5.sp,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false,
            )
            Btn(Icons.Refresh, "Refresh guide", size = 20) {
                epg.ensureLoaded(force = true)
            }
        }

        if (editingUrl) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(
                    "Paste an XMLTV guide link (.xml or .xml.gz). Playlists with x-tvg-url load automatically.",
                    fontSize = 12.sp,
                    color = Color(0x99FFFFFF),
                )
                Spacer(Modifier.height(6.dp))
                Entry(
                    urlDraft,
                    "https://example.com/guide.xml.gz",
                    Modifier.fillMaxWidth(),
                    type = KeyboardType.Uri,
                ) { urlDraft = it }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (p.epgUrl.isNotBlank()) {
                        TextButton({
                            p.epgUrl = ""
                            urlDraft = ""
                            editingUrl = false
                        }) { Text("Clear") }
                    }
                    TextButton({
                        p.epgUrl = urlDraft.trim()
                        editingUrl = false
                        epg.ensureLoaded(force = true)
                    }) { Text("Save & load") }
                }
            }
        }

        if (epg.loading) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).height(2.dp))
        }

        epg.error?.let { err ->
            Text(
                err,
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x26FF4757))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                fontSize = 12.5.sp,
                color = Color(0xFFFF8A80),
            )
        }

        when {
            !epg.hasSources() && programs.isEmpty() && !epg.loading -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "No TV guide link found for this playlist yet.",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Tap Guide link above to add an XMLTV (.xml or .xml.gz) schedule URL.",
                        fontSize = 12.5.sp,
                        color = Color(0x99FFFFFF),
                    )
                }
            }
            programs.isEmpty() && !epg.loading -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "No schedule available for this channel.",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    if (channel != null && channel.tvgId.isBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "This channel entry has no tvg-id in the playlist to match against the guide.",
                            fontSize = 12.5.sp,
                            color = Color(0x99FFFFFF),
                        )
                    }
                }
            }
            else -> {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 380.dp)
                        .padding(bottom = 8.dp),
                ) {
                    items(programs, key = { "${it.channelId}_${it.startMs}_${it.endMs}" }) { item ->
                        val liveNow = item.isLiveAt(nowMs)
                        val range = EpgParser.formatTimeRange(item.startMs, item.endMs, useGmt)
                        val day = EpgParser.dayLabel(item.startMs, nowMs, useGmt)
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 5.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (liveNow) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                    else Color(0x14FFFFFF)
                                )
                                .then(
                                    if (liveNow) Modifier.border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                    else Modifier
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (liveNow) {
                                    Text(
                                        "NOW",
                                        Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
                                            .padding(horizontal = 5.dp, vertical = 1.dp),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                Text(
                                    "$range $activeZone · $day",
                                    Modifier.weight(1f),
                                    fontSize = 11.5.sp,
                                    color = if (liveNow) Color.White else Color(0xB3FFFFFF),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (liveNow) {
                                    Text(
                                        "${item.remainingMinutesAt(nowMs)}m left",
                                        fontSize = 11.sp,
                                        color = Color(0xCCFFFFFF),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                item.title,
                                fontSize = 14.5.sp,
                                fontWeight = if (liveNow) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (item.desc.isNotBlank()) {
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    item.desc,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = Color(0x99FFFFFF),
                                    maxLines = if (liveNow) 3 else 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (liveNow) {
                                Spacer(Modifier.height(7.dp))
                                LinearProgressIndicator(
                                    progress = { item.progressAt(nowMs) },
                                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                                    trackColor = Color(0x33FFFFFF),
                                    drawStopIndicator = {},
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

