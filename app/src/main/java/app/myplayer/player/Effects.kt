// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.player

import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import app.myplayer.data.Prefs

/** Sound effects on the audio session both engines share. Phones lacking an effect simply go without it. */
class Effects(private val session: Int, private val prefs: Prefs) {
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private var virtual: Virtualizer? = null
    private var reverb: PresetReverb? = null
    /** The app's own reverb works inside Media3. VLC falls back to the phone's effect. */
    val room = Reverb()
    var phoneReverb = false
    private var loud: LoudnessEnhancer? = null
    private var boost = 0

    /** Band centres in Hz, and the allowed range in millibels. */
    var centers: List<Int> = emptyList(); private set
    var range: IntRange = -1500..1500; private set

    /** Lets the equalizer screen describe the bands before anything has played. */
    fun prepare() {
        if (eq != null) return
        eq = make { Equalizer(0, session) }?.also { e ->
            centers = (0 until e.numberOfBands).map { e.getCenterFreq(it.toShort()) / 1000 }
            range = e.bandLevelRange.let { it[0].toInt()..it[1].toInt() }
        }
    }

    private fun <T : AudioEffect> make(create: () -> T): T? = runCatching(create).getOrNull()

    fun bands(): List<Int> {
        val custom = prefs.eqBands.split(',').mapNotNull { it.toIntOrNull() }
        if (prefs.eqPreset < 0 && custom.size == centers.size) return custom
        val curve = PRESETS.getOrElse(prefs.eqPreset) { PRESETS[0] }.second
        return centers.map { hz -> shape(curve, hz).coerceIn(range) }
    }

    /** Reads a ten-point preset curve at any frequency, so presets work whatever bands the phone has. */
    private fun shape(curve: IntArray, hz: Int): Int {
        val x = (Math.log(hz / 31.25) / Math.log(2.0)).coerceIn(0.0, 9.0)
        val i = x.toInt().coerceAtMost(8)
        return ((curve[i] + (curve[i + 1] - curve[i]) * (x - i)) * 100).toInt()
    }

    fun apply() {
        room.preset = if (prefs.eqOn) prefs.reverb else 0
        if (prefs.eqOn) {
            prepare()
            eq?.run { bands().forEachIndexed { i, v -> runCatching { setBandLevel(i.toShort(), v.toShort()) } }; on(this, true) }
            bass = bass ?: make { BassBoost(0, session) }
            bass?.run { runCatching { setStrength(prefs.bass.toShort()) }; on(this, prefs.bass > 0) }
            virtual = virtual ?: make { Virtualizer(0, session) }
            virtual?.run { runCatching { setStrength(prefs.virtualizer.toShort()) }; on(this, prefs.virtualizer > 0) }
            if (phoneReverb && prefs.reverb > 0) reverb = reverb ?: make { PresetReverb(0, session) }
            reverb?.run { runCatching { preset = prefs.reverb.toShort() }; on(this, phoneReverb && prefs.reverb > 0) }
        } else listOfNotNull(eq, bass, virtual, reverb).forEach { on(it, false) }
        if (boost > 0) loud = loud ?: make { LoudnessEnhancer(session) }
        loud?.run { runCatching { setTargetGain(boost) }; on(this, boost > 0) }
    }

    /** 0 to 100 percent extra loudness. */
    fun setBoost(percent: Int) { boost = percent * 10; apply() }

    private fun on(e: AudioEffect, enabled: Boolean) { runCatching { e.enabled = enabled } }

    companion object {
        /** Levels in decibels at 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k and 16k Hz. */
        val PRESETS = listOf(
            "Normal" to intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            "Pop" to intArrayOf(-1, 0, 2, 4, 5, 4, 2, 0, -1, -1),
            "Rock" to intArrayOf(5, 4, 3, 1, -1, -1, 1, 3, 4, 5),
            "Jazz" to intArrayOf(4, 3, 1, 2, -1, -1, 0, 1, 3, 4),
            "Classical" to intArrayOf(4, 3, 3, 2, -1, -1, 0, 2, 3, 4),
            "Dance" to intArrayOf(6, 5, 3, 0, 0, -2, -1, 0, 3, 4),
            "Hip Hop" to intArrayOf(6, 5, 2, 3, -1, -1, 1, 0, 2, 3),
            "Heavy Metal" to intArrayOf(4, 3, 0, 3, 5, 3, 0, 3, 4, 4),
            "Techno" to intArrayOf(5, 4, 1, -2, -2, 0, 3, 5, 5, 4),
            "Folk" to intArrayOf(3, 2, 1, 0, 0, 1, 1, 2, 1, 0),
            "Vocal Boost" to intArrayOf(-3, -2, -1, 1, 4, 5, 4, 2, 0, -2),
        )
        val REVERBS = listOf("None", "Small Room", "Medium Room", "Large Room", "Medium Hall", "Large Hall", "Plate")
    }
}
