// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.cast

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import app.myplayer.R
import java.io.ByteArrayOutputStream

/** The app's own pictures for the TV. */
class Art(private val context: Context) {
    private fun read(id: Int) = BitmapFactory.decodeResource(context.resources, id, BitmapFactory.Options().apply { inScaled = false })
    private fun bytes(b: Bitmap, f: Bitmap.CompressFormat) = ByteArrayOutputStream().also { b.compress(f, 90, it); b.recycle() }.toByteArray()

    /** The round app icon with nothing around it. The TV puts it beside the title. */
    private fun round(c: Canvas, x: Float, y: Float, r: Float) {
        val scales = read(R.drawable.logo_scales); val play = read(R.drawable.logo_play)
        // Like a launcher, only the middle two thirds of the icon's layers are seen.
        val full = r * 3
        val fit = Matrix().apply { setScale(full / scales.width, full / scales.height); postTranslate(x - full / 2, y - full / 2) }
        c.drawCircle(x, y, r, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { shader = BitmapShader(scales, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(fit) } })
        c.drawCircle(x, y, r * 0.985f, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = r * 0.03f; shader = LinearGradient(x, y - r, x, y + r, 0x662E7D4F, 0xFF3FA66B.toInt(), Shader.TileMode.CLAMP) })
        c.drawBitmap(play, null, RectF(x - full / 2, y - full / 2, x + full / 2, y + full / 2), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    val logo: ByteArray by lazy {
        val b = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        round(Canvas(b), 240f, 240f, 236f)
        bytes(b, Bitmap.CompressFormat.PNG)
    }

    /** Fills the TV while nothing plays. */
    val splash: ByteArray by lazy {
        val w = 1920; val h = 1080
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(BACK)
        c.drawBitmap(read(R.drawable.logo_scales), null, Rect(0, (h - w) / 2, w, (h + w) / 2), Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 70 })
        // Darker behind the logo, so it stands out.
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = RadialGradient(w / 2f, h / 2f, 760f, intArrayOf(0xE60B0D10.toInt(), 0x000B0D10), null, Shader.TileMode.CLAMP) })
        round(c, w / 2f, 430f, 150f)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        c.drawText("ZPlayer", w / 2f, 690f, text.apply { color = 0xFFF2F4F8.toInt(); textSize = 78f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        c.drawText("by Huerte", w / 2f, 748f, text.apply { color = 0x8CFFFFFF.toInt(); textSize = 32f; typeface = Typeface.DEFAULT })
        bytes(b, Bitmap.CompressFormat.JPEG)
    }

    private companion object { val BACK = Color.rgb(11, 13, 16) }
}
