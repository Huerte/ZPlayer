// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

data class SubLine(val start: Long, val end: Long, val text: String, val italic: Boolean = false, val top: Boolean = false)

/** Parses the text subtitle formats into plain timed lines. Bad entries are skipped, never fatal. */
object Subtitles {
    val extensions = setOf("srt", "vtt", "ass", "ssa", "smi", "sami", "sub", "txt")

    fun parse(bytes: ByteArray, name: String, charset: String = "", fps: Double = 23.976): List<SubLine> {
        val text = decode(bytes, charset).replace("\r\n", "\n").replace('\r', '\n')
        val head = text.take(2000)
        val lines = when {
            head.trimStart().startsWith("WEBVTT") -> timed(text)
            "[Script Info]" in head || "[Events]" in text -> ass(text)
            head.contains("<SAMI", true) -> sami(text)
            Regex("""^\s*\{\d+\}\{\d*\}""").containsMatchIn(head) -> microDvd(text, fps)
            else -> timed(text)
        }
        return lines.filter { it.end > it.start && it.text.isNotBlank() }.sortedBy { it.start }
    }

    /** Honours a byte order mark, then a forced charset, then strict UTF-8, then Windows-1252. */
    fun decode(b: ByteArray, forced: String = ""): String {
        fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xFF else -1
        if (at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF) return String(b, 3, b.size - 3, Charsets.UTF_8)
        if (at(0) == 0xFF && at(1) == 0xFE) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (at(0) == 0xFE && at(1) == 0xFF) return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        if (forced.isNotEmpty() && Charset.isSupported(forced)) return String(b, Charset.forName(forced))
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            String(b, Charset.forName("windows-1252"))
        }
    }

    private val arrow = Regex("""((?:\d+:)?\d{1,2}:\d{1,2}[.,]\d{1,3})\s*-->\s*((?:\d+:)?\d{1,2}:\d{1,2}[.,]\d{1,3})(.*)""")

    fun time(s: String): Long {
        val main = s.trim().replace(',', '.')
        val parts = main.substringBefore('.').split(':').map { it.toLong() }
        val ms = main.substringAfter('.', "0").padEnd(3, '0').take(3).toLong()
        return parts.fold(0L) { a, p -> a * 60 + p } * 1000 + ms
    }

    /** SRT and WebVTT share the arrow syntax. */
    private fun timed(text: String): List<SubLine> {
        val out = ArrayList<SubLine>()
        val lines = text.split('\n')
        var i = 0
        while (i < lines.size) {
            val m = arrow.find(lines[i++]) ?: continue
            val body = ArrayList<String>()
            while (i < lines.size && lines[i].isNotBlank()) {
                // Tolerates a missing blank line between entries.
                if (arrow.containsMatchIn(lines[i])) { if (body.lastOrNull()?.trim()?.all(Char::isDigit) == true) body.removeAt(body.size - 1); break }
                body += lines[i++]
            }
            val raw = body.joinToString("\n")
            val top = "{\\an8}" in raw || Regex("""line:\s*[0-3]?\d%""").containsMatchIn(m.groupValues[3])
            runCatching { out += SubLine(time(m.groupValues[1]), time(m.groupValues[2]), clean(raw), raw.trimStart().startsWith("<i>"), top) }
        }
        return out
    }

    private fun ass(text: String): List<SubLine> {
        val out = ArrayList<SubLine>()
        var order = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
        var events = false
        for (line in text.lineSequence()) {
            val l = line.trim()
            if (l.startsWith("[")) { events = l.equals("[Events]", true); continue }
            if (!events) continue
            if (l.startsWith("Format:", true)) order = l.substringAfter(':').split(',').map { it.trim().lowercase() }
            if (!l.startsWith("Dialogue:", true)) continue
            val f = l.substringAfter(':').split(",", limit = order.size)
            if (f.size < order.size) continue
            val raw = f[order.indexOf("text").coerceAtLeast(0)]
            if (Regex("""\\p[1-9]""").containsMatchIn(raw)) continue // vector drawing, not text
            runCatching {
                out += SubLine(time(f[order.indexOf("start")]), time(f[order.indexOf("end")]), clean(raw), "\\i1" in raw, Regex("""\\an[789]""").containsMatchIn(raw))
            }
        }
        return out
    }

    private fun sami(text: String): List<SubLine> {
        val syncs = Regex("""<SYNC\s+Start\s*=\s*"?(\d+)"?[^>]*>""", RegexOption.IGNORE_CASE).findAll(text).toList()
        return syncs.mapIndexed { i, m ->
            val start = m.groupValues[1].toLong()
            val next = syncs.getOrNull(i + 1)
            SubLine(start, next?.groupValues?.get(1)?.toLong() ?: (start + 4000), clean(text.substring(m.range.last + 1, next?.range?.first ?: text.length)))
        }
    }

    private fun microDvd(text: String, defaultFps: Double): List<SubLine> {
        var fps = defaultFps
        val out = ArrayList<SubLine>()
        for (m in Regex("""^\s*\{(\d+)\}\{(\d*)\}(.*)$""", RegexOption.MULTILINE).findAll(text)) {
            val (a, b, t) = m.destructured
            if (a == "1" && t.trim().toDoubleOrNull() != null) { fps = t.trim().toDouble(); continue }
            val start = (a.toLong() * 1000 / fps).toLong()
            out += SubLine(start, if (b.isEmpty()) start + 3000 else (b.toLong() * 1000 / fps).toLong(), clean(t.replace('|', '\n')))
        }
        return out
    }

    private fun clean(s: String) = s
        .replace(Regex("""\{[^}]*\}"""), "")
        .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("""<[^>]*>"""), "")
        .replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        .lines().joinToString("\n") { it.trim() }.trim()

    /** Lines showing at [t]. Several may overlap. [longest] is the longest line, which bounds the backwards scan. */
    fun at(lines: List<SubLine>, t: Long, longest: Long): List<SubLine> {
        var lo = 0
        var hi = lines.size
        while (lo < hi) { val mid = (lo + hi) / 2; if (lines[mid].start <= t) lo = mid + 1 else hi = mid }
        val out = ArrayList<SubLine>()
        var i = lo - 1
        while (i >= 0 && lines[i].start >= t - longest) { if (lines[i].end > t) out += lines[i]; i-- }
        return out.asReversed()
    }
}
