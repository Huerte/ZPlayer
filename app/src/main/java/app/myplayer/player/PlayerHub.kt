// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.player

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.DefaultHttpDataSource
import app.myplayer.cast.CastPlayer
import app.myplayer.cast.Device
import app.myplayer.cast.Embedded
import app.myplayer.cast.Finder
import app.myplayer.cast.GoogleTv
import app.myplayer.cast.Server
import app.myplayer.cast.TvStyle
import app.myplayer.cast.TvSubs
import app.myplayer.data.Db
import app.myplayer.data.Languages
import app.myplayer.data.Library
import app.myplayer.data.Media
import app.myplayer.data.Prefs
import app.myplayer.data.Progress
import app.myplayer.data.SubLine
import app.myplayer.data.Subtitles
import app.myplayer.data.Vault
import app.myplayer.sync.AutoSync
import app.myplayer.sync.Ear
import app.myplayer.sync.Timing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

object Repeat {
    const val ORDER = 0
    const val ALL = 1
    const val ONE = 2
    const val SHUFFLE = 3
    const val STOP = 4
    val names = listOf("Play in order", "Repeat all", "Repeat this one", "Shuffle", "Stop after this one")
}

/** [timing] is set when the lines were fitted to the video. [original] keeps them as they are in the file. */
class ExternalSub(val uri: String, val name: String, val lines: List<SubLine>, val original: List<SubLine> = lines, val timing: Timing? = null) { val longest = lines.maxOfOrNull { it.end - it.start } ?: 0L }

/** Owns the queue and both engines. All state is Compose state and all calls happen on the main thread. */
class PlayerHub(private val context: Context, private val prefs: Prefs, private val db: Db, private val library: Library, private val vault: Vault, private val scope: CoroutineScope) {
    private val session = context.getSystemService(AudioManager::class.java).generateAudioSessionId()
    private val delays = Delays()
    private val http = DefaultHttpDataSource.Factory()
    private val exo: androidx.media3.exoplayer.ExoPlayer by lazy { buildExo(context, delays, session, vault, http, effects.room).also { it.addListener(listener) } }
    private var vlcOrNull: VlcPlayer? = null
    private val vlc: VlcPlayer
        get() = vlcOrNull ?: VlcPlayer(context, session, vault).also { v ->
            vlcOrNull = v
            v.addListener(listener)
            v.onTracks = { if (onVlc && tv == null) readTracks() }
            v.onSize = { w, h -> if (onVlc) { videoWidth = w; videoHeight = h } }
        }
    val effects = Effects(session, prefs)

    var onVlc by mutableStateOf(false); private set
    /** The TV, while casting. It replaces the phone's engines. */
    var tv by mutableStateOf<CastPlayer?>(null); private set
    val player: Player get() = tv ?: if (onVlc) vlc else exo

    // Set by the service
    var onPlayerSwapped: (Player) -> Unit = {}
    var onItemChanged: () -> Unit = {}
    var serviceRunning = false
    var serviceStopping = false
    private var serviceStopJob: Job? = null
    /** Monotonic session counter so closing screens never pause or clobber a newly opened stream. */
    var playGeneration by mutableLongStateOf(0L); private set

    // What the screens show
    var queue by mutableStateOf<List<Media>>(emptyList()); private set
    var index by mutableIntStateOf(-1); private set
    val current get() = queue.getOrNull(index)
    var playing by mutableStateOf(false); private set
    var wantsPlay by mutableStateOf(false); private set
    var buffering by mutableStateOf(false); private set
    var ended by mutableStateOf(false); private set
    /** True once the current item has actually rendered or played, so unstarted loading spinners don't shrink into PiP. */
    var hasPlayed by mutableStateOf(false); private set
    var position by mutableLongStateOf(0L); private set
    var duration by mutableLongStateOf(0L); private set
    var videoWidth by mutableIntStateOf(0); private set
    var videoHeight by mutableIntStateOf(0); private set
    var videoFps by mutableStateOf(0f); private set
    private val enhancerCaps by lazy { DeviceEnhancerCaps.detect(context) }
    var enhancerDriverFailed by mutableStateOf(false); private set
    private var thermalStatus by mutableIntStateOf(0)
    private var powerSave by mutableStateOf(false)
    private var lastEnhanceKey = "0:0"
    private var lastThermalCheckAt = 0L
    private var lastDropCheckAt = 0L
    private var lastDroppedTotal = 0
    private var prevDropDelta = 0
    val enhanceMode get() = prefs.enhanceMode
    val enhanceStrength get() = prefs.enhanceStrength
    val enhancerStatus: EnhancerAvailability
        get() = EnhancerGuard.evaluate(
            caps = enhancerCaps,
            driverFailed = enhancerDriverFailed,
            thermalStatus = thermalStatus,
            powerSave = powerSave,
            casting = tv != null,
            onVlc = onVlc,
            isAudio = current?.audio == true,
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            videoFps = videoFps,
        )
    val enhancerActive get() = enhancerStatus.enabled && videoWidth > 0 && videoHeight > 0 && prefs.enhanceMode != EnhanceMode.OFF && !onVlc && tv == null
    var error by mutableStateOf<String?>(null); private set
    var speed by mutableStateOf(1f); private set
    var software by mutableStateOf(false); private set
    var audioTracks by mutableStateOf<List<Track>>(emptyList()); private set
    var textTracks by mutableStateOf<List<Track>>(emptyList()); private set
    var videoTiers by mutableStateOf<List<VideoTier>>(emptyList()); private set
    var pinnedQualityId by mutableStateOf<String?>(null); private set
    var castActiveTierIndex by mutableIntStateOf(-1); private set
    var cues by mutableStateOf<List<Cue>>(emptyList()); private set
    var external by mutableStateOf<ExternalSub?>(null); private set
    var externalLines by mutableStateOf<List<SubLine>>(emptyList()); private set
    /** Text subtitles from inside a video that VLC plays. The app draws them itself, so they follow the chosen look. */
    var inside by mutableStateOf<ExternalSub?>(null); private set
    private var subtitlesOff = false
    private var settle: Job? = null
    private var settled = false
    var subtitlesFound by mutableStateOf<List<File>>(emptyList()); private set
    var audioDelay by mutableLongStateOf(0L); private set
    var subtitleDelay by mutableLongStateOf(0L); private set
    var loopA by mutableLongStateOf(-1L); private set
    var loopB by mutableLongStateOf(-1L); private set
    var sleepAt by mutableLongStateOf(0L); private set
    var sleepAfterThis by mutableStateOf(false); private set
    var resumePrompt by mutableStateOf<Long?>(null); private set
    var resumedFrom by mutableStateOf<Long?>(null); private set
    var boost by mutableIntStateOf(0); private set
    var muted by mutableStateOf(false); private set
    /** The video sits in the floating window. */
    var floating by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)

    // Casting
    /** Name of the TV being connected to. */
    var connecting by mutableStateOf<String?>(null); private set
    /** False while a dropped connection is being repaired. */
    var tvLinked by mutableStateOf(false); private set
    var tvNote by mutableStateOf<String?>(null)
    var signalWeak by mutableStateOf(false); private set
    var reconnecting by mutableStateOf(false); private set
    var reconnectAttempt by mutableIntStateOf(0); private set
    val reconnectMax get() = if (aired || hasPlayed) 6 else 1
    private var joining: CastPlayer? = null
    private var server: Server? = null
    /** How far listening to the video has come, while a subtitle is being fitted to it. */
    var syncing by mutableStateOf<Float?>(null); private set
    private var syncJob: Job? = null
    private var delayBefore = 0L
    private val autoSync by lazy { AutoSync(context, Ear(context, dataSources(context, vault, DefaultHttpDataSource.Factory()), vault)) }
    private val embedded = Embedded(dataSources(context, vault, DefaultHttpDataSource.Factory()))
    private var reading: Job? = null
    private var subsPush: Job? = null
    private val wake = context.getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "zplayer:cast").apply { setReferenceCounted(false) }
    @Suppress("DEPRECATION")
    private val wifi = (context.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "zplayer:cast").apply { setReferenceCounted(false) }

    private var triedVlc = false
    private var chosenSubtitle = false
    private val shuffleHistory = ArrayDeque<Int>()
    private var lastSave = 0L
    private var ticker: Job? = null
    private var probe: Job? = null

    // A channel that was playing and drops is opened again, waiting longer each time.
    private var aired = false
    private var drops = 0
    private var steady = 0L
    private var again: Job? = null

    private fun reconnect(): Boolean {
        if (!isLive()) return false
        val limit = reconnectMax
        if (drops >= limit) return false
        // Fail-safe: if a manually pinned quality dropped mid-stream, revert to Auto so recovery can use any working tier.
        if (pinnedQualityId != null) pinnedQualityId = null
        drops++
        val wait = if (!aired && !hasPlayed) 600L else (1000L * (1 shl (drops - 1).coerceAtMost(4))).coerceAtMost(15_000L)
        val i = index
        val m = current
        val play = wantsPlay
        steady = 0
        error = null
        reconnecting = true
        reconnectAttempt = drops
        again?.cancel()
        again = scope.launch {
            delay(wait)
            if (index == i && current == m) open(i, from = 0, onlyVlc = onVlc, forceSoftware = software, start = play)
        }
        return true
    }

    /** Cancels backoff waiting and immediately tries the live stream again. */
    fun retryNow() {
        again?.cancel()
        reconnecting = false
        reconnectAttempt = 0
        retry()
    }

    private val listener = object : Player.Listener {
        override fun onEvents(p: Player, events: Player.Events) { if (p === player) sync() }
        override fun onPlayerError(e: PlaybackException) = failed(e)
        override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) finished() }
        override fun onTracksChanged(tracks: Tracks) { if (!onVlc && tv == null) { if (unsupported(tracks)) return; readTracks() } }
        override fun onVideoSizeChanged(s: VideoSize) {
            if (!onVlc && tv == null && s.width > 0) {
                videoWidth = (s.width * s.pixelWidthHeightRatio).toInt()
                videoHeight = s.height
                videoFps = exo.videoFormat?.frameRate?.takeIf { it > 0f } ?: 0f
                syncVideoEffects()
            }
        }
        override fun onCues(group: CueGroup) { if (!onVlc && tv == null) cues = group.cues }
    }

    /** A channel, or a link that turns out to be a broadcast. */
    fun isLive() = current?.live == true || (!onVlc && player.isCurrentMediaItemLive)

    private fun sync() {
        playing = player.isPlaying
        wantsPlay = player.playWhenReady
        buffering = player.playbackState == Player.STATE_BUFFERING
        ended = player.playbackState == Player.STATE_ENDED
        if (playing || (videoWidth > 0 && player.playbackState == Player.STATE_READY)) {
            hasPlayed = true
            if (reconnecting) { reconnecting = false; reconnectAttempt = 0 }
        }
        position = player.currentPosition
        duration = if (isLive()) 0 else player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: current?.duration ?: 0
    }

    // Queue

    fun play(list: List<Media>, at: Int) {
        saveProgress()
        queue = list
        shuffleHistory.clear()
        open(at)
    }

    /** Opens a link or a file handed over by another app without blocking the UI thread on slow ContentProviders. */
    fun playUri(uri: Uri, title: String? = null) {
        if (current?.uri == uri && player.playbackState != Player.STATE_IDLE) { play(); return }
        val fallbackName = title ?: uri.lastPathSegment?.substringAfterLast('/') ?: uri.toString()
        val path = if (uri.scheme == "file") uri.path.orEmpty() else ""
        val initialSize = if (uri.scheme == "file" && path.isNotEmpty()) runCatching { File(path).length() }.getOrDefault(0L) else 0L
        val webStream = uri.scheme == "http" || uri.scheme == "https"
        val cleanPath = uri.toString().substringBefore('?').substringBefore('#').lowercase()
        val likelyLive = webStream && (
            cleanPath.endsWith(".m3u8") || cleanPath.endsWith(".ts") || cleanPath.endsWith(".mpd") ||
                !Regex("""\.(mp4|m4v|mkv|webm|mov|avi|wmv|flv|mp3|m4a|aac|flac|ogg|opus|wav)$""").containsMatchIn(cleanPath)
            )
        val stableKey = if (uri.scheme == "content") uri.toString() else null
        play(listOf(Media(uri, path, fallbackName, initialSize, 0, System.currentTimeMillis(), false, customKey = stableKey, live = likelyLive)), 0)
        if (uri.scheme == "content") {
            val gen = playGeneration
            scope.launch {
                val resolved = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0) to c.getLong(1).coerceAtLeast(0L) else null
                        }
                    }.getOrNull()
                } ?: return@launch
                val cur = current
                if (playGeneration == gen && cur != null && cur.uri == uri) {
                    val updatedName = title ?: resolved.first?.takeIf { it.isNotBlank() } ?: cur.name
                    if (updatedName != cur.name || resolved.second != cur.size) {
                        queue = queue.mapIndexed { idx, item -> if (idx == index) item.copy(name = updatedName, size = resolved.second) else item }
                        onItemChanged()
                    }
                }
            }
        }
    }

    fun addToQueue(items: List<Media>, next: Boolean) {
        if (queue.isEmpty()) { play(items, 0); return }
        val fresh = items.filter { it !in queue }
        queue = if (next) queue.take(index + 1) + fresh + queue.drop(index + 1) else queue + fresh
    }

    fun removeFromQueue(i: Int) {
        if (i !in queue.indices || i == index) return
        queue = queue.filterIndexed { n, _ -> n != i }
        if (i < index) index--
        shuffleHistory.clear()
    }

    fun moveInQueue(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices || from == to) return
        val now = current
        queue = queue.toMutableList().apply { add(to, removeAt(from)) }
        index = queue.indexOf(now)
        shuffleHistory.clear()
    }

    /** Puts the queue in order. The current item keeps playing. */
    fun arrangeQueue(by: Comparator<Media>?) {
        val now = current ?: return
        queue = if (by != null) queue.sortedWith(by) else listOf(now) + (queue - now).shuffled()
        index = queue.indexOf(now)
        shuffleHistory.clear()
    }

    /** Drops files that were deleted or moved, stopping if one of them is playing. */
    fun forget(items: List<Media>) {
        val keys = items.map { it.path }.toSet()
        if (current?.path in keys) { stop(); return }
        val now = current ?: return
        queue = queue.filter { it.path !in keys }
        index = queue.indexOf(now)
        shuffleHistory.clear()
    }

    private fun open(i: Int, from: Long? = null, onlyVlc: Boolean = false, forceSoftware: Boolean? = null, start: Boolean = true) {
        val m = queue.getOrNull(i) ?: return
        playGeneration++
        serviceStopJob?.cancel()
        serviceStopJob = null
        val newItem = i != index || from == null
        index = i
        error = null
        signalWeak = false
        again?.cancel()
        cues = emptyList()
        externalLines = emptyList()
        inside = null; settled = false; settle?.cancel()
        if (newItem) {
            aired = false; drops = 0; steady = 0; hasPlayed = false
            reconnecting = false; reconnectAttempt = 0
            reading?.cancel()
            cancelSync()
            subtitlesOff = false
            triedVlc = false
            chosenSubtitle = false
            external = null
            subtitlesFound = emptyList()
            audioTracks = emptyList(); textTracks = emptyList()
            videoTiers = emptyList(); pinnedQualityId = null; castActiveTierIndex = -1
            videoWidth = m.width; videoHeight = m.height; videoFps = 0f
            lastDroppedTotal = 0; prevDropDelta = 0; lastDropCheckAt = 0L
            loopA = -1; loopB = -1
            setDelays(0, 0)
            resumePrompt = null; resumedFrom = null
            if (!prefs.rememberSpeed) speed = 1f else speed = prefs.speed
        }
        var at = from ?: 0
        var go = start
        if (from == null && !m.audio) {
            val saved = db.progress(m.key)
            val worth = saved != null && !m.live && !saved.finished && saved.position > 3000
            if (worth) when (prefs.resumeMode) {
                0 -> { at = saved!!.position; if (at > 10_000) resumedFrom = at }
                1 -> { at = saved!!.position; resumePrompt = at; go = false }
            }
        }
        val ext = m.name.substringAfterLast('.', "").lowercase()
        val useVlc = onlyVlc || (forceSoftware ?: prefs.softwareDecoder) || ext in VLC_ONLY || m.uri.scheme in VLC_SCHEMES
        val onTv = tv != null
        if (!onTv) {
            software = forceSoftware ?: prefs.softwareDecoder
            if (useVlc) triedVlc = true
            swap(useVlc)
        }
        val liveOffsetMs = prefs.liveBufferSec.coerceIn(4, 60) * 1000L
        if (onTv) Unit else if (useVlc) {
            vlc.software = software
            vlc.liveCachingMs = if (m.live) (prefs.liveBufferSec * 300).coerceIn(1500, 12_000) else 1500
            vlc.headers = m.headers
        }
        else http.setDefaultRequestProperties(m.headers.filterKeys { it != "User-Agent" }).setUserAgent(m.headers["User-Agent"])

        val item = MediaItem.Builder().setMediaId(m.key).setUri(m.uri).setMediaMetadata(
            about(m)
        )
            // Stays behind a broadcast by the user's chosen stability buffer so network dips don't stall playback.
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(liveOffsetMs).build()).build()
        // Every channel starts in Auto mode (clearOverrides) so ABR picks from the channel's real available tiers.
        if (!useVlc && !onTv) exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().clearOverrides()
            .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, external != null)
            .setPreferredAudioLanguages(*Languages.spellings(prefs.audioLanguage)).setPreferredTextLanguages(*Languages.spellings(prefs.subtitleLanguage)).build()
        refreshEnhancerEnvironment(force = true)
        syncVideoEffects()
        // Position 0 of a broadcast is the oldest part still online, about to vanish. No position means "now".
        if (at == 0L) player.setMediaItem(item) else player.setMediaItem(item, at)
        player.setPlaybackSpeed(speed)
        player.playWhenReady = go
        player.prepare()
        effects.phoneReverb = onVlc
        effects.apply()
        position = at
        duration = m.duration
        ensureService()
        startTicker()
        onItemChanged()
        if (newItem) findSubtitles(m)
        if (onTv) lookInside(m)
    }

    /** What the notification, the lock screen and the TV call it. "Artist_-_Song__Lyrics_(128k).mp3" becomes the song and who sings it. */
    private fun about(m: Media): MediaMetadata {
        val (title, artist) = when {
            m.uri.scheme == "vault" -> "Private video" to ""
            m.audio -> app.myplayer.data.LyricsStore.guess(m)
            m.live -> m.title to m.artist
            else -> m.title.replace('_', ' ').trim() to ""
        }
        return MediaMetadata.Builder().setTitle(title.ifEmpty { m.label }).setArtist(artist.ifEmpty { null }).setAlbumTitle(m.album.ifEmpty { null }).build()
    }

    private fun swap(toVlc: Boolean) {
        if (toVlc == onVlc) return
        player.stop()
        player.clearMediaItems()
        onVlc = toVlc
        player.volume = if (muted) 0f else 1f
        onPlayerSwapped(player)
    }

    fun ensureService() {
        serviceStopJob?.cancel()
        serviceStopJob = null
        // Refused only when the app is in the background, where the running service carries on.
        if (!serviceRunning || serviceStopping) {
            serviceStopping = false
            runCatching { context.startService(Intent(context, PlaybackService::class.java)) }
        }
    }

    // Failure handling

    /** Hands files over to VLC when Media3 can open them but has no decoder for the picture or the sound. */
    private fun unsupported(t: Tracks): Boolean {
        if (triedVlc || t.isEmpty) return false
        val noVideo = t.containsType(C.TRACK_TYPE_VIDEO) && !t.isTypeSupported(C.TRACK_TYPE_VIDEO)
        val noAudio = t.containsType(C.TRACK_TYPE_AUDIO) && !t.isTypeSupported(C.TRACK_TYPE_AUDIO)
        if (!noVideo && !noAudio) return false
        switchToVlc(software = false)
        return true
    }

    private fun switchToVlc(software: Boolean) {
        val at = player.currentPosition
        val i = index
        // Posted, because players may not be replaced inside their own callbacks.
        scope.launch { if (index == i && !triedVlc) open(i, from = at, onlyVlc = true, forceSoftware = software) }
    }

    private fun failed(e: PlaybackException) {
        val m = current ?: return
        // If a GPU shader fails to compile/run on this vendor driver, disable it for the session and keep playing smoothly.
        val effectFailure = e.errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED ||
            e.cause?.javaClass?.simpleName?.contains("VideoFrameProcessing") == true ||
            e.cause?.javaClass?.simpleName?.contains("GlException") == true
        if (effectFailure && !onVlc && tv == null && (prefs.enhanceMode != EnhanceMode.OFF || lastEnhanceKey != "0:0")) {
            enhancerDriverFailed = true
            prefs.enhanceMode = EnhanceMode.OFF
            syncVideoEffects(force = true)
            message = "Video enhancer isn't supported on this phone's graphics driver · Turned off"
            val at = if (isLive()) 0 else position
            scope.launch { if (current === m) open(index, from = at, onlyVlc = false, forceSoftware = false, start = wantsPlay) }
            return
        }
        // Fell too far behind a broadcast: jump back to the present.
        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && !onVlc && tv == null) { player.seekToDefaultPosition(); player.prepare(); return }
        if (reconnect()) return
        reconnecting = false; reconnectAttempt = 0; signalWeak = false
        val reason = missing(m, e)
        tv?.let {
            it.park()
            saveProgress()
            error = reason ?: if (m.live) "${it.name} can't reach this channel right now." else "${it.name} doesn't support this file's format. Stop casting to watch it on the phone, or try an MP4 version."
            return
        }
        if (reason == null && !triedVlc) { switchToVlc(software = e.errorCode in 4000..4999); return }
        if (reason == null && onVlc && !software) { val at = position; scope.launch { open(index, from = at, onlyVlc = true, forceSoftware = true) }; return }
        saveProgress()
        error = reason ?: if (m.live) "This channel isn't broadcasting right now." else "This video may be damaged, or its format isn't supported."
    }

    /** A specific explanation when the file or network is the problem, so no other engine could help. */
    private fun missing(m: Media, e: PlaybackException): String? {
        val scheme = m.uri.scheme
        if (m.path.isNotEmpty() && scheme != "vault" && !File(m.path).exists()) {
            val root = app.myplayer.data.FileOps.volumeRoot(m.path)
            return if (!root.exists()) "The storage device was removed. Reconnect it and try again." else "This file was moved or deleted."
        }
        if (e.cause is SecurityException || e.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION) return "This app isn't allowed to open the file."
        return when (e.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Couldn't connect. Check your internet connection and try again."
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> if (m.live) "This channel isn't broadcasting right now, or it isn't available in your country." else "The link has expired or doesn't contain a video."
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "Can't find this video. Was it moved or deleted?"
            else -> null
        }
    }

    fun retry() {
        again?.cancel()
        reconnecting = false
        reconnectAttempt = 0
        drops = 0
        if (current != null) open(index, from = if (aired || isLive()) 0 else position, onlyVlc = onVlc, forceSoftware = software)
    }

    /** Clears an item that failed to play without disconnecting an active TV cast session. */
    fun clearFailedItem() {
        again?.cancel()
        reconnecting = false
        reconnectAttempt = 0
        if (error == null) return
        if (tv == null) stop() else error = null
    }

    /** Stops the current item on the TV while keeping the TV cast connection ready for the next channel or video. */
    fun stopMedia() {
        if (tv == null) { stop(); return }
        playGeneration++
        if (hasPlayed || aired || (!isLive() && position > 0)) saveProgress()
        again?.cancel()
        reading?.cancel()
        cancelSync()
        reconnecting = false
        reconnectAttempt = 0
        signalWeak = false
        tvNote = null
        player.stop()
        player.clearMediaItems()
        queue = emptyList()
        index = -1
        error = null
        external = null
    }

    @JvmName("chooseSoftware") fun setSoftware(on: Boolean) {
        if (tv != null) { message = "The TV decodes the video itself."; return }
        if (current == null || (on == software && on == onVlc)) return
        saveProgress()
        triedVlc = on
        open(index, from = player.currentPosition, onlyVlc = on, forceSoftware = on)
    }

    // Transport

    fun play() { if (ended) seekTo(0); if (error != null) retry() else player.play() }
    fun pause() { player.pause(); saveProgress() }
    fun toggle() = if (player.playWhenReady && !ended) pause() else play()
    fun seekTo(ms: Long) { val to = ms.coerceIn(0, if (duration > 0) duration else Long.MAX_VALUE); position = to; player.seekTo(to); showLines() }
    fun seekBy(ms: Long) = seekTo(player.currentPosition + ms)
    /** Faster, less exact seeking while a finger drags. */
    fun setRate(r: Float) = player.setPlaybackSpeed(r)
    fun chooseSpeed(s: Float) { if (tv != null && s !in 0.5f..2f) message = "TVs only play from 0.5x to 2x."; speed = if (tv != null) s.coerceIn(0.5f, 2f) else s; prefs.speed = s; player.setPlaybackSpeed(s) }

    /** Active tier currently playing (either automatically chosen by ABR or manually pinned), or null when unknown. */
    val activeTier: VideoTier?
        get() = if (tv != null) {
            videoTiers.find { it.castIndex == castActiveTierIndex }
        } else {
            pinnedQualityId?.let { id -> videoTiers.find { it.id == id } }
                ?: videoTiers.find { it.selected }
                ?: videoTiers.find { it.height > 0 && it.height == videoHeight }
        }

    /** Active resolution height currently playing on phone or TV cast, or 0 when unknown. */
    val activeQualityHeight: Int
        get() = activeTier?.height?.takeIf { it > 0 } ?: videoHeight

    /** Short dynamic badge for the player bar, e.g. "Auto (480p)", "480p", or "Auto". */
    fun qualityBadge(): String {
        val pinned = pinnedQualityId?.let { id -> videoTiers.find { it.id == id } }
        if (pinned != null) return pinned.shortLabel
        // Single-quality stream: show its actual resolution once known, or Auto while probing.
        if (videoTiers.size <= 1) {
            val h = activeQualityHeight
            return if (h > 0 && videoTiers.isEmpty()) "Auto · ${h}p" else if (h > 0) "${h}p" else (videoTiers.firstOrNull()?.shortLabel ?: "Auto")
        }
        val current = activeTier?.shortLabel ?: activeQualityHeight.takeIf { it > 0 }?.let { "${it}p" }
        return if (current != null) "Auto ($current)" else "Auto"
    }

    /** Selects Auto (tier == null) or pins one of the channel's dynamically detected tiers, safely falling back to Auto if unavailable. */
    fun selectStreamQuality(tier: VideoTier?) {
        if (tier == null) {
            pinnedQualityId = null
            if (tv != null) {
                server?.setRelayQuality(-1)
            } else if (!onVlc) {
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                    .build()
            }
            return
        }
        if (tv != null) {
            if (tier.castIndex < 0) { selectStreamQuality(null); return }
            pinnedQualityId = tier.id
            castActiveTierIndex = tier.castIndex
            server?.setRelayQuality(tier.castIndex)
            return
        }
        if (onVlc) return
        val parts = tier.id.split(':')
        val g = parts.getOrNull(0)?.toIntOrNull()
        val t = parts.getOrNull(1)?.toIntOrNull()
        val group = if (g != null) exo.currentTracks.groups.getOrNull(g) else null
        if (group == null || t == null || t !in 0 until group.length || !group.isTrackSupported(t)) {
            // Manifest changed or track isn't supported: fall back cleanly to Auto instead of failing.
            selectStreamQuality(null)
            message = "That quality isn't available right now · Using Auto"
            return
        }
        pinnedQualityId = tier.id
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, t))
            .build()
    }

    /** Builds plain, easy-to-read quality names (no raw Mbps/kbps or "Option N") strictly from the current stream's real tiers. */
    private fun buildDynamicTiers(raw: List<VideoTier>): List<VideoTier> {
        if (raw.isEmpty()) return emptyList()
        val unique = raw.distinctBy {
            if (it.height > 0 || it.bitrate > 0) "${it.height}_${it.fps}_${it.bitrate / 50_000}" else it.id
        }.sortedWith(
            compareByDescending<VideoTier> { it.height }
                .thenByDescending { it.fps }
                .thenByDescending { it.bitrate },
        )
        val total = unique.size
        val heightCounts = unique.groupingBy { it.height }.eachCount()
        val fpsCountsAtHeight = unique.groupingBy { "${it.height}_${it.fps}" }.eachCount()
        val rankWord = { idx: Int ->
            when (total) {
                1 -> "Standard"
                2 -> listOf("High", "Low")[idx]
                3 -> listOf("High", "Medium", "Low")[idx]
                4 -> listOf("Highest", "High", "Medium", "Low")[idx]
                5 -> listOf("Highest", "High", "Medium", "Low", "Lowest")[idx]
                6 -> listOf("Highest", "Very High", "High", "Medium", "Low", "Lowest")[idx]
                7 -> listOf("Highest", "Very High", "High", "Medium", "Low", "Very Low", "Lowest")[idx]
                else -> when (idx) {
                    0 -> "Highest"
                    total - 1 -> "Lowest"
                    else -> {
                        val pos = idx.toFloat() / (total - 1)
                        val band = when {
                            pos < 0.34f -> "High"
                            pos < 0.67f -> "Medium"
                            else -> "Low"
                        }
                        "$band (${total - idx})"
                    }
                }
            }
        }
        return unique.mapIndexed { idx, item ->
            val h = item.height
            val fpsSuffix = if (item.fps >= 50) "${item.fps}" else ""
            val shortRes = when {
                h >= 2160 -> "4K"
                h > 0 -> "${h}p$fpsSuffix"
                else -> ""
            }
            val friendlyRes = when {
                h >= 2160 -> "4K"
                h >= 1080 -> "1080p HD"
                h >= 720 -> "720p HD"
                h >= 480 -> "480p"
                h > 0 -> "${h}p"
                else -> ""
            }
            val duplicateWithFps = h > 0 && (fpsCountsAtHeight["${h}_${item.fps}"] ?: 0) > 1
            val duplicateHeight = h > 0 && (heightCounts[h] ?: 0) > 1
            val short = when {
                shortRes.isNotEmpty() && duplicateWithFps -> {
                    val pos = unique.filter { it.height == h && it.fps == item.fps }.indexOf(item)
                    if (pos == 0) "$shortRes+" else shortRes
                }
                shortRes.isNotEmpty() -> shortRes
                else -> rankWord(idx)
            }
            val full = if (friendlyRes.isNotEmpty()) {
                val hint = when {
                    total <= 1 -> ""
                    idx == 0 -> "Highest"
                    idx == total - 1 -> "Lowest data"
                    duplicateWithFps || duplicateHeight -> {
                        val pos = unique.filter { it.height == h }.indexOf(item)
                        if (pos == 0) "Higher" else "Lower"
                    }
                    else -> ""
                }
                if (hint.isNotEmpty()) "$friendlyRes · $hint" else friendlyRes
            } else {
                val word = rankWord(idx)
                when {
                    total <= 1 -> word
                    idx == 0 -> "$word · Best picture"
                    idx == total - 1 -> "$word · Saves data"
                    else -> word
                }
            }
            item.copy(label = full, shortLabel = short)
        }
    }

    /** Updates live stream stability buffer and applies it to the active live broadcast if one is open. */
    fun setLiveBuffer(seconds: Int) {
        val clamped = seconds.coerceIn(4, 60)
        if (prefs.liveBufferSec == clamped) return
        prefs.liveBufferSec = clamped
        if (current != null && isLive()) {
            open(index, from = 0, onlyVlc = onVlc, forceSoftware = software, start = wantsPlay)
        }
    }

    /** Jumps back to the live broadcast edge after pausing or falling behind. */
    fun jumpToLive() {
        if (!isLive() || current == null) return
        if (tv != null || onVlc) {
            retryNow()
        } else {
            exo.seekToDefaultPosition()
            exo.play()
        }
    }

    fun answerResume(resume: Boolean) { resumePrompt = null; if (!resume) seekTo(0); player.play() }
    fun startOver() { resumedFrom = null; seekTo(0) }
    fun clearResumeHint() { resumedFrom = null }

    fun next(auto: Boolean = false) {
        saveProgress()
        val n = queue.size
        val to = when {
            n == 0 -> return
            prefs.repeat == Repeat.SHUFFLE && n > 1 -> {
                shuffleHistory.addLast(index)
                if (shuffleHistory.size >= n) shuffleHistory.clear()
                (queue.indices - shuffleHistory.toSet() - index).random()
            }
            index + 1 < n -> index + 1
            prefs.repeat == Repeat.ALL || (prefs.repeat == Repeat.SHUFFLE && auto) -> 0
            else -> { if (!auto) message = "No next item"; return }
        }
        open(to)
    }

    fun previous() {
        if (current?.audio == true && player.currentPosition > 5000) { seekTo(0); return }
        saveProgress()
        val to = shuffleHistory.removeLastOrNull() ?: (index - 1)
        when {
            to >= 0 -> open(to)
            prefs.repeat == Repeat.ALL -> open(queue.size - 1)
            else -> message = "No previous item"
        }
    }

    fun jump(i: Int) { if (i != index) { saveProgress(); open(i) } }

    private fun finished() {
        saveProgress()
        if (sleepAfterThis) { sleepAfterThis = false; player.pause(); return }
        // A broadcast has no end, so this is the connection closing.
        if (isLive()) {
            if (reconnect()) return
            reconnecting = false
            reconnectAttempt = 0
            tv?.park()
            error = "Connection to this channel was lost."
            return
        }
        // Posted, because the next item can't be opened inside the engine's own callback.
        when {
            prefs.repeat == Repeat.ONE -> scope.launch { seekTo(0); player.play() }
            prefs.repeat == Repeat.STOP || (!prefs.autoNext && current?.audio == false) -> Unit
            else -> scope.launch { next(auto = true) }
        }
    }

    fun stop(immediateService: Boolean = false) {
        val gen = ++playGeneration
        if (hasPlayed || aired || (!isLive() && position > 0)) saveProgress()
        again?.cancel()
        reconnecting = false
        reconnectAttempt = 0
        signalWeak = false
        ticker?.cancel()
        reading?.cancel()
        cancelSync()
        player.stop()
        cancelCast()
        if (tv != null) dropTv()
        player.clearMediaItems()
        queue = emptyList()
        index = -1
        error = null
        external = null
        sleepAt = 0
        serviceStopJob?.cancel()
        if (immediateService) {
            serviceStopJob = null
            if (serviceRunning) {
                serviceStopping = true
                context.stopService(Intent(context, PlaybackService::class.java))
            }
        } else {
            // Keep the MediaSession service warm briefly so Back -> tapping another channel avoids stop/start thrashing.
            serviceStopJob = scope.launch {
                delay(1500)
                if (playGeneration == gen && current == null && tv == null && connecting == null && serviceRunning) {
                    serviceStopping = true
                    context.stopService(Intent(context, PlaybackService::class.java))
                }
            }
        }
    }

    /** Turning the TV up also ends mute. */
    fun setTvLevel(v: Float) { val t = tv ?: return; if (muted && v > 0f) toggleMute(); t.setLevel(v) }
    fun toggleMute() { muted = !muted; player.volume = if (muted) 0f else 1f }
    @JvmName("chooseBoost") fun setBoost(percent: Int) { boost = percent; effects.setBoost(percent) }

    /** Sets the GPU shader enhancement mode (0=Off, 1=Crisp, 2=Anime, 3=Ultra Crisp). */
    fun setEnhanceMode(mode: Int) {
        val clean = EnhanceMode.clamp(mode)
        if (clean != EnhanceMode.OFF) {
            refreshEnhancerEnvironment(force = true)
            val status = enhancerStatus
            if (!status.enabled) {
                status.reason?.let { message = it }
                return
            }
        }
        prefs.enhanceMode = clean
        prevDropDelta = 0
        lastDroppedTotal = exo.videoDecoderCounters?.droppedBufferCount ?: 0
        lastDropCheckAt = SystemClock.elapsedRealtime()
        syncVideoEffects()
    }

    /** Adjusts sharpening intensity (0.2..1.0) without recreating the effect for tiny drags. */
    fun setEnhanceStrength(value: Float) {
        val clean = (Math.round(value.coerceIn(0.2f, 1.0f) * 20f) / 20f)
        if (prefs.enhanceStrength == clean) return
        prefs.enhanceStrength = clean
        syncVideoEffects()
    }

    private fun refreshEnhancerEnvironment(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastThermalCheckAt < 4_000L) return
        lastThermalCheckAt = now
        val nextThermal = EnhancerGuard.readThermalStatus(context)
        val nextSave = EnhancerGuard.isPowerSaveMode(context)
        val changed = nextThermal != thermalStatus || nextSave != powerSave
        thermalStatus = nextThermal
        powerSave = nextSave
        if (changed && prefs.enhanceMode != EnhanceMode.OFF) {
            if (nextThermal >= EnhancerGuard.THERMAL_DISABLE_LEVEL) {
                prefs.enhanceMode = EnhanceMode.OFF
                syncVideoEffects(force = true)
                message = "Phone got warm · Video enhancer turned off"
            } else if (nextSave) {
                syncVideoEffects(force = true)
                message = "Battery Saver is on · Video enhancer paused"
            }
        }
    }

    private fun syncVideoEffects(force: Boolean = false) {
        if (onVlc || tv != null) return
        val status = enhancerStatus
        // Wait until real video dimensions are known before spinning up the GL shader pipeline.
        val hasSize = videoWidth > 0 && videoHeight > 0
        val effectiveMode = if (status.enabled && hasSize) EnhanceMode.clamp(prefs.enhanceMode) else EnhanceMode.OFF
        val strengthStep = (prefs.enhanceStrength.coerceIn(0.2f, 1.0f) * 20f).toInt()
        val key = "$effectiveMode:$strengthStep"
        if (!force && key == lastEnhanceKey) return
        lastEnhanceKey = key
        val effectsList = if (effectiveMode == EnhanceMode.OFF) {
            emptyList()
        } else {
            listOf(VideoEnhanceEffect(effectiveMode, prefs.enhanceStrength))
        }
        val ok = runCatching { exo.setVideoEffects(effectsList) }.isSuccess
        if (!ok && effectiveMode != EnhanceMode.OFF) {
            enhancerDriverFailed = true
            prefs.enhanceMode = EnhanceMode.OFF
            lastEnhanceKey = "0:0"
            runCatching { exo.setVideoEffects(emptyList()) }
            message = "Video enhancer isn't supported on this phone · Turned off"
        }
    }

    private fun checkEnhancerHealth() {
        if (!enhancerActive) return
        refreshEnhancerEnvironment()
        if (!enhancerActive) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastDropCheckAt < 2_000L) return
        val dropped = exo.videoDecoderCounters?.droppedBufferCount ?: return
        if (lastDropCheckAt == 0L || dropped < lastDroppedTotal) {
            lastDropCheckAt = now
            lastDroppedTotal = dropped
            prevDropDelta = 0
            return
        }
        val delta = dropped - lastDroppedTotal
        lastDropCheckAt = now
        lastDroppedTotal = dropped
        if (EnhancerGuard.shouldDropForPerformance(delta, prevDropDelta, playing, buffering)) {
            prefs.enhanceMode = EnhanceMode.OFF
            syncVideoEffects(force = true)
            message = "Enhancer turned off to keep video smooth"
            prevDropDelta = 0
        } else {
            prevDropDelta = delta
        }
    }

    fun markLoop() { when { loopA < 0 -> loopA = position; loopB < 0 && position > loopA + 500 -> { loopB = position; seekTo(loopA) }; else -> { loopA = -1; loopB = -1 } } }
    fun clearLoop() { loopA = -1; loopB = -1 }
    fun setSleep(minutes: Int) { sleepAfterThis = false; sleepAt = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60_000L else 0 }
    fun sleepAtEnd() { sleepAt = 0; sleepAfterThis = true }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (true) {
                delay(150)
                if (player.isPlaying) {
                    position = player.currentPosition
                    if (duration <= 0) sync()
                    if (isLive()) {
                        aired = true
                        if (reconnecting) { reconnecting = false; reconnectAttempt = 0 }
                        steady += 150
                        if (steady > 20_000) drops = 0
                    }
                    if (loopB in 1..position) seekTo(loopA)
                    showLines()
                    if (SystemClock.elapsedRealtime() - lastSave > 5000) saveProgress()
                    checkEnhancerHealth()
                }
                if (sleepAt > 0 && SystemClock.elapsedRealtime() >= sleepAt) { sleepAt = 0; pause() }
            }
        }
    }

    fun saveProgress() {
        lastSave = SystemClock.elapsedRealtime()
        val m = current ?: return
        if (m.audio || !prefs.saveHistory || resumePrompt != null || player.playbackState == Player.STATE_IDLE) return
        val private = m.uri.scheme == "vault"
        val length = duration
        val at = if (isLive()) 0 else if (ended && length > 0) length else player.currentPosition
        val target = if (m.path.isNotEmpty() && !private) "file://${m.path}" else m.uri.toString()
        db.saveProgress(Progress(m.key, target, if (private) "" else m.name, at, length, System.currentTimeMillis(), m.audio))
    }

    // Tracks and subtitles

    private fun readTracks() {
        if (tv != null) return
        if (onVlc) {
            audioTracks = vlc.audioTracks(); textTracks = vlc.textTracks()
            inside?.let { i -> textTracks = textTracks.map { it.copy(selected = it.id == i.uri) } }
            // VLC reports its tracks one by one, so the choice waits until all are there.
            if (!settled) { settle?.cancel(); settle = scope.launch { delay(300); settled = true; chooseOnVlc() } }
            return
        }
        else {
            fun list(type: Int, word: String): List<Track> { var number = 0; return exo.currentTracks.groups.flatMapIndexed { g, group ->
                if (group.type != type) emptyList() else (0 until group.length).map { t ->
                    val f = group.getTrackFormat(t); number++
                    val language = f.language?.takeIf { it != "und" }?.let { Locale.forLanguageTag(it).displayLanguage }
                    val detail = listOfNotNull(f.label, language, if (type == C.TRACK_TYPE_AUDIO) when (f.channelCount) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1 surround"; 8 -> "7.1 surround"; else -> null } else null).distinct()
                    Track("$g:$t", (if (f.label == null && language == null) listOf("$word $number") + detail else detail).joinToString(" · "), f.language, group.isTrackSelected(t))
                }
            } }
            audioTracks = list(C.TRACK_TYPE_AUDIO, "Audio")
            textTracks = list(C.TRACK_TYPE_TEXT, "Subtitle")
            val m = current
            if (m != null && (m.uri.scheme == "http" || m.uri.scheme == "https")) {
                val rawTiers = exo.currentTracks.groups.flatMapIndexed { g, group ->
                    if (group.type != C.TRACK_TYPE_VIDEO) emptyList()
                    else (0 until group.length).filter { group.isTrackSupported(it) }.map { t ->
                        val f = group.getTrackFormat(t)
                        val fps = if (f.frameRate > 0f) Math.round(f.frameRate) else 0
                        VideoTier("$g:$t", "", "", f.height.coerceAtLeast(0), f.bitrate.coerceAtLeast(0).toLong(), fps, selected = group.isTrackSelected(t))
                    }
                }
                val built = buildDynamicTiers(rawTiers)
                videoTiers = built
                // If the stream refreshed its manifest and a previously pinned ID disappeared, fall back cleanly to Auto.
                if (pinnedQualityId != null && built.none { it.id == pinnedQualityId }) {
                    pinnedQualityId = null
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
                }
            } else {
                videoTiers = emptyList()
            }
        }
        if (tv != null) return
        // Show embedded subtitles by default unless a file was chosen.
        if (!chosenSubtitle && textTracks.isNotEmpty() && external == null) {
            chosenSubtitle = true
            if (textTracks.none { it.selected }) selectText(textTracks.first().id)
        } else if (external != null && textTracks.any { it.selected }) disableEmbedded()
    }

    /** The preferred languages, which VLC doesn't know about. */
    private fun chooseOnVlc() {
        if (!onVlc || tv != null) return
        if (prefs.audioLanguage.isNotEmpty() && audioTracks.none { it.selected && Languages.same(it.language, prefs.audioLanguage) }) audioTracks.firstOrNull { Languages.same(it.language, prefs.audioLanguage) }?.let { vlc.selectAudio(it.id) }
        if (external != null || subtitlesOff) { if (textTracks.any { it.selected }) vlc.selectText(null); return }
        val pick = textTracks.firstOrNull { Languages.same(it.language, prefs.subtitleLanguage) } ?: textTracks.firstOrNull { it.selected } ?: textTracks.firstOrNull() ?: return
        selectText(pick.id)
    }

    /** Reads the same subtitle from the file. Until that is done, or when it can't be, VLC shows it. */
    private fun drawInside(id: String) {
        val m = current ?: return
        if (prefs.subBuiltIn || m.live || m.uri.scheme !in listOf("file", "content", "vault")) return
        val at = textTracks.indexOfFirst { it.id == id }
        val name = textTracks.getOrNull(at)?.name ?: return
        val from = position
        reading = scope.launch {
            val job = coroutineContext[Job]!!
            fun use(lines: List<SubLine>) {
                if (current !== m || !onVlc || external != null || lines.isEmpty()) return
                inside = ExternalSub(id, name, lines)
                vlc.selectText(null); readTracks(); showLines()
            }
            val all = withContext(Dispatchers.IO) { runCatching {
                val found = embedded.list(m.uri)
                // With picture subtitles in between, the two lists don't line up.
                if (found.pictures || found.subs.size != textTracks.size) emptyList()
                else embedded.read(m.uri, found.subs[at].index, from, { !job.isActive }) { part -> scope.launch(Dispatchers.Main) { if (job.isActive) use(part) } }
            }.getOrDefault(emptyList()) }
            use(all)
        }
    }

    fun selectAudio(id: String) = if (tv != null) message = "The TV picks the sound track itself." else if (onVlc) vlc.selectAudio(id) else override(id, C.TRACK_TYPE_AUDIO)

    fun selectText(id: String?) {
        chosenSubtitle = true
        subtitlesOff = id == null
        reading?.cancel()
        if (tv != null && id != null) { readInside(id); return }
        external = null
        inside = null
        externalLines = emptyList()
        if (tv != null) { markInside(); pushSubtitles() } else if (id == null) disableEmbedded() else if (onVlc) { vlc.selectText(id); drawInside(id) } else override(id, C.TRACK_TYPE_TEXT)
        if (id == null) current?.let { db.saveSubtitle(it.key, "", 0) }
    }

    private fun disableEmbedded() {
        if (tv != null) Unit
        else if (onVlc) vlc.selectText(null)
        else exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        cues = emptyList()
    }

    private fun override(id: String, type: Int) {
        val (g, t) = id.split(':').map { it.toInt() }
        val group = exo.currentTracks.groups.getOrNull(g) ?: return
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, t)).build()
    }

    private fun findSubtitles(m: Media) {
        probe?.cancel()
        probe = scope.launch {
            val (saved, foundSidecars) = withContext(Dispatchers.IO) { db.subtitle(m.key) to sidecars(m) }
            if (current !== m) return@launch
            subtitlesFound = foundSidecars
            when {
                saved != null && saved.first.isEmpty() -> { chosenSubtitle = true; subtitlesOff = true; disableEmbedded() }
                saved != null && loadSubtitle(Uri.parse(saved.first), quiet = true) -> setDelays(audioDelay, saved.second)
                // Nothing chosen before, or that file is gone.
                subtitlesFound.isNotEmpty() -> {
                    val language = prefs.subtitleLanguage
                    val pick = subtitlesFound.firstOrNull { Languages.same(Languages.ofFile(it.name), language) } ?: subtitlesFound.first()
                    loadSubtitle(Uri.fromFile(pick), quiet = true, remember = false)
                }
            }
        }
    }

    /** Subtitle files that belong to this video: same name, beside it or in a Subs folder. */
    private fun sidecars(m: Media): List<File> {
        val downloaded = downloads(m).listFiles().orEmpty().sortedByDescending { it.lastModified() }
        if (m.audio || m.path.isEmpty() || m.uri.scheme == "vault") return downloaded
        val dir = File(m.path).parentFile ?: return emptyList()
        val same = m.title.lowercase()
        return downloaded + listOf(dir, File(dir, "Subs"), File(dir, "subs"), File(dir, "Subtitles")).distinctBy { it.path.lowercase() }
            .flatMap { it.listFiles().orEmpty().toList() }
            .filter { it.isFile && it.extension.lowercase() in Subtitles.extensions && it.extension != "txt" && it.name.lowercase().startsWith(same) }
            .distinctBy { it.path }.sortedBy { it.name.length }
    }

    /** Where subtitles downloaded for this video are kept. */
    private fun downloads(m: Media) = File(context.filesDir, "subtitles/" + java.util.UUID.nameUUIDFromBytes(m.key.toByteArray()))

    suspend fun saveDownload(name: String, language: String, bytes: ByteArray): Boolean {
        val m = current ?: return false
        val clean = name.replace(Regex("""[\\\\/:*?"<>|\p{Cntrl}]"""), "_").take(80)
        val file = withContext(Dispatchers.IO) { File(downloads(m).apply { mkdirs() }, "$clean.$language.srt").apply { writeBytes(bytes) } }
        subtitlesFound = withContext(Dispatchers.IO) { sidecars(m) }
        return loadSubtitle(Uri.fromFile(file))
    }

    suspend fun loadSubtitle(uri: Uri, quiet: Boolean = false, remember: Boolean = true): Boolean {
        val m = current ?: return false
        val name = if (uri.scheme == "file") File(uri.path!!).name else runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: "Subtitle"
        val lines = withContext(Dispatchers.IO) {
            runCatching {
                val input = if (uri.scheme == "file") File(uri.path!!).inputStream() else context.contentResolver.openInputStream(uri)!!
                val bytes = input.use { s ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(65536)
                    while (true) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > 20_000_000) error("Too large") }
                    out.toByteArray()
                }
                Subtitles.parse(bytes, name, prefs.subCharset)
            }.getOrDefault(emptyList())
        }
        val timing = if (lines.isEmpty() || !AutoSync.available) null else withContext(Dispatchers.IO) { autoSync.saved(m.key, lines) }
        if (current !== m) return false
        if (lines.isEmpty()) { if (!quiet) message = "This isn't a subtitle file the player can read."; return false }
        chosenSubtitle = true
        reading?.cancel()
        inside = null
        disableEmbedded()
        external = ExternalSub(uri.toString(), name, timing?.apply(lines) ?: lines, lines, timing)
        delayBefore = 0
        // The delay was meant for the subtitle before this one.
        if (timing != null) setDelays(audioDelay, 0)
        if (tv != null) { markInside(); pushSubtitles() }
        delaySave?.cancel()
        if (remember) db.saveSubtitle(m.key, uri.toString(), subtitleDelay)
        showLines()
        return true
    }

    private fun showLines() {
        val e = external ?: inside ?: return
        val now = Subtitles.at(e.lines, position - subtitleDelay, e.longest)
        if (now != externalLines) externalLines = now
    }

    // Fitting the subtitle to the speech

    /** Null when the subtitle can be fitted to this video, or else the reason why not. */
    fun whyNoSync(): String? {
        val m = current
        return when {
            m == null || external == null -> if (textTracks.any { it.selected }) "For subtitle files. This one is part of the video." else "Choose a subtitle first"
            !AutoSync.available -> "Not available on this phone"
            m.live || m.uri.scheme !in listOf("file", "content", "vault") -> "Only for videos on this phone"
            duration <= 0 -> "This video's length isn't known"
            else -> null
        }
    }

    /** Listens to the whole video while it plays on. Whichever subtitle is chosen by the end gets the new times. */
    @android.annotation.SuppressLint("WakelockTimeout")
    fun startSync() {
        val m = current ?: return
        if (syncing != null || whyNoSync() != null) return
        val length = duration
        syncing = 0f
        syncJob = scope.launch {
            val job = coroutineContext[Job]!!
            val awake = context.getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "zplayer:sync")
            try {
                awake.acquire(30 * 60_000L)
                val speech = withContext(Dispatchers.IO) { autoSync.hear(m.key, m.uri, length, { !job.isActive }) { f ->
                    if (f - (syncing ?: 1f) >= 0.01f) scope.launch(Dispatchers.Main) { if (job.isActive && f > (syncing ?: 1f)) syncing = f }
                } } ?: return@launch
                syncing = 1f
                while (true) {
                    val e = external ?: return@launch
                    val timing = withContext(Dispatchers.Default) { autoSync.fit(speech, e.original).also { autoSync.save(m.key, e.original, it) } }
                    if (current !== m) return@launch
                    // Another subtitle was chosen just now, so that one is fitted too.
                    if (external?.original !== e.original) continue
                    use(e, timing)
                    message = "Subtitle synced"
                    break
                }
            } catch (_: AutoSync.NoMatch) {
                message = "This subtitle doesn't match what is said in the video. Try another one."
            } catch (x: Exception) {
                if (x is kotlinx.coroutines.CancellationException) throw x
                message = "Couldn't listen to this video's sound."
            } finally {
                runCatching { awake.release() }
                if (syncJob === job) syncing = null
            }
        }
    }

    fun cancelSync() { syncJob?.cancel(); syncJob = null; syncing = null }

    /** Back to the times in the file, and to the delay from before. */
    fun undoSync() {
        val e = external ?: return
        val m = current ?: return
        if (e.timing == null) return
        scope.launch(Dispatchers.IO) { autoSync.forget(m.key, e.original) }
        use(e, null)
    }

    private fun use(e: ExternalSub, timing: Timing?) {
        val delay = if (timing == null) delayBefore else 0
        delayBefore = if (timing != null && e.timing == null) subtitleDelay else 0
        external = ExternalSub(e.uri, e.name, timing?.apply(e.original) ?: e.original, e.original, timing)
        setDelays(audioDelay, delay)
    }

    private var delaySave: Job? = null

    /** Milliseconds. Positive values make the sound or the subtitles later. */
    fun setDelays(audio: Long, subtitle: Long) {
        audioDelay = audio
        subtitleDelay = subtitle
        delays.audioUs = audio * 1000
        delays.subtitleUs = subtitle * 1000
        vlcOrNull?.setDelays(audio * 1000, subtitle * 1000)
        // Holding a button changes this many times a second, so only the last value is written.
        val e = external; val m = current
        if (e != null && m != null && !e.uri.startsWith(INSIDE)) { delaySave?.cancel(); delaySave = scope.launch { delay(250); db.saveSubtitle(m.key, e.uri, subtitle) } }
        showLines()
        pushSubtitles()
    }

    // Casting

    /** The video keeps playing here until the TV is ready to take over. */
    fun castTo(d: Device) {
        if (joining != null) cancelCast()
        if (tv != null) { val at = position; dropTv(); if (current != null) open(index, from = at) }
        val s = runCatching { Server(context, vault) }.getOrElse { message = "Casting couldn't start. Restart the app and try again."; return }
        val g = GoogleTv(d.name, d.host, d.port, s, Finder.route(context))
        lateinit var p: CastPlayer
        p = CastPlayer(
            g,
            {
                current?.let { m ->
                    videoTiers = emptyList(); pinnedQualityId = null; castActiveTierIndex = -1
                    s.share(
                        m,
                        m.live,
                        prefs.liveBufferSec.toDouble(),
                        { i, list, active, autoFallback ->
                            p.reportQualities(i) {
                                if (p === tv) {
                                    castActiveTierIndex = active
                                    if (autoFallback && pinnedQualityId != null) {
                                        pinnedQualityId = null
                                        message = "Selected quality was unstable · Switched to Auto"
                                    }
                                    val raw = list.mapIndexed { idx, q ->
                                        VideoTier("cast:$idx", "", "", q.height, q.bits, q.fps, idx)
                                    }
                                    videoTiers = buildDynamicTiers(raw)
                                }
                            }
                        },
                        { i, weak -> p.signalWeak(i, weak) { w -> if (p === tv) signalWeak = w } },
                    ) { i -> p.offAir(i) }
                }
            },
            ::tvSubtitles,
            { linked -> if (p === joining && linked) takeOver(p, s) else if (p === tv) tvLinked = linked },
            { remoteMuted -> if (p === tv && muted != remoteMuted) muted = remoteMuted },
        ) { reason ->
            message = reason
            if (p === joining) { cancelCast() } else if (p === tv) stopCasting()
        }
        joining = p
        connecting = d.name
        server?.takeIf { tv == null }?.close()
        server = s
        g.start(p)
    }

    fun cancelCast() { val p = joining ?: return; joining = null; connecting = null; p.leave(); if (tv == null) { server?.close(); server = null } }

    @android.annotation.SuppressLint("WakelockTimeout")
    private fun takeOver(p: CastPlayer, s: Server) {
        saveProgress()
        val at = if (current != null) player.currentPosition else 0
        // Choosing a TV means wanting to watch, even if the video was paused.
        val go = resumePrompt == null
        val inside = textTracks.indexOfFirst { it.selected }.takeIf { external == null && it >= 0 }
        val inTotal = textTracks.size
        val language = inside?.let { textTracks[it].language }
        this.inside = null; reading?.cancel()
        joining = null
        connecting = null
        player.stop()
        player.clearMediaItems()
        // The phone must keep serving the video with its screen off.
        runCatching { wake.acquire(); wifi.acquire() }
        tv = p
        server = s
        tvLinked = true
        wantedInside = inside?.let { Triple(it, inTotal, language) }
        p.addListener(listener)
        if (muted) p.volume = 0f
        onPlayerSwapped(p)
        cues = emptyList()
        if (current != null) open(index, from = at, start = go)
    }

    /** Back to the phone, paused at the same spot. */
    fun stopCasting() {
        if (tv == null) return
        val at = position
        saveProgress()
        dropTv()
        if (current != null) open(index, from = at, start = false)
    }

    private fun dropTv() {
        val p = tv ?: return
        reading?.cancel()
        subsPush?.cancel()
        p.removeListener(listener)
        p.leave()
        tv = null
        tvLinked = false
        tvNote = null
        signalWeak = false
        // Gives the goodbye a moment to reach the TV.
        val s = server
        server = null
        scope.launch { delay(500); s?.close() }
        runCatching { if (wake.isHeld) wake.release(); if (wifi.isHeld) wifi.release() }
        player.volume = if (muted) 0f else 1f
        textTracks = emptyList()
        onPlayerSwapped(player)
    }

    private fun tvSubtitles() = external?.let { TvSubs(it.lines, subtitleDelay, TvStyle(prefs.subSize / 20f, prefs.subColor, if (prefs.subBackground) prefs.subBackAlpha else 0f, prefs.subBorder > 0, prefs.subShadow, prefs.subBold, prefs.subPosition)) }

    private var lastSubsPush = 0L

    /** Throttled so dragging position or tapping delay updates the TV smoothly in real time without flooding slots. */
    fun pushSubtitles() {
        val p = tv ?: return
        subsPush?.cancel()
        val wait = (180L - (SystemClock.elapsedRealtime() - lastSubsPush)).coerceAtLeast(0L)
        subsPush = scope.launch {
            if (wait > 0) delay(wait)
            lastSubsPush = SystemClock.elapsedRealtime()
            p.refreshSubtitles()
        }
    }

    private var wantedInside: Triple<Int, Int, String?>? = null

    /** Lists the subtitles stored in the file, which the TV can't show by itself, and warns about sound it may not play. */
    private fun lookInside(m: Media) {
        reading?.cancel()
        tvNote = null
        audioTracks = emptyList()
        if (m.live || m.audio) return
        reading = scope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { embedded.list(m.uri) }.getOrNull() } ?: return@launch
            if (current !== m || tv == null) return@launch
            textTracks = found.subs.mapIndexed { i, s -> Track("$INSIDE${s.index}", listOfNotNull(s.name, s.language?.let { Locale.forLanguageTag(it).displayLanguage }).distinct().joinToString(" · ").ifEmpty { "Subtitle ${i + 1}" }, s.language, false) }
            markInside()
            tvNote = when (found.audio) {
                "audio/ac3", "audio/eac3", "audio/eac3-joc", "audio/ac4", "audio/true-hd" -> "This video has Dolby sound. If the TV stays silent, it doesn't support it."
                "audio/vnd.dts", "audio/vnd.dts.hd", "audio/vnd.dts.uhd;profile=p2" -> "This video has DTS sound, which most TVs play without audio."
                else -> null
            }
            val before = wantedInside
            wantedInside = null
            probe?.join()
            if (external != null || current !== m) return@launch
            val pick = when {
                textTracks.isEmpty() -> { if (before != null && found.pictures) message = "The subtitles inside this video are pictures, which the TV can't show. Try Online download."; null }
                before != null -> if (before.second == textTracks.size) textTracks[before.first] else textTracks.firstOrNull { it.language == before.third } ?: textTracks[0]
                !chosenSubtitle -> textTracks.firstOrNull { Languages.same(it.language, prefs.subtitleLanguage) } ?: textTracks[0]
                else -> null
            }
            if (pick != null) { chosenSubtitle = true; readInside(pick.id) }
        }
    }

    private fun markInside() { textTracks = textTracks.map { it.copy(selected = external?.uri == it.id) } }

    private fun readInside(id: String) {
        val m = current ?: return
        val t = textTracks.find { it.id == id } ?: return
        fun use(lines: List<SubLine>) {
            if (current !== m || lines.isEmpty()) return
            external = ExternalSub(id, t.name, lines)
            markInside(); showLines(); pushSubtitles()
        }
        reading = scope.launch {
            val job = coroutineContext[Job]!!
            val from = position
            val all = withContext(Dispatchers.IO) { runCatching { embedded.read(m.uri, id.removePrefix(INSIDE).toInt(), from, { !job.isActive }) { part -> scope.launch(Dispatchers.Main) { if (job.isActive) use(part) } } }.getOrDefault(emptyList()) }
            if (all.isEmpty()) { if (current === m) message = "Couldn't read this subtitle." } else use(all)
        }
    }

    // Views

    fun attach(host: VideoHost) {
        if (tv != null) return
        if (onVlc) vlc.attach(host.video) else exo.setVideoTextureView(host.video)
    }

    fun detach(host: VideoHost) {
        vlcOrNull?.detach(host.video)
        if (!onVlc) exo.clearVideoTextureView(host.video)
    }

    fun setWindow(w: Int, h: Int) { vlcOrNull?.setWindow(w, h) }

    private companion object {
        const val INSIDE = "inside:"
        val VLC_ONLY = setOf("wmv", "asf", "rm", "rmvb", "divx", "wtv", "mxf", "dv", "amv", "vob")
        val VLC_SCHEMES = setOf("rtmp", "rtmps", "mms", "mmsh", "mmst", "ftp", "smb", "udp", "rtp")
    }
}
