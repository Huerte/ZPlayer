// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.TextureView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import app.myplayer.data.Vault
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IVLCVout

/** One audio or subtitle track as shown in the menus. Shared by both engines. */
data class Track(val id: String, val name: String, val language: String?, val selected: Boolean)

/** One selectable video quality tier dynamically detected on the current stream. */
data class VideoTier(
    val id: String,
    val label: String,
    val shortLabel: String,
    val height: Int,
    val bitrate: Long,
    val fps: Int = 0,
    val castIndex: Int = -1,
    val selected: Boolean = false,
)

/** Presents libVLC as a Media3 [Player], so the notification, session and screens treat both engines alike. */
class VlcPlayer(private val context: Context, audioSession: Int, private val vault: Vault) : SimpleBasePlayer(Looper.getMainLooper()) {
    private val lib = LibVLC(context, arrayListOf("--audiotrack-session-id=$audioSession", "--no-stats", "--network-caching=1500", "--audio-resampler=soxr", "--http-reconnect", "--vout=gles2,none"))
    private val vlc = MediaPlayer(lib)
    private val handler = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)

    private var item: MediaItem? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var wantPlay = false
    private var phase = Player.STATE_IDLE
    private var speed = 1f
    private var error: PlaybackException? = null
    private var startAt = 0L
    private var pendingSeek = -1L
    private var pendingSince = 0L
    private var view: TextureView? = null
    private var window = 0 to 0
    private var userVolume = 1f
    var software = true
    var liveCachingMs = 1500
    var headers: Map<String, String> = emptyMap()
    private var played = false
    private var waiting = false
    private val begin = Runnable { if (waiting) { waiting = false; vlc.play() } }

    /** Set by the hub. */
    var onTracks: () -> Unit = {}
    var onSize: (Int, Int) -> Unit = { _, _ -> }

    init {
        vlc.vlcVout.addCallback(object : IVLCVout.Callback {
            override fun onSurfacesCreated(v: IVLCVout) { begin.run() }
            override fun onSurfacesDestroyed(v: IVLCVout) = Unit
        })
        vlc.setEventListener { e ->
            when (e.type) {
                MediaPlayer.Event.Playing -> {
                    phase = Player.STATE_READY
                    if (startAt > 0) { val at = startAt; startAt = 0; seekVlc(at) }
                    if (speed != 1f) vlc.rate = speed
                    if (!wantPlay) vlc.pause()
                    invalidateState()
                    onTracks()
                }
                MediaPlayer.Event.Buffering -> {
                    val now = if (e.buffering >= 100f) Player.STATE_READY else Player.STATE_BUFFERING
                    if (phase != Player.STATE_ENDED && phase != Player.STATE_IDLE && now != phase) { phase = now; invalidateState() }
                }
                MediaPlayer.Event.TimeChanged -> { if (e.timeChanged > 0) played = true; if (pendingSeek >= 0 && SystemClock.elapsedRealtime() - pendingSince > 400) pendingSeek = -1 }
                MediaPlayer.Event.LengthChanged, MediaPlayer.Event.SeekableChanged -> invalidateState()
                MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted, MediaPlayer.Event.ESSelected -> onTracks()
                MediaPlayer.Event.Vout -> reportSize()
                // Unreadable files "end" at once without an error.
                MediaPlayer.Event.EndReached -> if (!played) broken() else { phase = Player.STATE_ENDED; dropFocus(); invalidateState() }
                MediaPlayer.Event.EncounteredError -> broken()
            }
        }
    }

    private fun broken() {
        error = PlaybackException("VLC couldn't play this", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        phase = Player.STATE_IDLE
        dropFocus()
        invalidateState()
    }

    private fun reportSize(tries: Int = 0) {
        val t = vlc.currentVideoTrack
        if (t == null || t.width == 0) { if (tries < 10) handler.postDelayed({ reportSize(tries + 1) }, 200); return }
        val turned = t.orientation >= 4 // the four rotated orientations come last
        val sar = if (t.sarNum > 0 && t.sarDen > 0) t.sarNum.toFloat() / t.sarDen else 1f
        val w = (t.width * sar).toInt()
        if (turned) onSize(t.height, w) else onSize(w, t.height)
    }

    // Views

    fun attach(video: TextureView) {
        if (view === video) return
        detach()
        view = video
        // No separate subtitle view: libVLC throws when given two TextureViews. The OpenGL output draws subtitles itself.
        vlc.vlcVout.run { setVideoView(video); attachViews() }
        applyWindow()
    }

    fun detach(only: TextureView? = null) {
        if (view != null && (only == null || only === view)) { view = null; vlc.vlcVout.detachViews() }
    }

    fun setWindow(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || window == w to h) return
        window = w to h
        applyWindow()
    }

    /** The view already has the wanted shape, so VLC fills it exactly. */
    private fun applyWindow() {
        val (w, h) = window
        if (w == 0 || view == null) return
        vlc.vlcVout.setWindowSize(w, h)
        vlc.aspectRatio = "$w:$h"
        vlc.scale = 0f
    }

    // Tracks

    fun audioTracks() = tracks(vlc.audioTracks, vlc.audioTrack)
    fun textTracks() = tracks(vlc.spuTracks, vlc.spuTrack)
    private fun tracks(all: Array<MediaPlayer.TrackDescription>?, current: Int) =
        all.orEmpty().filter { it.id >= 0 }.map { Track("${it.id}", it.name ?: "Track ${it.id}", it.name?.substringAfter('[', "")?.substringBefore(']')?.ifEmpty { null }, it.id == current) }

    fun selectAudio(id: String) { vlc.audioTrack = id.toInt(); onTracks() }
    fun selectText(id: String?) { vlc.spuTrack = id?.toInt() ?: -1; onTracks() }
    fun setDelays(audioUs: Long, subtitleUs: Long) { vlc.audioDelay = audioUs; vlc.spuDelay = subtitleUs }

    // Media3 player

    override fun getState(): State {
        val b = State.Builder().setAvailableCommands(COMMANDS).setPlayWhenReady(wantPlay, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(PlaybackParameters(speed)).setPlayerError(error).setVolume(userVolume)
        val m = item ?: return b.setPlaybackState(Player.STATE_IDLE).build()
        val length = vlc.length
        return b.setPlaylist(listOf(MediaItemData.Builder(m.mediaId).setMediaItem(m).setMediaMetadata(m.mediaMetadata)
            .setDurationUs(if (length > 0) length * 1000 else C.TIME_UNSET).setIsSeekable(length > 0).setIsDynamic(length <= 0).build()))
            .setCurrentMediaItemIndex(0).setPlaybackState(phase).setContentPositionMs { position() }.build()
    }

    private fun position() = when {
        startAt > 0 -> startAt
        pendingSeek >= 0 -> pendingSeek
        phase == Player.STATE_ENDED -> vlc.length.coerceAtLeast(0)
        else -> vlc.time.coerceAtLeast(0)
    }

    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        halt()
        item = mediaItems.firstOrNull()
        startAt = if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs
        return done()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> { halt(); item = null; error = null; return done() }

    override fun handlePrepare(): ListenableFuture<*> {
        val uri = item?.localConfiguration?.uri ?: return done()
        error = null
        try {
            val media = when (uri.scheme) {
                "vault" -> Media(lib, vault.openDescriptor(uri).also { descriptor = it }.fileDescriptor)
                "content" -> Media(lib, (context.contentResolver.openFileDescriptor(uri, "r") ?: throw java.io.FileNotFoundException()).also { descriptor = it }.fileDescriptor)
                else -> Media(lib, uri)
            }
            // With the second flag off, VLC still falls back to software when the hardware decoder fails.
            media.setHWDecoderEnabled(!software, false)
            if (uri.scheme in setOf("http", "https", "rtsp", "rtmp", "rtmps", "mms", "mmsh", "udp", "rtp")) {
                media.addOption(":network-caching=${liveCachingMs.coerceIn(1500, 15_000)}")
            }
            headers.forEach { (k, v) -> when (k) { "User-Agent" -> media.addOption(":http-user-agent=$v"); "Referer" -> media.addOption(":http-referrer=$v") } }
            played = false
            vlc.media = media
            media.release()
            phase = Player.STATE_BUFFERING
            takeFocus()
            // Without a view VLC drops the first frames, so it gets a moment to appear. In the background none will.
            waiting = true
            if (vlc.vlcVout.areViewsAttached()) begin.run() else handler.postDelayed(begin, 800)
        } catch (e: Exception) {
            phase = Player.STATE_IDLE
            error = PlaybackException(e.message, e, if (e is java.io.FileNotFoundException) PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND else PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }
        return done()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        wantPlay = playWhenReady
        resumeOnGain = false
        if (playWhenReady) { takeFocus(); if (!waiting && (phase == Player.STATE_READY || phase == Player.STATE_BUFFERING)) vlc.play() }
        else if (vlc.isPlaying) vlc.pause()
        return done()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val to = if (positionMs == C.TIME_UNSET) 0 else positionMs
        when (phase) {
            Player.STATE_ENDED -> { startAt = to; handlePrepare() } // VLC needs a fresh start after the end
            Player.STATE_READY, Player.STATE_BUFFERING -> if (startAt > 0) startAt = to else seekVlc(to)
            else -> startAt = to
        }
        return done()
    }

    private fun seekVlc(to: Long) { pendingSeek = to; pendingSince = SystemClock.elapsedRealtime(); vlc.time = to }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> { speed = playbackParameters.speed; vlc.rate = speed; return done() }
    override fun handleSetVolume(volume: Float): ListenableFuture<*> { userVolume = volume; vlc.volume = (volume * 100).toInt(); return done() }
    override fun handleStop(): ListenableFuture<*> { halt(); return done() }
    override fun handleRelease(): ListenableFuture<*> { halt(); detach(); vlc.release(); lib.release(); return done() }

    private fun halt() {
        waiting = false
        handler.removeCallbacks(begin)
        if (phase != Player.STATE_IDLE || vlc.hasMedia()) vlc.stop()
        phase = Player.STATE_IDLE
        pendingSeek = -1
        dropFocus()
        descriptor?.close()
        descriptor = null
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    // Interruptions. ExoPlayer does this itself; VLC needs it done here.

    private var hasFocus = false
    private var resumeOnGain = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> { vlc.volume = (userVolume * 100).toInt(); if (resumeOnGain) { resumeOnGain = false; play() } }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> vlc.volume = (userVolume * 25).toInt()
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (wantPlay) { pause(); resumeOnGain = true }
                AudioManager.AUDIOFOCUS_LOSS -> pause()
            }
        }, handler).build()
    private val unplugged = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent?) { pause() } }

    private fun takeFocus() {
        if (hasFocus) return
        hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        context.registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        if (!hasFocus) context.unregisterReceiver(unplugged)
    }

    private fun dropFocus() {
        if (!hasFocus) return
        hasFocus = false
        audio.abandonAudioFocusRequest(focus)
        context.unregisterReceiver(unplugged)
    }

    private companion object {
        val COMMANDS: Player.Commands = Player.Commands.Builder().addAll(
            COMMAND_PLAY_PAUSE, COMMAND_PREPARE, COMMAND_STOP, COMMAND_RELEASE, COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, COMMAND_SEEK_TO_DEFAULT_POSITION,
            COMMAND_SEEK_BACK, COMMAND_SEEK_FORWARD, COMMAND_SET_SPEED_AND_PITCH, COMMAND_SET_MEDIA_ITEM, COMMAND_CHANGE_MEDIA_ITEMS,
            COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_TIMELINE, COMMAND_GET_METADATA, COMMAND_SET_VOLUME, COMMAND_GET_VOLUME,
        ).build()
    }
}
