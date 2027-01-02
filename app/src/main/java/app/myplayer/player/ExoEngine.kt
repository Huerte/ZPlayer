// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.player

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.text.TextOutput
import app.myplayer.data.Vault
import app.myplayer.data.VaultFile
import java.io.IOException

/** Shared between the UI and the renderers, which read it on the playback thread. */
class Delays {
    /** Positive plays the sound later than the picture. */
    @Volatile var audioUs = 0L
    @Volatile var subtitleUs = 0L
}

/** Opens files, private files and web addresses alike. */
fun dataSources(context: Context, vault: Vault, http: DefaultHttpDataSource.Factory): DataSource.Factory {
    http.setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(8_000).setReadTimeoutMs(12_000)
    val normal = DefaultDataSource.Factory(context, http)
    return DataSource.Factory { RoutingDataSource(normal.createDataSource(), VaultDataSource(vault)) }
}

fun buildExo(context: Context, delays: Delays, audioSession: Int, vault: Vault, http: DefaultHttpDataSource.Factory, reverb: Reverb): ExoPlayer {
    val renderers = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? =
            DelaySink(androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context).setEnableFloatOutput(enableFloatOutput).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams).setAudioProcessors(arrayOf(reverb)).build(), delays)

        override fun buildTextRenderers(context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) {
            val real = ArrayList<Renderer>()
            super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, real)
            real.mapTo(out) { DelayRenderer(it, delays) }
        }
    }.setEnableDecoderFallback(true)

    val sources = dataSources(context, vault, http)
    val retryPolicy = object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(5) {
        override fun getMinimumLoadableRetryCount(dataType: Int): Int =
            if (dataType == C.DATA_TYPE_MANIFEST) 2 else 5
    }

    return ExoPlayer.Builder(context, renderers)
        // Manifests fail fast on dead streams while active media segments get extra retries on shaky networks.
        .setMediaSourceFactory(DefaultMediaSourceFactory(sources).setLoadErrorHandlingPolicy(retryPolicy))
        // Lowers the volume for short interruptions, and pauses for calls and other players.
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build().apply { setAudioSessionId(audioSession) }
}

/** The audio position drives the video clock, so shifting it moves the picture relative to the sound. */
private class DelaySink(sink: AudioSink, val delays: Delays) : ForwardingAudioSink(sink) {
    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val p = super.getCurrentPositionUs(sourceEnded)
        return if (p == AudioSink.CURRENT_POSITION_NOT_SET) p else p + delays.audioUs
    }
}

/** Shows embedded subtitles earlier or later. Kotlin delegation skips Java default methods, so those are forwarded by hand. */
private class DelayRenderer(val r: Renderer, val delays: Delays) : Renderer by r {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) = r.render(positionUs - delays.subtitleUs, elapsedRealtimeUs)
    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long) = r.getDurationToProgressUs(positionUs, elapsedRealtimeUs)
    override fun setPlaybackSpeed(currentPlaybackSpeed: Float, targetPlaybackSpeed: Float) = r.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed)
    override fun enableMayRenderStartOfStream() = r.enableMayRenderStartOfStream()
    override fun setTimeline(timeline: Timeline) = r.setTimeline(timeline)
    override fun release() = r.release()
    @Throws(ExoPlaybackException::class)
    override fun handleMessage(messageType: Int, message: Any?) = r.handleMessage(messageType, message)
}

private class RoutingDataSource(val normal: DataSource, val vault: DataSource) : DataSource {
    private var current: DataSource = normal
    override fun addTransferListener(l: TransferListener) { normal.addTransferListener(l); vault.addTransferListener(l) }
    override fun open(spec: DataSpec): Long { current = if (spec.uri.scheme == "vault") vault else normal; return current.open(spec) }
    override fun read(b: ByteArray, off: Int, len: Int) = current.read(b, off, len)
    override fun getUri(): Uri? = current.uri
    override fun getResponseHeaders(): Map<String, List<String>> = current.responseHeaders
    override fun close() = current.close()
}

private class VaultDataSource(val vault: Vault) : BaseDataSource(false) {
    private var reader: VaultFile.Reader? = null
    private var spec: DataSpec? = null
    private var pos = 0L
    private var left = 0L

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val r = try { vault.open(dataSpec.uri) } catch (e: Exception) { throw IOException(e) }
        reader = r
        spec = dataSpec
        pos = dataSpec.position
        left = if (dataSpec.length == C.LENGTH_UNSET.toLong()) r.size - pos else dataSpec.length
        if (left < 0) throw IOException("Seek past the end")
        transferStarted(dataSpec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val n = reader!!.read(pos, buffer, offset, minOf(length.toLong(), left).toInt())
        if (n <= 0) return C.RESULT_END_OF_INPUT
        pos += n
        left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri() = spec?.uri
    override fun close() { reader?.let { it.close(); reader = null; transferEnded() } }
}
