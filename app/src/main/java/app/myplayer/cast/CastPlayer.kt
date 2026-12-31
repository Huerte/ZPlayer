// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.cast

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Presents the TV as a Media3 [Player], so the queue, screens, notification and volume keys work as they do on the phone. */
class CastPlayer(
    private val tv: Tv,
    private val share: (MediaItem) -> TvItem?,
    private val subs: () -> TvSubs?,
    private val onLink: (Boolean) -> Unit,
    private val onRemoteMute: (Boolean) -> Unit = {},
    private val onLost: (String) -> Unit,
) : SimpleBasePlayer(Looper.getMainLooper()), TvEvents {
    private val handler = Handler(Looper.getMainLooper())
    private var item: MediaItem? = null
    private var loaded: TvItem? = null
    private var wantPlay = false
    private var phase = Player.STATE_IDLE
    private var at = 0L
    private var atTime = 0L
    private var length = 0L
    private var running = false
    private var speed = 1f
    private var error: PlaybackException? = null
    private var loud by androidx.compose.runtime.mutableFloatStateOf(0.5f)
    private var tvMuted = false
    private var levelSet = 0L
    private var muteSet = 0L
    private var over = false
    val name get() = tv.name

    private fun now() = SystemClock.elapsedRealtime()
    private fun spot() = (at + if (running) ((now() - atTime) * speed).toLong() else 0L).let { if (length > 0) it.coerceIn(0, length) else it.coerceAtLeast(0) }
    private fun main(f: () -> Unit) { handler.post { if (!over) { f(); invalidateState() } } }

    // From the TV

    override fun connected(resumed: Boolean) = main { val before = loaded; onLink(true); if (!resumed && before != null && before === loaded && error == null && phase != Player.STATE_IDLE && phase != Player.STATE_ENDED) tv.load(before, spot(), wantPlay, subs()) }
    override fun interrupted() = main { at = spot(); atTime = now(); running = false; if (phase == Player.STATE_READY) phase = Player.STATE_BUFFERING; onLink(false) }
    override fun lost(reason: String) = main { at = spot(); running = false; over = true; onLost(reason) }
    override fun volume(level: Float) = main { if (now() - levelSet > 1500) loud = level.coerceIn(0f, 1f) }
    override fun muted(on: Boolean) = main {
        if (now() - muteSet > 1500 && now() - levelSet > 1500) {
            tvMuted = on
            onRemoteMute(on)
        }
    }
    override fun state(phase: TvPhase, positionMs: Long, durationMs: Long) = main {
        if (this.phase == Player.STATE_IDLE || loaded == null) return@main
        at = positionMs; atTime = now()
        if (durationMs > 0) length = durationMs
        running = phase == TvPhase.PLAYING
        when (phase) {
            TvPhase.PLAYING -> { this.phase = Player.STATE_READY; wantPlay = true }
            TvPhase.PAUSED -> { this.phase = Player.STATE_READY; wantPlay = false }
            TvPhase.LOADING -> this.phase = Player.STATE_BUFFERING
            TvPhase.ENDED -> { if (length > 0) at = length; this.phase = Player.STATE_ENDED }
            TvPhase.FAILED -> {
                this.phase = Player.STATE_IDLE
                error = PlaybackException("The TV can't play this", null, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
            }
        }
    }

    /** The phone found out that the channel is dead, which the TV would only notice much later. */
    fun offAir(i: TvItem) = main {
        if (loaded !== i || phase == Player.STATE_IDLE) return@main
        at = spot(); running = false; loaded = null; phase = Player.STATE_IDLE
        error = PlaybackException("Off air", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
    }

    /** Parks the TV on its idle splash screen when playback stops or gives up. */
    fun park() { if (!over) tv.halt() }

    fun signalWeak(i: TvItem, weak: Boolean, report: (Boolean) -> Unit) = main {
        if (loaded === i && !over) report(weak)
    }

    fun reportQualities(i: TvItem, f: () -> Unit) = main {
        if (loaded === i && !over) f()
    }

    fun refreshSubtitles() { if (!over) tv.subtitles(subs()) }
    fun setLevel(v: Float) {
        val next = v.coerceIn(0f, 1f)
        if ((loud <= 0f || tvMuted) && next > 0f) { tvMuted = false; muteSet = now(); tv.mute(false) }
        loud = next; levelSet = now(); tv.volume(loud); invalidateState()
    }
    val volumeLevel get() = loud
    /** Leaves the TV. */
    fun leave() { over = true; running = false; tv.close() }

    // To the TV

    override fun getState(): State = State.Builder()
        .setAvailableCommands(COMMANDS)
        .setPlaybackState(if (item == null && phase != Player.STATE_IDLE) Player.STATE_IDLE else phase)
        .setPlayWhenReady(wantPlay, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        .setPlayerError(if (phase == Player.STATE_IDLE) error else null)
        .setPlaybackParameters(PlaybackParameters(speed))
        .setDeviceInfo(REMOTE).setDeviceVolume((loud * STEPS).toInt()).setIsDeviceMuted(loud <= 0f)
        .apply {
            item?.let { setPlaylist(listOf(MediaItemData.Builder(it.mediaId).setMediaItem(it).setMediaMetadata(it.mediaMetadata).setDurationUs(if (length > 0) length * 1000 else C.TIME_UNSET).setIsSeekable(length > 0).build())); setCurrentMediaItemIndex(0) }
            setContentPositionMs { spot() }
        }.build()

    override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        item = mediaItems.firstOrNull()
        loaded = null
        at = if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs
        length = 0; running = false; error = null
        if (item == null) phase = Player.STATE_IDLE
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        val i = item ?: return done()
        error = null
        val t = share(i)
        if (t == null) { phase = Player.STATE_IDLE; error = PlaybackException("The TV can't open this", null, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED); return done() }
        loaded = t
        phase = Player.STATE_BUFFERING
        running = false
        tv.load(t, at, wantPlay, subs())
        return done()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        at = spot(); atTime = now()
        wantPlay = playWhenReady
        if (phase == Player.STATE_READY) running = playWhenReady
        // While loading, the wish is repeated so the TV doesn't start a video that was paused meanwhile.
        if (loaded != null && phase != Player.STATE_IDLE && phase != Player.STATE_ENDED) { if (playWhenReady) tv.play() else tv.pause() }
        return done()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val to = if (positionMs == C.TIME_UNSET) 0 else positionMs
        val restart = phase == Player.STATE_ENDED
        at = to; atTime = now(); running = false
        val t = loaded ?: return done()
        phase = Player.STATE_BUFFERING
        if (restart) tv.load(t, to, wantPlay, subs()) else tv.seek(to, wantPlay)
        return done()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> { at = spot(); atTime = now(); speed = playbackParameters.speed.coerceIn(0.5f, 2f); tv.rate(speed); return done() }
    override fun handleStop(): ListenableFuture<*> { if (loaded != null && !over) tv.halt(); at = spot(); running = false; loaded = null; phase = Player.STATE_IDLE; return done() }
    override fun handleSetVolume(volume: Float): ListenableFuture<*> { tvMuted = volume <= 0f; muteSet = now(); tv.mute(tvMuted); return done() }
    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> { setLevel(deviceVolume.toFloat() / STEPS); return done() }
    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> { setLevel(loud + 1f / STEPS); return done() }
    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> { setLevel(loud - 1f / STEPS); return done() }
    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> { tvMuted = muted; muteSet = now(); tv.mute(muted); return done() }
    override fun handleRelease(): ListenableFuture<*> { if (!over) leave(); return done() }
    private fun done() = Futures.immediateVoidFuture()

    private companion object {
        const val STEPS = 25
        val REMOTE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(STEPS).build()
        val COMMANDS: Player.Commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP, Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SET_SPEED_AND_PITCH, Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA, Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS,
            Player.COMMAND_GET_VOLUME, Player.COMMAND_SET_VOLUME, Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS, Player.COMMAND_RELEASE).build()
    }
}
