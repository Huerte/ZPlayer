// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer

import app.myplayer.player.DeviceEnhancerCaps
import app.myplayer.player.EnhancerGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnhanceGuardTest {
    private val capable = DeviceEnhancerCaps(
        glesMajorVersion = 3,
        isLowRamDevice = false,
        totalRamBytes = 6_000_000_000L,
    )

    private fun check(
        caps: DeviceEnhancerCaps = capable,
        driverFailed: Boolean = false,
        thermalStatus: Int = 0,
        powerSave: Boolean = false,
        casting: Boolean = false,
        onVlc: Boolean = false,
        isAudio: Boolean = false,
        w: Int = 1280,
        h: Int = 720,
        fps: Float = 24f,
    ) = EnhancerGuard.evaluate(caps, driverFailed, thermalStatus, powerSave, casting, onVlc, isAudio, w, h, fps)

    @Test fun disablesOnOldGles() {
        val r = check(caps = capable.copy(glesMajorVersion = 2))
        assertFalse(r.enabled)
        assertTrue(r.hardUnsupported)
        assertNotNull(r.reason)
    }

    @Test fun disablesOnLowRam() {
        assertFalse(check(caps = capable.copy(isLowRamDevice = true)).enabled)
        assertFalse(check(caps = capable.copy(totalRamBytes = 1_800_000_000L)).enabled)
    }

    @Test fun disablesOnDriverFailureAndThermal() {
        assertFalse(check(driverFailed = true).enabled)
        assertFalse(check(thermalStatus = EnhancerGuard.THERMAL_DISABLE_LEVEL).enabled)
        val warm = check(thermalStatus = EnhancerGuard.THERMAL_WARN_LEVEL)
        assertTrue(warm.enabled)
        assertTrue(warm.warning!!.contains("warm", ignoreCase = true))
    }

    @Test fun disablesForCastAudioVlc4kAndHighFps() {
        assertFalse(check(casting = true).enabled)
        assertFalse(check(isAudio = true).enabled)
        assertFalse(check(onVlc = true).enabled)
        assertFalse(check(w = 3840, h = 2160).enabled)
        assertFalse(check(w = 2560, h = 1440, fps = 60f).enabled)
        assertFalse(check(w = 256, h = 144).enabled)
        assertFalse(check(w = 144, h = 256).enabled)
        assertFalse(check(powerSave = true).enabled)
    }

    @Test fun enablesForStandardVideoWithBatteryWarning() {
        val normal = check(w = 1920, h = 1080, fps = 30f)
        assertTrue(normal.enabled)
        assertTrue(normal.warning!!.contains("battery", ignoreCase = true))
        val pending = check(w = 0, h = 0)
        assertTrue(pending.enabled)
        assertTrue(pending.warning!!.contains("Waiting for video size", ignoreCase = true))
    }

    @Test fun droppedFrameGuardRequiresSustainedDropsDuringPlayback() {
        assertFalse(EnhancerGuard.shouldDropForPerformance(20, 5, isPlaying = true, isBuffering = false))
        assertFalse(EnhancerGuard.shouldDropForPerformance(20, 20, isPlaying = false, isBuffering = false))
        assertFalse(EnhancerGuard.shouldDropForPerformance(20, 20, isPlaying = true, isBuffering = true))
        assertTrue(EnhancerGuard.shouldDropForPerformance(14, 15, isPlaying = true, isBuffering = false))
        assertEquals(false, EnhancerGuard.shouldDropForPerformance(10, 10, isPlaying = true, isBuffering = false))
    }
}

