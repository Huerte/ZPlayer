// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.cast

import app.myplayer.data.SubLine
import java.util.Locale

/** What the TV should play. The addresses depend on the phone's own address, which can change when Wi-Fi reconnects. */
class TvItem(val id: Int, val mime: String, val title: String, val live: Boolean, val url: (host: String) -> String, val subtitleUrl: (host: String, slot: Int) -> String, val posterUrl: ((host: String) -> String)? = null)

/** How subtitles look. Colours are ARGB. */
data class TvStyle(val scale: Float, val color: Int, val backAlpha: Float, val outline: Boolean, val shadow: Boolean, val bold: Boolean, val position: Float = 0.04f) {
    /** How high one line of text is on the TV, in percent of the picture. */
    val lineHeight get() = 5.5f * scale.coerceAtLeast(0.5f)
    /** Where the top of a one-line subtitle goes, in percent from the top, or -1 for the TV's usual place. Even numbers only, so moving it back and forth meets the same places again. */
    val linePct: Int get() = if (position <= 0.05f) -1 else (Math.round((100 - position * 100 - lineHeight) / 2) * 2).coerceIn(4, 92)
}
class TvSubs(val lines: List<SubLine>, val delayMs: Long, val style: TvStyle)

enum class TvPhase { LOADING, PLAYING, PAUSED, ENDED, FAILED }

/** Called from any thread. */
interface TvEvents {
    /** Ready for commands. [resumed] is true after a short break when the TV still has the video; otherwise it needs loading. */
    fun connected(resumed: Boolean)
    fun state(phase: TvPhase, positionMs: Long, durationMs: Long)
    fun volume(level: Float)
    fun muted(on: Boolean) = Unit
    /** The connection dropped and is being repaired. */
    fun interrupted()
    /** Over: the TV closed the player, or it can't be reached any more. */
    fun lost(reason: String)
}

interface Tv {
    val name: String
    fun start(events: TvEvents)
    fun load(item: TvItem, atMs: Long, play: Boolean, subs: TvSubs?)
    fun play()
    fun pause()
    fun seek(ms: Long, play: Boolean)
    fun rate(r: Float)
    /** Changes the subtitles of the running video without loading it again. */
    fun subtitles(s: TvSubs?)
    fun volume(level: Float)
    fun mute(on: Boolean)
    /** Stops the video but stays connected. */
    fun halt()
    fun close()
}

/** WebVTT with the delay and vertical percentage position applied. */
fun vtt(s: TvSubs): String {
    fun t(ms: Long) = String.format(Locale.US, "%02d:%02d:%02d.%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    val b = StringBuilder("WEBVTT\n\n")
    val pct = s.style.linePct
    for (l in s.lines.sortedBy { it.start }) {
        val from = (l.start + s.delayMs).coerceAtLeast(0)
        val to = l.end + s.delayMs
        if (to <= from) continue
        val text = l.text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").lines().filter { it.isNotBlank() }.joinToString("\n").ifEmpty { null } ?: continue
        val above = ((text.lines().size - 1) * s.style.lineHeight).toInt() // more lines grow upwards
        val cueLine = when {
            l.top -> " line:0"
            pct >= 0 -> " line:${(pct - above).coerceIn(2, 92)}%"
            else -> ""
        }
        b.append(t(from)).append(" --> ").append(t(to)).append(cueLine).append('\n').append(if (l.italic) "<i>$text</i>" else text).append("\n\n")
    }
    return b.toString()
}
