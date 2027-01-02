// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import android.content.Context
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** Settings backed by SharedPreferences and readable from Compose, which redraws when one changes. */
class Prefs(context: Context) {
    val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private inner class Pref<T>(val key: String, load: () -> T, val save: (T) -> Unit) : ReadWriteProperty<Any?, T> {
        val state: MutableState<T> = mutableStateOf(load())
        override fun getValue(thisRef: Any?, property: KProperty<*>) = state.value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) { state.value = value; save(value) }
    }

    private fun bool(k: String, d: Boolean) = Pref(k, { sp.getBoolean(k, d) }) { sp.edit().putBoolean(k, it).apply() }
    private fun int(k: String, d: Int) = Pref(k, { sp.getInt(k, d) }) { sp.edit().putInt(k, it).apply() }
    private fun float(k: String, d: Float) = Pref(k, { sp.getFloat(k, d) }) { sp.edit().putFloat(k, it).apply() }
    private fun str(k: String, d: String) = Pref(k, { sp.getString(k, d)!! }) { sp.edit().putString(k, it).apply() }

    // Look
    var theme by int("theme", 0)            // index into ui.themes, or -1 for custom
    var customBg by int("customBg", 0)      // index into ui.customBacks
    var customAccent by int("customAccent", 0) // index into ui.customAccents
    var layout by int("layout", 0)          // 0 list, 1 grid, 2 full title
    var sort by int("sort", 1)              // 0 name, 1 date, 2 size, 3 length
    var sortDesc by bool("sortDesc", true)
    var listSort by int("listSort", 0)      // favorites and playlists: 0 date added, 1 name, 2 file date, 3 size, 4 length
    var listDesc by bool("listDesc", true)

    // Playback
    var softwareDecoder by bool("softwareDecoder", false)
    var resumeMode by int("resumeMode", 0)  // 0 continue, 1 ask, 2 start over
    var autoNext by bool("autoNext", true)
    var repeat by int("repeat", 0)          // see player.Repeat
    var rememberSpeed by bool("rememberSpeed", false)
    var speed by float("speed", 1f)
    var rememberRatio by bool("rememberRatio", true)
    var ratio by int("ratio", 0)
    var ratioOnTap by bool("ratioOnTap", true)
    var backgroundPlay by bool("backgroundPlay", false)
    var autoPip by bool("autoPip", false)
    var keepPlaying by bool("keepPlaying", true)        // Back shrinks a playing video instead of closing it
    var audioLanguage by str("audioLanguage", "")
    var subtitleLanguage by str("subtitleLanguage", "")
    var enhanceMode by int("enhanceMode", 0)            // 0 off, 1 crisp, 2 anime, 3 ultra crisp
    var enhanceStrength by float("enhanceStrength", 0.6f)
    var enhanceWarned by bool("enhanceWarned", false)

    // Controls
    var gestureBrightness by bool("gestureBrightness", true)
    var gestureVolume by bool("gestureVolume", true)
    var gestureSeek by bool("gestureSeek", true)
    var doubleTapSeek by bool("doubleTapSeek", true)
    var pinchZoom by bool("pinchZoom", true)
    var seekSeconds by int("seekSeconds", 10)
    var longPress by bool("longPress", true)
    var longPressSpeed by float("longPressSpeed", 2f)
    var longPressVibrate by bool("longPressVibrate", true)
    var rotation by int("rotation", 0)      // 0 by video, 1 sensor, 2 landscape, 3 portrait
    var landscapeFlip by bool("landscapeFlip", true)
    var rememberBrightness by bool("rememberBrightness", true)
    var brightness by float("brightness", -1f)
    var brightnessScaleFixed by bool("brightnessScaleFixed", false)
    var brightnessMaxSeen by int("brightnessMaxSeen", 255)
    var showStatus by bool("showStatus", true)
    var screenshotButton by bool("screenshotButton", true)
    var remainingTime by bool("remainingTime", false)

    // Subtitles
    var subSize by float("subSize", 20f)
    var subColor by int("subColor", 0xFFFFFFFF.toInt())
    var subPosition by float("subPosition", 0.04f)
    var subBackground by bool("subBackground", true)
    var subBackAlpha by float("subBackAlpha", 1f)
    var subBorder by float("subBorder", 0f)
    var subBold by bool("subBold", false)
    var subShadow by bool("subShadow", false)
    var subBuiltIn by bool("subBuiltIn", false)
    var subCharset by str("subCharset", "")
    var subFolder by str("subFolder", "")               // where the last subtitle file was opened from
    var downloadLanguages by str("downloadLanguages", "en")
    var subCheckLength by bool("subCheckLength", false)

    // Library
    var folderView by bool("folderView", false) // the home page: all videos or folders
    var showMusic by bool("showMusic", true)
    var showHidden by bool("showHidden", false)
    var showNoMedia by bool("showNoMedia", false)
    var saveHistory by bool("saveHistory", true)
    var minMusicSeconds by int("minMusicSeconds", 30)
    var hideVoiceNotes by bool("hideVoiceNotes", true)

    // Network streams
    var streamLists by str("streamLists", "[]")         // the user's own playlists, as JSON
    // Lyrics
    var lyrAll by bool("lyrAll", false)                // every line instead of karaoke
    var lyrColor by int("lyrColor", 0)                 // 0 follows the theme
    var lyrRest by int("lyrRest", -1)                  // the lines around it
    var lyrSize by float("lyrSize", 28f)
    var lyrFont by int("lyrFont", 0)
    var lyrBold by bool("lyrBold", true)
    var lyrItalic by bool("lyrItalic", false)
    var lyrCaps by bool("lyrCaps", false)
    var lyrAlign by int("lyrAlign", 1)                 // 0 left, 1 center, 2 right
    var lyrAround by int("lyrAround", 1)
    var lyrFade by float("lyrFade", 0.4f)
    var lyrGap by float("lyrGap", 1.3f)
    var lyrEffect by int("lyrEffect", 0)               // 0 none, 1 shadow, 2 glow
    var lyrDim by float("lyrDim", 0f)
    var movieYes by str("movieYes", "")                // files the user called a movie, or not, one per line
    var movieNo by str("movieNo", "")
    var streamFavorites by str("streamFavorites", "")   // addresses, one per line
    var streamSort by int("streamSort", 0)              // see ChannelsScreen (ALL tab)
    var ownStreamSort by int("ownStreamSort", 4)        // MINE tab: defaults to 4 (original M3U playlist sequence)
    var liveBufferSec by int("liveBufferSec", 15)       // live stream buffer in seconds: 5, 15, 30, 45
    var streamLinks by str("streamLinks", "")           // addresses typed in, newest first
    var epgUrl by str("epgUrl", "")                     // optional custom XMLTV guide URL
    var epgUseGmt by bool("epgUseGmt", false)           // false = phone local time, true = GMT/UTC

    // Casting
    var askSleep by bool("askSleep", true)              // offer to exempt the app from battery saving
    var tvAddress by str("tvAddress", "")               // last one typed in

    // Sound
    var eqOn by bool("eqOn", false)
    var eqPreset by int("eqPreset", 0)      // -1 custom
    var eqBands by str("eqBands", "")       // comma separated millibels
    var bass by int("bass", 0)
    var virtualizer by int("virtualizer", 0)
    var reverb by int("reverb", 0)

    // Private folder
    var pinHash by str("pinHash", "")
    var pinSalt by str("pinSalt", "")
    var pinFails by int("pinFails", 0)
    var pinLockedUntil by str("pinLockedUntil", "0")
    var fingerprint by bool("fingerprint", false)
}
