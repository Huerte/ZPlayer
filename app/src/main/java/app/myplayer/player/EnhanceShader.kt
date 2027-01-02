// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.player

import android.app.ActivityManager
import android.content.Context
import android.opengl.GLES20
import android.os.Build
import android.os.PowerManager
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.io.IOException

/** Real-time GPU shader modes that improve perceived sharpness and line clarity without bundling libmpv. */
object EnhanceMode {
    const val OFF = 0
    const val CRISP = 1   // Contrast Adaptive Sharpening + light deband (movies, series, live TV)
    const val ANIME = 2   // Line-art edge reconstruction + anti-halo sharpening (anime, cartoons)
    const val STRONG = 3  // Higher-strength CAS + deband for very soft 360p-720p streams

    val names = listOf(
        "Off",
        "Crisp (Movies & Live)",
        "Anime (Line Art)",
        "Ultra Crisp",
    )

    val descriptions = listOf(
        "Original picture, lowest battery use",
        "Sharpens faces, textures, and dark gradients without white halos",
        "Reconstructs and cleans drawn outlines for anime and 2D animation",
        "Stronger sharpening for soft 360p to 720p videos (uses more battery)",
    )

    fun clamp(mode: Int): Int = mode.coerceIn(OFF, STRONG)
}

/** Describes whether the GPU shader enhancer can run right now and why it may be disabled. */
data class EnhancerAvailability(
    val enabled: Boolean,
    val reason: String? = null,
    val warning: String? = null,
    val hardUnsupported: Boolean = false,
)

/** Snapshot of device hardware facts, queried once per process so UI recompositions stay instant. */
data class DeviceEnhancerCaps(
    val glesMajorVersion: Int,
    val isLowRamDevice: Boolean,
    val totalRamBytes: Long,
) {
    companion object {
        const val MIN_GLES_MAJOR = 3
        const val MIN_RAM_BYTES = 2_400_000_000L // ~2.4 GB usable reported RAM (covers 3 GB+ phones)

        fun detect(context: Context): DeviceEnhancerCaps {
            val am = context.getSystemService(ActivityManager::class.java)
            val glVersion = runCatching { am?.deviceConfigurationInfo?.reqGlEsVersion ?: 0x00020000 }.getOrDefault(0x00020000)
            val glesMajor = glVersion ushr 16
            val lowRam = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)
            val memBytes = runCatching {
                ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }.totalMem
            }.getOrDefault(0L)
            return DeviceEnhancerCaps(glesMajor, lowRam, memBytes)
        }
    }
}

/** Pure, testable rules engine deciding whether the GPU enhancer should be clickable or auto-disabled. */
object EnhancerGuard {
    const val THERMAL_DISABLE_LEVEL = 3 // PowerManager.THERMAL_STATUS_SEVERE
    const val THERMAL_WARN_LEVEL = 2    // PowerManager.THERMAL_STATUS_MODERATE

    fun readThermalStatus(context: Context): Int {
        if (Build.VERSION.SDK_INT < 29) return 0
        return runCatching {
            context.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: 0
        }.getOrDefault(0)
    }

    fun isPowerSaveMode(context: Context): Boolean = runCatching {
        context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    }.getOrDefault(false)

    /**
     * Evaluates hardware, thermal state, decoder, cast state, and source video specs.
     * When [EnhancerAvailability.enabled] is false, the UI locks the options and shows [EnhancerAvailability.reason].
     */
    fun evaluate(
        caps: DeviceEnhancerCaps,
        driverFailed: Boolean,
        thermalStatus: Int,
        powerSave: Boolean,
        casting: Boolean,
        onVlc: Boolean,
        isAudio: Boolean,
        videoWidth: Int,
        videoHeight: Int,
        videoFps: Float = 0f,
    ): EnhancerAvailability {
        if (caps.glesMajorVersion < DeviceEnhancerCaps.MIN_GLES_MAJOR) {
            return EnhancerAvailability(
                enabled = false,
                reason = "Disabled: this phone's GPU does not support OpenGL ES 3.0.",
                hardUnsupported = true,
            )
        }
        if (caps.isLowRamDevice || (caps.totalRamBytes > 0L && caps.totalRamBytes < DeviceEnhancerCaps.MIN_RAM_BYTES)) {
            return EnhancerAvailability(
                enabled = false,
                reason = "Disabled on low-memory devices to prevent lag and overheating.",
                hardUnsupported = true,
            )
        }
        if (driverFailed) {
            return EnhancerAvailability(
                enabled = false,
                reason = "Disabled because this phone's graphics driver reported an error.",
                hardUnsupported = true,
            )
        }
        if (thermalStatus >= THERMAL_DISABLE_LEVEL) {
            return EnhancerAvailability(
                enabled = false,
                reason = "Temporarily disabled while the phone is hot. Let it cool down first.",
            )
        }
        if (powerSave) {
            return EnhancerAvailability(
                enabled = false,
                reason = "Turned off while Battery Saver is on.",
            )
        }
        if (casting) {
            return EnhancerAvailability(
                enabled = false,
                reason = "Not available while casting. The TV decodes the picture itself.",
            )
        }
        if (isAudio) {
            return EnhancerAvailability(
                enabled = false,
                reason = "Only available for video playback.",
            )
        }
        if (onVlc) {
            return EnhancerAvailability(
                enabled = false,
                reason = "Not available with software / VLC decoder. Switch to HW Decoder to enable.",
            )
        }
        val minDim = minOf(videoWidth, videoHeight)
        if (videoWidth > 0 && videoHeight > 0 && minDim < 240) {
            return EnhancerAvailability(
                enabled = false,
                reason = "Video resolution is too low (${videoWidth}x${videoHeight}) for enhancement to help.",
            )
        }
        if (videoWidth >= 3840 || videoHeight >= 2160) {
            return EnhancerAvailability(
                enabled = false,
                reason = "This video is already 4K resolution, so enhancement is turned off.",
            )
        }
        if (videoHeight >= 1440 && videoFps >= 50f) {
            return EnhancerAvailability(
                enabled = false,
                reason = "Turned off for high-resolution 60fps video to keep playback smooth.",
            )
        }
        val warning = when {
            thermalStatus >= THERMAL_WARN_LEVEL -> "Phone is getting warm. Higher battery and heat usage."
            videoWidth <= 0 || videoHeight <= 0 -> "Waiting for video size before applying enhancement."
            else -> "Uses extra GPU power, higher battery drain, and may warm the phone."
        }
        return EnhancerAvailability(enabled = true, warning = warning)
    }

    /** True when the given frame drop rate indicates the GPU cannot keep up with the shader in real time. */
    fun shouldDropForPerformance(droppedDelta: Int, prevDroppedDelta: Int, isPlaying: Boolean, isBuffering: Boolean): Boolean {
        if (!isPlaying || isBuffering) return false
        return droppedDelta >= 14 && prevDroppedDelta >= 14
    }
}

/**
 * Media3 [GlEffect] running single-pass GLSL enhancement shaders directly on hardware-decoded video frames.
 * Zero extra native libraries, zero per-frame allocations, safe GL cleanup on release.
 */
class VideoEnhanceEffect(
    val mode: Int,
    val strength: Float,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return EnhanceShaderProgram(EnhanceMode.clamp(mode), strength.coerceIn(0.2f, 1.0f), useHdr)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VideoEnhanceEffect) return false
        return mode == other.mode && kotlin.math.abs(strength - other.strength) < 0.01f
    }

    override fun hashCode(): Int = 31 * mode + (strength * 100f).toInt()
}

private class EnhanceShaderProgram(
    private val mode: Int,
    private val strength: Float,
    useHdr: Boolean,
) : BaseGlShaderProgram(useHdr, 1) {
    private val program: GlProgram
    private var texelW = 1f / 1280f
    private var texelH = 1f / 720f

    init {
        val fragment = when (mode) {
            EnhanceMode.ANIME -> ANIME_FRAGMENT_SHADER
            EnhanceMode.STRONG -> CRISP_FRAGMENT_SHADER
            else -> CRISP_FRAGMENT_SHADER
        }
        try {
            program = GlProgram(VERTEX_SHADER, fragment)
        } catch (e: IOException) {
            throw androidx.media3.common.VideoFrameProcessingException(e)
        } catch (e: GlUtil.GlException) {
            throw androidx.media3.common.VideoFrameProcessingException(e)
        }
        val quad = GlUtil.getNormalizedCoordinateBounds()
        program.setBufferAttribute("aFramePosition", quad, GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val w = inputWidth.coerceAtLeast(1)
        val h = inputHeight.coerceAtLeast(1)
        texelW = 1f / w.toFloat()
        texelH = 1f / h.toFloat()
        return Size(w, h)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            program.use()
            program.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            program.setFloatsUniform("uTexelSize", floatArrayOf(texelW, texelH))
            val effectiveStrength = if (mode == EnhanceMode.STRONG) {
                (strength * 1.45f).coerceIn(0.35f, 1.35f)
            } else {
                strength
            }
            program.setFloatUniform("uStrength", effectiveStrength)
            if (mode != EnhanceMode.ANIME) {
                program.setFloatUniform("uDeband", if (mode == EnhanceMode.STRONG) 0.55f else 0.35f)
            }
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: GlUtil.GlException) {
            throw androidx.media3.common.VideoFrameProcessingException(e)
        }
    }

    override fun release() {
        super.release()
        try {
            program.delete()
        } catch (_: GlUtil.GlException) {
            // Best-effort GL cleanup during teardown.
        }
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aFramePosition;
            varying vec2 vTexSamplingCoord;
            void main() {
                gl_Position = aFramePosition;
                vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;
            }
        """

        /**
         * Single-pass Contrast Adaptive Sharpening (AMD CAS inspired) + gentle luma debanding.
         * Enhances real textures and micro-contrast in movies, series, and live TV without ringing halos.
         */
        private const val CRISP_FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform vec2 uTexelSize;
            uniform float uStrength;
            uniform float uDeband;
            varying vec2 vTexSamplingCoord;

            void main() {
                vec2 uv = vTexSamplingCoord;
                vec4 center = texture2D(uTexSampler, uv);
                vec3 c = center.rgb;
                vec3 n = texture2D(uTexSampler, uv + vec2(0.0, -uTexelSize.y)).rgb;
                vec3 s = texture2D(uTexSampler, uv + vec2(0.0,  uTexelSize.y)).rgb;
                vec3 w = texture2D(uTexSampler, uv + vec2(-uTexelSize.x, 0.0)).rgb;
                vec3 e = texture2D(uTexSampler, uv + vec2( uTexelSize.x, 0.0)).rgb;

                // Soft local min/max envelope keeps sharpening free of bright halos.
                vec3 minC = min(c, min(min(n, s), min(w, e)));
                vec3 maxC = max(c, max(max(n, s), max(w, e)));
                vec3 avgN = (n + s + w + e) * 0.25;

                // Smooth out subtle 8-bit banding in dark skies/shadows only where local variance is tiny.
                vec3 diffRange = maxC - minC;
                float flatness = 1.0 - smoothstep(0.008, 0.032, max(diffRange.r, max(diffRange.g, diffRange.b)));
                vec3 baseColor = mix(c, avgN, flatness * uDeband * 0.42);

                // CAS adaptive weight: boosts moderate detail, avoids amplifying flat noise or already harsh edges.
                vec3 amp = clamp(min(minC, 1.0 - maxC) / max(maxC, vec3(0.001)), 0.0, 1.0);
                amp = sqrt(amp);
                float peak = -1.0 / mix(8.0, 4.6, clamp(uStrength, 0.0, 1.0));
                vec3 weight = amp * peak;

                vec3 sharp = (baseColor + (n + s + w + e) * weight) / (1.0 + 4.0 * weight);
                // Clamp close to local neighborhood to guarantee zero ringing artifacts.
                vec3 safeMin = minC * 0.96;
                vec3 safeMax = maxC + (1.0 - maxC) * 0.04;
                gl_FragColor = vec4(clamp(sharp, safeMin, safeMax), center.a);
            }
        """

        /**
         * Lightweight mobile Anime4K-inspired line-art reconstruction and edge cleaner.
         * Uses Sobel luminance gradients to darken/tighten drawn outlines while gently smoothing flat cel fills.
         */
        private const val ANIME_FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform vec2 uTexelSize;
            uniform float uStrength;
            varying vec2 vTexSamplingCoord;

            float luma(vec3 rgb) {
                return dot(rgb, vec3(0.299, 0.587, 0.114));
            }

            void main() {
                vec2 uv = vTexSamplingCoord;
                vec4 center = texture2D(uTexSampler, uv);
                vec3 c = center.rgb;

                vec3 nw = texture2D(uTexSampler, uv + vec2(-uTexelSize.x, -uTexelSize.y)).rgb;
                vec3 n  = texture2D(uTexSampler, uv + vec2(0.0, -uTexelSize.y)).rgb;
                vec3 ne = texture2D(uTexSampler, uv + vec2( uTexelSize.x, -uTexelSize.y)).rgb;
                vec3 w  = texture2D(uTexSampler, uv + vec2(-uTexelSize.x, 0.0)).rgb;
                vec3 e  = texture2D(uTexSampler, uv + vec2( uTexelSize.x, 0.0)).rgb;
                vec3 sw = texture2D(uTexSampler, uv + vec2(-uTexelSize.x,  uTexelSize.y)).rgb;
                vec3 s  = texture2D(uTexSampler, uv + vec2(0.0,  uTexelSize.y)).rgb;
                vec3 se = texture2D(uTexSampler, uv + vec2( uTexelSize.x,  uTexelSize.y)).rgb;

                float lc = luma(c);
                float lnw = luma(nw); float ln = luma(n); float lne = luma(ne);
                float lw  = luma(w);                     float le  = luma(e);
                float lsw = luma(sw); float ls = luma(s); float lse = luma(se);

                // Sobel edge magnitude identifies anime line art vs. flat shaded skin/sky.
                float gx = -lnw - 2.0 * lw - lsw + lne + 2.0 * le + lse;
                float gy = -lnw - 2.0 * ln - lne + lsw + 2.0 * ls + lse;
                float grad = clamp(sqrt(gx * gx + gy * gy), 0.0, 1.0);

                // Gently reduce mosquito/compression noise inside flat cel regions.
                vec3 blur = (n + s + w + e + nw + ne + sw + se) * 0.125;
                float flatMask = 1.0 - smoothstep(0.03, 0.14, grad);
                vec3 clean = mix(c, blur, flatMask * 0.28 * uStrength);

                // Darken/tighten blurry line-art boundaries toward the darkest nearby line pixel.
                float minL = min(lc, min(min(ln, ls), min(lw, le)));
                float maxL = max(lc, max(max(ln, ls), max(lw, le)));
                float edgeMask = smoothstep(0.08, 0.40, grad);
                float lineDarken = (lc - minL) * edgeMask * (0.48 * uStrength);
                float highPass = (lc - luma(blur)) * edgeMask * (0.65 * uStrength);

                vec3 minC = min(c, min(min(n, s), min(w, e)));
                vec3 maxC = max(c, max(max(n, s), max(w, e)));
                vec3 outColor = clean + vec3(highPass - lineDarken);

                gl_FragColor = vec4(clamp(outColor, minC * 0.92, maxC), center.a);
            }
        """
    }
}

