// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.myplayer.data.Channels
import app.myplayer.data.Db
import app.myplayer.data.FileOps
import app.myplayer.data.Library
import app.myplayer.data.Media
import app.myplayer.data.Prefs
import app.myplayer.data.Vault
import app.myplayer.player.PlayerHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val prefs by lazy { Prefs(this) }
    val db by lazy { Db(this) }
    val library by lazy { Library(this, prefs, scope) }
    val files by lazy { FileOps(this, db, library) }
    val vault by lazy { Vault(this, prefs, library) }
    val channels by lazy { Channels(this, prefs, scope) }
    val epg by lazy { app.myplayer.data.EpgStore(this, prefs, channels, scope) }
    val lyrics by lazy { app.myplayer.data.LyricsStore(this) }
    val movies by lazy { app.myplayer.data.Movies(prefs) }
    var lyricsVersion by mutableStateOf(0)
    val hub by lazy { PlayerHub(this, prefs, db, library, vault, scope) }

    /** A long job shown over the app: what it is and how far along. */
    var work by mutableStateOf<Pair<String, Float>?>(null)
    /** Single-slot in-app toast message; replaces immediately on rapid clicks so messages never queue up. */
    var notice by mutableStateOf<String?>(null); private set
    var noticeActionLabel by mutableStateOf<String?>(null); private set
    private var noticeAction: (() -> Unit)? = null
    private var noticeJob: kotlinx.coroutines.Job? = null
    private var sysToast: Toast? = null
    var vaultOpen by mutableStateOf(false)
    var vaultVersion by mutableStateOf(0)
    private var visible = 0
    private var watching = 0

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { visible++; if (a is PlayerActivity) watching++ }
            // Leaving the app closes the private folder.
            override fun onActivityStopped(a: Activity) { if (a is PlayerActivity) watching--; if (--visible == 0 && !a.isChangingConfigurations) vaultOpen = false }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityResumed(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
        scope.launch(Dispatchers.IO) {
            runCatching { db.warm() }
            runCatching { files.purgeOldTrash() }
        }
        // Thumbnails are made ahead of time, so the lists don't have to wait for them.
        scope.launch {
            library.loads.collectLatest {
                val videos = library.videos.value.orEmpty()
                if (videos.isEmpty()) return@collectLatest
                withContext(Dispatchers.IO) { app.myplayer.data.Thumbs.prune(this@App, videos + library.music.value.orEmpty()) }
                app.myplayer.data.Thumbs.warm(this@App, videos) { watching > 0 }
            }
        }
    }

    fun toast(s: String) = toast(s, null, null)

    fun toast(s: String, actionLabel: String?, onAction: (() -> Unit)?) {
        scope.launch {
            if (visible > 0) {
                sysToast?.cancel()
                noticeJob?.cancel()
                notice = s
                noticeActionLabel = actionLabel
                noticeAction = onAction
                val duration = when {
                    actionLabel != null -> 4200L
                    s.length > 44 -> 2600L
                    else -> 1700L
                }
                noticeJob = scope.launch {
                    kotlinx.coroutines.delay(duration)
                    notice = null
                    noticeActionLabel = null
                    noticeAction = null
                }
            } else {
                sysToast?.cancel()
                sysToast = Toast.makeText(this@App, s, Toast.LENGTH_SHORT).also { it.show() }
            }
        }
    }

    fun triggerNoticeAction() {
        val act = noticeAction
        noticeJob?.cancel()
        notice = null
        noticeActionLabel = null
        noticeAction = null
        act?.invoke()
    }

    /** Runs a file job off the main thread and reports a problem if there was one. */
    fun run(done: String? = null, job: () -> String?) = scope.launch {
        val problem = withContext(Dispatchers.IO) { runCatching(job).getOrElse { it.message ?: "Something went wrong." } }
        (problem ?: done)?.let(::toast)
    }

    fun trash(items: List<Media>) { hub.forget(items); run("Moved to Trash") { files.trash(items) } }

    /** Moves files in or out of the private folder one by one. Uses the app scope so leaving the screen doesn't stop it. */
    fun vaultMove(items: List<Media>, lock: Boolean) {
        if (work != null) return
        hub.forget(items)
        scope.launch {
            var failed: String? = null
            var ok = 0
            items.forEachIndexed { i, m ->
                val label = (if (lock) "Locking" else "Unlocking") + if (items.size > 1) " ${i + 1} of ${items.size}" else ""
                work = label to 0f
                var shown = 0f
                val report = { f: Float -> if (f - shown > 0.01f) { shown = f; scope.launch(Dispatchers.Main) { if (work != null) work = label to f }; Unit } }
                val problem = withContext(Dispatchers.IO) { if (lock) vault.lock(m, report) else vault.unlock(m, report) }
                if (problem == null) ok++ else failed = problem
            }
            work = null
            vaultVersion++
            toast(failed ?: "$ok ${if (ok == 1) "video" else "videos"} ${if (lock) "locked" else "unlocked"}")
        }
    }

    companion object {
        fun get(c: Context) = c.applicationContext as App
        /** Only for tests: shows the screens as they look on a phone set to this text size. */
        var textScale = 0f
        fun scaled(c: Context): Context = if (textScale == 0f) c else c.createConfigurationContext(android.content.res.Configuration(c.resources.configuration).apply { fontScale = textScale })
    }
}
