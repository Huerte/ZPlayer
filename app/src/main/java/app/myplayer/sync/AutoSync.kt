// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.sync

import android.content.Context
import android.net.Uri
import app.myplayer.data.SubLine
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** New times for each line of a subtitle. A start of -1 means the video doesn't have that scene. */
class Timing(val times: IntArray, val parts: Int) {
    val missing get() = (times.indices step 2).count { times[it] < 0 }

    fun apply(lines: List<SubLine>) = lines.mapIndexedNotNull { i, l ->
        if (times[i * 2] < 0) null else l.copy(start = times[i * 2].toLong(), end = times[i * 2 + 1].toLong())
    }.sortedBy { it.start }
}

/** Fits a subtitle to the speech in a video, and remembers both what it heard and the result. */
class AutoSync(context: Context, private val ear: Ear) {
    private val folder = File(context.filesDir, "sync")

    /** The subtitle clearly belongs to something else, or there is too little speech to tell. */
    class NoMatch : Exception()

    /** The speech in a video. Takes a while the first time, and is remembered for the next subtitle. Null when stopped. */
    fun hear(key: String, uri: Uri, durationMs: Long, stopped: () -> Boolean, progress: (Float) -> Unit): ByteArray? {
        // What is heard in private videos isn't written down.
        val kept = if (uri.scheme == "vault") null else File(folder, id(key) + ".speech")
        return kept?.let(::read) ?: ear.listen(uri, durationMs, stopped, progress)?.also { if (kept != null && it.size > 2000) write(kept, it) }
    }

    fun fit(levels: ByteArray, lines: List<SubLine>): Timing {
        val starts = IntArray(lines.size) { lines[it].start.toInt() }
        val ends = IntArray(lines.size) { lines[it].end.toInt() }
        val fit = Native.align(levels, starts, ends, BooleanArray(lines.size) { spoken(lines[it].text) })
        if (fit == null || fit.size != 3 + lines.size * 2 || fit[0] < SURE) throw NoMatch()
        return Timing(fit.copyOfRange(3, fit.size), fit[1])
    }

    fun saved(key: String, lines: List<SubLine>): Timing? = runCatching {
        DataInputStream(GZIPInputStream(file(key, lines).inputStream())).use { d ->
            val parts = d.readInt()
            Timing(IntArray(lines.size * 2) { d.readInt() }, parts)
        }
    }.getOrNull()

    fun save(key: String, lines: List<SubLine>, t: Timing) = write(file(key, lines)) { DataOutputStream(it).apply { writeInt(t.parts); t.times.forEach(::writeInt); flush() } }
    fun forget(key: String, lines: List<SubLine>) { file(key, lines).delete() }

    /** Named after the video and the subtitle's own times, so an edited or different file is never given old results. */
    private fun file(key: String, lines: List<SubLine>) = File(folder, id(key + "|" + lines.size + "|" + lines.fold(17L) { h, l -> (h * 31 + l.start) * 31 + l.end }) + ".times")
    private fun id(s: String) = UUID.nameUUIDFromBytes(s.toByteArray()).toString()

    private fun read(f: File) = runCatching { GZIPInputStream(f.inputStream()).use { it.readBytes() } }.getOrNull()?.also { f.setLastModified(System.currentTimeMillis()) }
    private fun write(f: File, bytes: ByteArray) {
        write(f) { it.write(bytes) }
        // About 300 KB a film, so only the latest are worth keeping.
        folder.listFiles { x -> x.name.endsWith(".speech") }.orEmpty().sortedByDescending { it.lastModified() }.drop(30).forEach { it.delete() }
    }
    /** Written whole or not at all. */
    private fun write(f: File, body: (java.io.OutputStream) -> Unit) { runCatching {
        folder.mkdirs()
        val part = File.createTempFile("new", null, folder)
        GZIPOutputStream(part.outputStream()).use(body)
        if (!part.renameTo(f)) part.delete()
    } }

    companion object {
        /** In hundredths. Right subtitles score above 270 and wrong ones below 135, measured on real films with scenes cut out. */
        private const val SURE = 170
        val available get() = Native.ready

        private val notes = Regex("""\[[^\]]*]|\([^)]*\)""")
        /** False for descriptions of sounds and for songs, which say nothing about when someone talks. */
        fun spoken(text: String): Boolean {
            if ('♪' in text || '♫' in text || text.trimStart().startsWith("#")) return false
            return notes.replace(text, "").count { it.isLetter() } > 1
        }
    }
}
