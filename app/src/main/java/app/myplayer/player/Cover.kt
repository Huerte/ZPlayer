// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.core.graphics.PathParser
import androidx.core.graphics.scale
import androidx.core.graphics.withTranslation
import app.myplayer.data.Media
import app.myplayer.data.Thumbs
import java.io.ByteArrayOutputStream

/** The picture for the notification and the lock screen, as a JPEG. */
object Cover {
    private const val SIZE = 640

    /** The song's own cover or a frame of the video, or else a drawn one. Private videos never show theirs. */
    suspend fun of(context: Context, m: Media): ByteArray {
        val found = if (m.uri.scheme == "vault" || m.live) null else inside(context, m) ?: Thumbs.load(context, m)
        return ByteArrayOutputStream().also { (found?.let(::fit) ?: draw(m)).compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }

    private fun inside(context: Context, m: Media): Bitmap? = runCatching {
        if (m.uri.scheme != "file" && m.uri.scheme != "content") return null
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, m.uri)
            if (m.audio) r.embeddedPicture?.let { b ->
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(b, 0, b.size, size)
                val less = generateSequence(1) { it * 2 }.first { minOf(size.outWidth, size.outHeight) / (it * 2) < SIZE }
                BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = less })
            }
            else if (Build.VERSION.SDK_INT >= 27) {
                // A tenth into it, past the black start and the studio names.
                val length = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                r.getScaledFrameAtTime(length * 100, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIZE * 2, SIZE)
            }
            else null
        } finally { r.release() }
    }.getOrNull()

    /** The middle of the picture, because phones show it in a square. */
    private fun fit(b: Bitmap): Bitmap {
        val side = minOf(b.width, b.height)
        val square = Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
        return if (side <= SIZE) square else square.scale(SIZE, SIZE)
    }

    /** A note or a clapper on a dark colour that stays the same for each title. */
    private fun draw(m: Media): Bitmap {
        val b = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val private = m.uri.scheme == "vault"
        val hue = if (private) 150f else Math.floorMod(m.label.hashCode(), 360).toFloat()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.5f)), Color.HSVToColor(floatArrayOf((hue + 35) % 360, 0.65f, 0.2f)), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), paint)
        paint.shader = null
        paint.color = 0xE6FFFFFF.toInt()
        val by = SIZE * 0.42f / 24
        c.withTranslation(SIZE * 0.29f, SIZE * 0.29f) { scale(by, by); drawPath(PathParser.createPathFromPathData(if (m.audio) NOTE else PLAY), paint) }
        return b
    }

    private const val NOTE = "M9 4.500L20 2v13.500a3.200 3.200 0 1 1-1.800-2.900V7.300l-7.400 1.700v9.500A3.200 3.200 0 1 1 9 15.600z"
    private const val PLAY = "M8 5v14l11-7z"
}
