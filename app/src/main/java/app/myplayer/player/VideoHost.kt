// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object Ratio {
    val names = listOf("Fit", "Fill", "Stretch", "Original", "16:9", "4:3", "18:9", "19.5:9", "20:9", "21:9", "1.85:1", "2.21:1", "2.35:1", "2.39:1")
    private val fixed = mapOf(4 to 16f / 9, 5 to 4f / 3, 6 to 2f, 7 to 19.5f / 9, 8 to 20f / 9, 9 to 21f / 9, 10 to 1.85f, 11 to 2.21f, 12 to 2.35f, 13 to 2.39f)

    /** Size of the picture inside a screen of [w] by [h]. */
    fun size(mode: Int, w: Int, h: Int, videoW: Int, videoH: Int): Pair<Int, Int> {
        if (w <= 0 || h <= 0 || videoW <= 0 || videoH <= 0) return w to h
        if (mode == 2) return w to h
        val aspect = fixed[mode] ?: (videoW.toFloat() / videoH)
        val fit = min(w.toFloat(), h * aspect)
        val width = when (mode) {
            1 -> max(w.toFloat(), h * aspect)
            3 -> min(videoW.toFloat(), fit)
            else -> fit
        }
        return width.roundToInt() to (width / aspect).roundToInt()
    }
}

/** Holds the picture and applies shape, zoom, mirror and colour. */
class VideoHost(context: Context) : FrameLayout(context) {
    lateinit var video: TextureView; private set
    private var ratio = 0
    private var videoW = 0
    private var videoH = 0
    private var zoom = 1f
    private var mirror = false
    private var filter: ColorMatrix? = null
    var onWindow: (Int, Int) -> Unit = { _, _ -> }

    init { clipChildren = true; renew() }

    /** A texture can't be handed from one engine to another, so switching engines needs new ones. */
    fun renew() {
        removeAllViews()
        video = TextureView(context)
        addView(video, LayoutParams(-1, -1, Gravity.CENTER))
        applyLook()
        shape(width, height)
    }

    fun update(ratio: Int, videoW: Int, videoH: Int, zoom: Float, mirror: Boolean, filter: ColorMatrix?) {
        val sized = ratio != this.ratio || videoW != this.videoW || videoH != this.videoH
        this.ratio = ratio; this.videoW = videoW; this.videoH = videoH; this.zoom = zoom; this.mirror = mirror; this.filter = filter
        if (sized) shape(width, height)
        applyLook()
    }

    private fun applyLook() {
        video.scaleX = if (mirror) -zoom else zoom
        video.scaleY = zoom
        video.setLayerType(View.LAYER_TYPE_HARDWARE, filter?.let { Paint().apply { colorFilter = ColorMatrixColorFilter(it) } })
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); shape(w, h) }

    private fun shape(w: Int, h: Int) {
        if (w == 0 || h == 0) return
        val (vw, vh) = Ratio.size(ratio, w, h, videoW, videoH)
        video.layoutParams = LayoutParams(vw, vh, Gravity.CENTER)
        post { requestLayout() }
        onWindow(vw, vh)
    }

    /** The picture as seen, at the video's own resolution where possible. */
    fun capture(): Bitmap? {
        if (!video.isAvailable || videoW <= 0) return null
        val scale = min(1f, 3840f / videoW)
        val frame = video.getBitmap((videoW * scale).toInt(), (videoH * scale).toInt()) ?: return null
        frame.setHasAlpha(false) // VLC leaves the alpha channel empty
        if (!mirror && filter == null) return frame
        val out = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            if (mirror) scale(-1f, 1f, frame.width / 2f, 0f)
            drawBitmap(frame, 0f, 0f, Paint().apply { filter?.let { colorFilter = ColorMatrixColorFilter(it) } })
        }
        return out
    }
}

/** Picture looks and colour-blind filters. Both go through one matrix, so any two can be combined. */
object Looks {
    val names = listOf("Original", "Vivid (HDR look)", "Cinematic", "Warm glow", "Arctic blue", "Clear", "Night")
    val filterNames = listOf("Off", "Red - Green", "Green - Red", "Blue - Yellow")

    fun matrix(look: Int, filter: Int): ColorMatrix? {
        if (look == 0 && filter == 0) return null
        return ColorMatrix().apply { postConcat(look(look)); postConcat(assist(filter)) }
    }

    private fun tone(saturation: Float, contrast: Float, r: Float = 1f, g: Float = 1f, b: Float = 1f, lift: Float = 0f) = ColorMatrix().apply {
        setSaturation(saturation)
        val t = 128 * (1 - contrast) + lift
        postConcat(ColorMatrix(floatArrayOf(contrast * r, 0f, 0f, 0f, t, 0f, contrast * g, 0f, 0f, t, 0f, 0f, contrast * b, 0f, t, 0f, 0f, 0f, 1f, 0f)))
    }

    private fun look(i: Int) = when (i) {
        1 -> tone(1.35f, 1.12f, lift = 4f)
        2 -> tone(0.85f, 1.15f, 1.03f, 1f, 0.97f)
        3 -> tone(1.1f, 1.02f, 1.08f, 1f, 0.88f)
        4 -> tone(1.05f, 1.05f, 0.92f, 1f, 1.1f)
        5 -> tone(1.08f, 1.18f, lift = 8f)
        6 -> tone(0.9f, 0.8f, 0.85f, 0.72f, 0.5f, -40f)
        else -> ColorMatrix()
    }

    /** Daltonisation: moves the colour difference a viewer can't see into channels they can. */
    private fun assist(i: Int) = when (i) {
        1 -> ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0.3038f, 0.6962f, 0f, 0f, 0f, 0.3038f, -0.3038f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
        2 -> ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, 0f, -0.2174f, 1.2174f, 0f, 0f, 0f, 0.2826f, -0.2826f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
        3 -> ColorMatrix(floatArrayOf(1f, -0.24f, 0.24f, 0f, 0f, 0f, 0.76f, 0.24f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
        else -> ColorMatrix()
    }
}
