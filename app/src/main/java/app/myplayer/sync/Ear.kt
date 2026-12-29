// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.sync

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.MediaExtractorCompat
import androidx.media3.extractor.DefaultExtractorsFactory
import app.myplayer.data.Vault
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Listens to a whole video, much faster than playing it, and notes how likely speech is in every 16 milliseconds.
 *
 * VLC decodes the sound into a pipe. It knows every format, Dolby and DTS too, and does it inside the app, which is
 * several times faster than the phone's own decoders because those pass every bit of sound between two processes.
 */
class Ear(private val context: Context, private val sources: DataSource.Factory, private val vault: Vault) {
    class NoSound : IOException()

    /** Returns null when stopped. [progress] goes from 0 to 1. */
    fun listen(uri: Uri, durationMs: Long, stopped: () -> Boolean, progress: (Float) -> Unit): ByteArray? {
        val silence = ByteArray((startMs(uri) / FRAME_MS).toInt())
        // Left behind if the app was closed while listening.
        context.cacheDir.listFiles { f -> f.name.startsWith("listen-") }.orEmpty().forEach { it.delete() }
        val pipe = File(context.cacheDir, "listen-${SystemClock.elapsedRealtimeNanos()}")
        Os.mkfifo(pipe.path, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
        // Opened for writing too, so reading waits for VLC instead of ending before it starts.
        val hold = Os.open(pipe.path, OsConstants.O_RDWR or OsConstants.O_NONBLOCK, 0)
        val file = when (uri.scheme) { "vault" -> vault.openDescriptor(uri); "content" -> context.contentResolver.openFileDescriptor(uri, "r"); else -> null }
        val lib = LibVLC(context, arrayListOf("--no-stats", "--no-video", "--no-spu", "--no-sout-video", "--no-sout-spu"))
        val vlc = MediaPlayer(lib)
        val ear = Native.open()
        val levels = java.io.ByteArrayOutputStream().apply { write(silence) }
        try {
            val media = if (file != null) Media(lib, file.fileDescriptor) else Media(lib, uri)
            media.setHWDecoderEnabled(false, false)
            // One channel, so surround sound isn't six times the work. The sample rate stays as it is, because VLC loses a little sound with every change of it.
            media.addOption(":sout=#transcode{acodec=s16l,channels=1}:std{access=file,mux=wav,dst='${pipe.path}'}")
            var over = false
            vlc.setEventListener { if (it.type == MediaPlayer.Event.EndReached || it.type == MediaPlayer.Event.EncounteredError) over = true }
            vlc.media = media
            media.release()
            vlc.play()
            val room = ByteBuffer.allocateDirect(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
            var wav: Wav? = null
            var total = 0L
            var last = SystemClock.elapsedRealtime()
            while (!stopped()) {
                val n = try { Os.read(hold, room) } catch (e: ErrnoException) { if (e.errno == OsConstants.EAGAIN) 0 else throw IOException(e) }
                if (n <= 0) {
                    val quiet = SystemClock.elapsedRealtime() - last
                    if (over && quiet > 300 || quiet > PATIENCE_MS) break
                    SystemClock.sleep(3)
                    continue
                }
                last = SystemClock.elapsedRealtime()
                val end = room.position()
                val w = wav ?: Wav.read(room, end)?.also { wav = it; total = -it.header.toLong() }
                if (w == null) { if (!room.hasRemaining()) throw NoSound(); continue }
                val from = if (total < 0) w.header else 0
                total += end
                // Reads may end in the middle of a sample. The rest waits for the next one.
                val whole = (end - from) / w.block * w.block
                if (whole > 0 && !Native.feed(ear, room, from, whole, w.rate, w.channels, false)) throw NoSound()
                room.limit(end).position(from + whole)
                total -= room.remaining()
                room.compact()
                Native.take(ear)?.let(levels::write)
                progress((total * 1000f / (w.rate.toFloat() * w.block) / durationMs).coerceIn(0f, 1f))
            }
            if (stopped()) return null
            if (wav == null) throw NoSound()
            return levels.toByteArray()
        } finally {
            vlc.setEventListener(null)
            // VLC may be waiting for room in the pipe, and can only stop once it gets it.
            val drain = kotlin.concurrent.thread(name = "drain") { val b = ByteBuffer.allocate(1 shl 16); while (!Thread.interrupted()) { b.clear(); if (runCatching { Os.read(hold, b) }.getOrDefault(0) <= 0) try { Thread.sleep(2) } catch (_: InterruptedException) { break } } }
            runCatching { vlc.stop() }
            vlc.release(); lib.release()
            drain.interrupt(); drain.join()
            runCatching { Os.close(hold) }
            file?.close(); Native.close(ear); pipe.delete()
        }
    }

    /** The front of a WAV stream: what the sound is like, and where it begins. */
    private class Wav(val rate: Int, val channels: Int, val header: Int) {
        val block = channels * 2
        companion object {
            fun read(b: ByteBuffer, size: Int): Wav? {
                var at = 12
                var rate = 0; var channels = 0
                while (at + 8 <= size) {
                    val length = b.getInt(at + 4)
                    when (b.getInt(at)) {
                        FMT -> { if (at + 24 > size) return null; channels = b.getShort(at + 10).toInt(); rate = b.getInt(at + 12) }
                        DATA -> return if (rate in 4000..768_000 && channels in 1..32) Wav(rate, channels, at + 8) else throw NoSound()
                    }
                    if (length < 0) throw NoSound()
                    at += 8 + length
                }
                return null
            }
            private const val FMT = 0x20746D66
            private const val DATA = 0x61746164
        }
    }

    /** Sound that begins after the picture. The pipe leaves that silence out. */
    private fun startMs(uri: Uri): Long = runCatching {
        val x = MediaExtractorCompat(DefaultExtractorsFactory(), sources)
        try {
            x.setDataSource(uri, 0)
            val track = (0 until x.trackCount).firstOrNull { x.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") } ?: return 0
            x.selectTrack(track)
            (x.sampleTime / 1000).coerceIn(0, 600_000)
        } finally { x.release() }
    }.getOrDefault(0)

    private companion object {
        const val FRAME_MS = 16.0
        /** How long VLC may take to deliver the next bit, for slow memory cards. */
        const val PATIENCE_MS = 20_000L
    }
}
