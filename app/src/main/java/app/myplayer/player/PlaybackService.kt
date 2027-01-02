// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import app.myplayer.App
import app.myplayer.MainActivity
import app.myplayer.PlayerActivity
import app.myplayer.R
import app.myplayer.data.Db
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keeps playback alive in the background and shows the media notification. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private lateinit var shown: SessionPlayer
    private val scope = MainScope()
    private var drawing: Job? = null

    override fun onCreate() {
        super.onCreate()
        val hub = App.get(this).hub
        setMediaNotificationProvider(Buttons(this))
        shown = SessionPlayer(hub.player, hub)
        val s = MediaSession.Builder(this, shown).setSessionActivity(target(hub)).setMediaButtonPreferences(buttons(hub)).setCallback(Commands(hub)).build()
        session = s
        addSession(s)
        hub.onPlayerSwapped = { p -> shown = SessionPlayer(p, hub).also { it.cover = shown.cover; it.coverOf = shown.coverOf }; s.player = shown }
        hub.onItemChanged = { s.setSessionActivity(target(hub)); refresh(hub); drawCover(hub) }
        hub.serviceRunning = true
        hub.serviceStopping = false
        drawCover(hub)
        // The heart and the repeat mode can also be changed inside the app.
        scope.launch { App.get(this@PlaybackService).db.version.collect { refresh(hub) } }
        scope.launch { snapshotFlow { App.get(this@PlaybackService).prefs.repeat }.collect { refresh(hub) } }
    }

    private var last = emptyList<Any?>()

    private fun refresh(hub: PlayerHub) {
        // Once playback has stopped the service is on its way out, and touching the session would start it again, then crash the app.
        if (hub.current == null) return
        val now = listOf(hub.current, liked(hub), App.get(this).prefs.repeat)
        if (now == last) return
        last = now
        session?.setMediaButtonPreferences(buttons(hub))
    }

    private fun drawCover(hub: PlayerHub) {
        val m = hub.current ?: return
        if (shown.coverOf == m.key) return
        drawing?.cancel()
        drawing = scope.launch {
            val art = withContext(Dispatchers.IO) { runCatching { Cover.of(this@PlaybackService, m) }.getOrNull() }
            if (hub.current?.key == m.key) shown.show(m.key, art)
        }
    }

    private fun liked(hub: PlayerHub) = hub.current?.path?.let { it.isNotEmpty() && App.get(this).db.isFavorite(it) } ?: false

    /** Songs get a heart and close (X), videos get 10s back and close (X), live gets close (X). Android MediaStyle caps at 5 buttons. */
    private fun buttons(hub: PlayerHub): List<CommandButton> {
        fun button(icon: Int, name: String, command: String, slot: Int) = CommandButton.Builder(icon).setDisplayName(name).setSessionCommand(SessionCommand(command, Bundle.EMPTY)).setSlots(slot).build()
        val close = CommandButton.Builder(CommandButton.ICON_UNDEFINED).setCustomIconResId(R.drawable.ic_close).setDisplayName("Close").setSessionCommand(SessionCommand(CLOSE, Bundle.EMPTY)).setSlots(CommandButton.SLOT_FORWARD_SECONDARY).build()
        val m = hub.current ?: return emptyList()
        return when {
            m.live -> listOf(close)
            m.audio -> {
                val heart = liked(hub).let { button(if (it) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED, if (it) "Remove from Favorites" else "Add to Favorites", LIKE, CommandButton.SLOT_BACK_SECONDARY) }
                if (m.path.isNotEmpty()) listOf(heart, close) else {
                    val (icon, name) = when (App.get(this).prefs.repeat) {
                        Repeat.ALL -> CommandButton.ICON_REPEAT_ALL to "Repeat all"
                        Repeat.ONE -> CommandButton.ICON_REPEAT_ONE to "Repeat this one"
                        Repeat.SHUFFLE -> CommandButton.ICON_SHUFFLE_ON to "Shuffle"
                        else -> CommandButton.ICON_REPEAT_OFF to "Play in order"
                    }
                    listOf(button(icon, name, REPEAT, CommandButton.SLOT_BACK_SECONDARY), close)
                }
            }
            else -> listOf(button(CommandButton.ICON_SKIP_BACK_10, "Back 10 seconds", BACK, CommandButton.SLOT_BACK_SECONDARY), close)
        }
    }

    private inner class Commands(private val hub: PlayerHub) : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().apply { listOf(LIKE, REPEAT, BACK, FORWARD, CLOSE).forEach { add(SessionCommand(it, Bundle.EMPTY)) } }.build()).build()

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            val app = App.get(this@PlaybackService)
            when (command.customAction) {
                BACK -> hub.seekBy(-10_000)
                FORWARD -> hub.seekBy(10_000)
                REPEAT -> { app.prefs.repeat = CYCLE[(CYCLE.indexOf(app.prefs.repeat) + 1) % CYCLE.size]; refresh(hub) }
                LIKE -> hub.current?.path?.takeIf { it.isNotEmpty() }?.let { if (liked(hub)) app.db.removeFromPlaylist(Db.FAVORITES, listOf(it)) else app.db.addToPlaylist(Db.FAVORITES, listOf(it)); refresh(hub) }
                CLOSE -> { hub.stop(immediateService = true); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    /** Puts the extra buttons on the outside, and keeps previous, play and next in the small view. */
    private class Buttons(context: Context) : DefaultMediaNotificationProvider(context) {
        init { setSmallIcon(R.drawable.ic_note_play) }
        override fun getMediaButtons(session: MediaSession, playerCommands: Player.Commands, mediaButtonPreferences: ImmutableList<CommandButton>, showPauseButton: Boolean): ImmutableList<CommandButton> {
            // The standard row, without the extras, because it leaves some of them out.
            val main = super.getMediaButtons(session, playerCommands, ImmutableList.of(), showPauseButton)
            val extra = mediaButtonPreferences.filter { it.sessionCommand != null }
            if (extra.isEmpty()) return main
            val left = extra.filter { it.sessionCommand!!.customAction in setOf(LIKE, BACK) }
            main.forEachIndexed { i, b -> b.extras.putInt(COMMAND_KEY_COMPACT_VIEW_INDEX, i) }
            extra.forEach { it.extras.putInt(COMMAND_KEY_COMPACT_VIEW_INDEX, C.INDEX_UNSET) }
            return ImmutableList.copyOf(left + main + (extra - left.toSet()))
        }
    }

    private companion object {
        const val LIKE = "zplayer.like"
        const val REPEAT = "zplayer.repeat"
        const val BACK = "zplayer.back"
        const val FORWARD = "zplayer.forward"
        const val CLOSE = "zplayer.close"
        val CYCLE = listOf(Repeat.ORDER, Repeat.ALL, Repeat.ONE, Repeat.SHUFFLE)
    }

    /** Tapping the notification returns to the video, or to the app for music. */
    private fun target(hub: PlayerHub): PendingIntent {
        val to = if (hub.current?.audio == true) MainActivity::class.java else PlayerActivity::class.java
        // CLEAR_TOP goes back to the library already open rather than stacking a second one over the player.
        return PendingIntent.getActivity(this, 0, Intent(this, to).setAction("return").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** Casting needs the phone awake even while the video is paused, and only foreground services are left alone. */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) = super.onUpdateNotification(session, startInForegroundRequired || App.get(this).hub.tv != null)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    /** Swiping the app away stops it, unless something is playing in the background or another screen is still open. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val hub = App.get(this).hub
        hub.saveProgress()
        if (MainActivity.alive() != null || PlayerActivity.isAlive()) return
        if (!hub.player.playWhenReady && hub.tv == null) { hub.stop(immediateService = true); stopSelf() }
    }

    override fun onDestroy() {
        val hub = App.get(this).hub
        scope.cancel()
        hub.onPlayerSwapped = {}
        hub.onItemChanged = {}
        val activePlayback = hub.current != null && (hub.wantsPlay || PlayerActivity.isAlive())
        hub.serviceRunning = false
        hub.serviceStopping = false
        if (hub.current != null && !activePlayback) {
            hub.saveProgress()
            if (hub.tv == null) hub.player.pause()
        }
        session?.release() // the hub still owns the player, see SessionPlayer.handleRelease
        session = null
        if (activePlayback) hub.ensureService()
        super.onDestroy()
    }
}

/** Adds next and previous, which act on the app's own queue rather than the engine's single item. */
private class SessionPlayer(player: Player, private val hub: PlayerHub) : ForwardingSimpleBasePlayer(player) {
    /** What the notification and the lock screen show. The engines never see it, so it can arrive while something plays. */
    var cover: ByteArray? = null
    var coverOf: String? = null
    fun show(key: String, art: ByteArray?) { cover = art; coverOf = key; invalidateState() }

    override fun getState(): State {
        val s = super.getState()
        val m = hub.current
        val about = s.currentMetadata
        val look = if (m == null || about == null || s.timeline.isEmpty) null else about.buildUpon().apply { if (coverOf == m.key) cover?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) } }.build()
        return s.buildUpon().apply { if (look != null) setPlaylist(s.timeline, s.currentTracks, look) }.setAvailableCommands(s.availableCommands.buildUpon()
            .addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM).build()).build()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> hub.next()
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> hub.previous()
            else -> hub.seekTo(if (positionMs == C.TIME_UNSET) 0 else positionMs)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) hub.play() else hub.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()
}
