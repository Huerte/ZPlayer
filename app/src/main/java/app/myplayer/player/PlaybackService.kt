// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.player

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.myplayer.App
import app.myplayer.MainActivity
import app.myplayer.PlayerActivity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Keeps playback alive in the background and shows the media notification. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val hub = App.get(this).hub
        val s = MediaSession.Builder(this, SessionPlayer(hub.player, hub)).setSessionActivity(target(hub)).build()
        session = s
        addSession(s)
        hub.onPlayerSwapped = { s.player = SessionPlayer(it, hub) }
        hub.onItemChanged = { s.setSessionActivity(target(hub)) }
        hub.serviceRunning = true
    }

    /** Tapping the notification returns to the video, or to the app for music. */
    private fun target(hub: PlayerHub): PendingIntent {
        val to = if (hub.current?.audio == true) MainActivity::class.java else PlayerActivity::class.java
        return PendingIntent.getActivity(this, 0, Intent(this, to).setAction("return").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** Casting needs the phone awake even while the video is paused, and only foreground services are left alone. */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) = super.onUpdateNotification(session, startInForegroundRequired || App.get(this).hub.tv != null)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    /** Swiping the app away stops it, unless something is playing in the background. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val hub = App.get(this).hub
        hub.saveProgress()
        if (!hub.player.playWhenReady && hub.tv == null) { hub.stop(); stopSelf() }
    }

    override fun onDestroy() {
        val hub = App.get(this).hub
        hub.onPlayerSwapped = {}
        hub.onItemChanged = {}
        hub.serviceRunning = false
        hub.saveProgress()
        if (hub.tv == null) hub.player.pause()
        session?.release() // the hub still owns the player, see SessionPlayer.handleRelease
        session = null
        super.onDestroy()
    }
}

/** Adds next and previous, which act on the app's own queue rather than the engine's single item. */
private class SessionPlayer(player: Player, private val hub: PlayerHub) : ForwardingSimpleBasePlayer(player) {
    override fun getState(): State {
        val s = super.getState()
        return s.buildUpon().setAvailableCommands(s.availableCommands.buildUpon()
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
