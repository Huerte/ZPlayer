// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer

/**
 * Reverb computed by the app, because the effect built into Android does nothing on many phones.
 * Eight echo loops per ear build the tail and four all-pass stages blur it, the classic Schroeder design.
 */
class Reverb : BaseAudioProcessor() {
    /** Room 0 to 1, damping 0 to 1, loudness of the echo, spread of the loop lengths. */
    private class Room(val size: Float, val damp: Float, val wet: Float, val scale: Float)

    @Volatile var preset = 0
    /** How many frames went through, so tests can tell it is in use. */
    @Volatile var frames = 0L; private set

    private class Comb(n: Int) {
        val buf = FloatArray(n); var i = 0; var low = 0f
        fun run(x: Float, back: Float, damp: Float): Float { val y = buf[i]; low = y * (1 - damp) + low * damp; if (low < 1e-15f && low > -1e-15f) low = 0f; buf[i] = x + low * back; if (++i == buf.size) i = 0; return y }
    }
    private class Pass(n: Int) {
        val buf = FloatArray(n); var i = 0
        fun run(x: Float): Float { val b = buf[i]; buf[i] = x + b * 0.5f; if (++i == buf.size) i = 0; return b - x }
    }

    private var combs = emptyArray<Array<Comb>>()
    private var passes = emptyArray<Array<Pass>>()
    private var built = -1
    private var rate = 0
    private var mix = 0f // fades in and out, so switching doesn't click

    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (f.encoding != C.ENCODING_PCM_16BIT || f.channelCount > 2) return AudioProcessor.AudioFormat.NOT_SET
        rate = f.sampleRate
        built = -1
        return f
    }

    private fun build(p: Int) {
        val r = ROOMS[p]!!
        val k = rate / 44100f * r.scale
        combs = Array(2) { ear -> Array(8) { Comb(((COMBS[it] + ear * 23) * k).toInt().coerceAtLeast(8)) } }
        passes = Array(2) { ear -> Array(4) { Pass(((PASSES[it] + ear * 23) * rate / 44100f).toInt().coerceAtLeast(8)) } }
        built = p
    }

    override fun queueInput(input: ByteBuffer) {
        val size = input.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        val channels = inputAudioFormat.channelCount
        frames += size / (2 * channels)
        val want = preset.coerceIn(ROOMS.indices)
        if (want == 0 && mix == 0f) { out.put(input); out.flip(); return }
        // A different room starts after the old one has faded.
        if (want != 0 && want != built && mix < 0.001f) build(want)
        val target = if (want == built && want != 0) 1f else 0f
        val step = 1f / (rate * 0.08f)
        val room = ROOMS[built.coerceAtLeast(1)]!!
        val back = 0.7f + room.size * 0.28f
        // Long echoes pile up, so they are fed in more quietly to sound equally loud.
        val level = 4f * kotlin.math.sqrt(1f - back * back)
        while (input.remaining() >= 2 * channels) {
            mix = if (mix < target) minOf(target, mix + step) else maxOf(target, mix - step)
            val l = input.short.toFloat()
            val r = if (channels == 2) input.short.toFloat() else l
            val x = (l + r) * 0.015f
            var a = 0f; var b = 0f
            for (c in combs[0]) a += c.run(x, back, room.damp)
            for (c in combs[1]) b += c.run(x, back, room.damp)
            for (c in passes[0]) a = c.run(a)
            for (c in passes[1]) b = c.run(b)
            val dry = 1f - 0.25f * mix
            val wet = room.wet * mix * level
            out.putShort(clip(l * dry + a * wet))
            if (channels == 2) out.putShort(clip(r * dry + b * wet))
        }
        if (mix == 0f) built = -1
        out.flip()
    }

    /** Rounds off the loudest peaks instead of cutting them, which would crackle. */
    private fun clip(v: Float): Short {
        val a = if (v < 0) -v else v
        if (a <= 24000f) return v.toInt().toShort()
        val soft = 24000f + 8700f * kotlin.math.tanh((a - 24000f) / 8700f)
        return (if (v < 0) -soft else soft).toInt().toShort()
    }
    override fun onFlush() { built = -1; if (mix > 0f) mix = 0f }
    override fun onReset() { combs = emptyArray(); passes = emptyArray(); built = -1; mix = 0f }

    private companion object {
        val COMBS = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        val PASSES = intArrayOf(556, 441, 341, 225)
        // In the order of Effects.REVERBS
        val ROOMS = arrayOf(null, Room(0.25f, 0.55f, 0.55f, 0.55f), Room(0.45f, 0.5f, 0.6f, 0.75f), Room(0.62f, 0.45f, 0.65f, 0.95f), Room(0.75f, 0.35f, 0.7f, 1.1f), Room(0.9f, 0.25f, 0.75f, 1.35f), Room(0.7f, 0.08f, 0.75f, 0.7f))
    }
}
