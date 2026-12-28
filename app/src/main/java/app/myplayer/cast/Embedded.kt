// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.cast

import android.media.MediaFormat
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.MediaExtractorCompat
import androidx.media3.extractor.DefaultExtractorsFactory
import app.myplayer.data.SubLine
import app.myplayer.data.Subtitles
import java.nio.ByteBuffer

/** Reads the subtitles stored inside a video file, because TVs ignore them. */
class Embedded(private val sources: DataSource.Factory) {
    class Sub(val index: Int, val name: String?, val language: String?, val mime: String)
    class Found(val subs: List<Sub>, val pictures: Boolean, val audio: String?, val video: String?)

    private fun <T> open(uri: Uri, f: (MediaExtractorCompat) -> T): T {
        @Suppress("DEPRECATION")
        val x = MediaExtractorCompat(DefaultExtractorsFactory().setTextTrackTranscodingEnabled(false), sources)
        try { x.setDataSource(uri, 0); return f(x) } finally { x.release() }
    }

    fun list(uri: Uri): Found = open(uri) { x ->
        val f = (0 until x.trackCount).map { it to x.getTrackFormat(it) }
        fun MediaFormat.mime() = getString(MediaFormat.KEY_MIME).orEmpty()
        fun MediaFormat.text(k: String) = if (containsKey(k)) runCatching { getString(k) }.getOrNull() else null
        Found(f.filter { it.second.mime() in TEXT }.map { (i, m) -> Sub(i, m.text("label"), m.text(MediaFormat.KEY_LANGUAGE)?.takeIf { it != "und" }, m.mime()) },
            f.any { it.second.mime() in PICTURES }, f.firstOrNull { it.second.mime().startsWith("audio/") }?.second?.mime(), f.firstOrNull { it.second.mime().startsWith("video/") }?.second?.mime())
    }

    /** Reads from [fromMs] on and then the part before it, handing over what it has in between so subtitles show up quickly. */
    fun read(uri: Uri, track: Int, fromMs: Long, stopped: () -> Boolean, soFar: (List<SubLine>) -> Unit): List<SubLine> {
        val lines = ArrayList<SubLine>()
        open(uri) { x ->
            val mime = x.getTrackFormat(track).getString(MediaFormat.KEY_MIME).orEmpty()
            x.selectTrack(track)
            val start = (fromMs - 10_000).coerceAtLeast(0) * 1000
            var early = false
            fun pass(from: Long, until: Long) {
                x.seekTo(from, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
                var buf = ByteBuffer.allocate(16_384)
                while (!stopped()) {
                    val at = x.sampleTime
                    if (at < 0 || at >= until) break
                    val size = x.sampleSize.toInt()
                    if (size > buf.capacity()) buf = ByteBuffer.allocate(size)
                    buf.clear()
                    val n = x.readSampleData(buf, 0)
                    if (n > 0) line(mime, ByteArray(n).also { buf.position(0); buf.get(it) }, at / 1000)?.let { lines += it }
                    if (!early && at > start + 300_000_000) { early = true; soFar(tidy(lines)) }
                    if (!x.advance()) break
                }
            }
            pass(start, Long.MAX_VALUE)
            if (start > 0) pass(0, start)
        }
        return tidy(lines)
    }

    companion object {
        private val TEXT = setOf("application/x-subrip", "text/x-ssa", "application/x-quicktime-tx3g", "text/vtt", "application/x-mp4-vtt", "text/3gpp-tt")
        private val PICTURES = setOf("application/pgs", "application/vobsub", "application/dvbsubs")

        /** Entries without an end last until the next one starts. */
        fun tidy(l: List<SubLine>): List<SubLine> {
            val s = l.distinctBy { it.start to it.text }.sortedBy { it.start }
            return s.mapIndexedNotNull { i, a -> (if (a.end > a.start) a else a.copy(end = minOf(s.getOrNull(i + 1)?.start ?: Long.MAX_VALUE, a.start + 6000))).takeIf { it.text.isNotBlank() } }
        }

        fun line(mime: String, b: ByteArray, at: Long): SubLine? = when (mime) {
            "text/x-ssa" -> {
                // Media3 puts "Dialogue: start,end," in front of the original fields.
                val p = b.decodeToString().trim().removePrefix("Dialogue:").split(",", limit = 11)
                val end = p.getOrNull(1)?.trim()?.split(':', '.')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 4 }?.let { (h, m, s, c) -> ((h * 60 + m) * 60 + s) * 1000 + c * 10 } ?: 0
                val raw = p.getOrNull(10).orEmpty()
                val text = raw.replace(Regex("""\{[^}]*\}"""), "").replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ").trim()
                // Drawings look like text but aren't.
                if (text.isEmpty() || Regex("""\\p[1-9]""").containsMatchIn(raw)) null else SubLine(at, at + end, text, false, "\\an8" in raw)
            }
            "application/x-quicktime-tx3g", "text/3gpp-tt" -> {
                val n = if (b.size < 2) 0 else (b[0].toInt() and 255 shl 8) or (b[1].toInt() and 255)
                if (n == 0 || n > b.size - 2) SubLine(at, at, "") else SubLine(at, at, String(b, 2, n, if (n >= 2 && (b[2].toInt() and 255 == 0xFE || b[2].toInt() and 255 == 0xFF)) Charsets.UTF_16 else Charsets.UTF_8).trim())
            }
            else -> Subtitles.parse(b, if (mime == "text/vtt") "x.vtt" else "x.srt", "UTF-8").let { l -> l.firstOrNull()?.let { f -> SubLine(at + f.start, at + f.end, l.joinToString("\n") { it.text }, f.italic, f.top) } }
        }
    }
}
