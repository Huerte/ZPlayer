// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.ui

import kotlinx.coroutines.launch
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import app.myplayer.R
import java.util.Locale

// Themes

class AppTheme(val name: String, val back: Color, val card: Color, val accent: Color, val dark: Boolean = true)

const val CUSTOM_THEME = -1

val customBacks = listOf(
    AppTheme("Dark", Color(0xFF2A2A2B), Color(0xFF222222), Color.White, true),
    AppTheme("Midnight", Color(0xFF0B0D10), Color(0xFF14181F), Color.White, true),
    AppTheme("Black", Color.Black, Color(0xFF111111), Color.White, true),
    AppTheme("Navy", Color(0xFF101B2E), Color(0xFF16243D), Color.White, true),
    AppTheme("Forest", Color(0xFF0E2017), Color(0xFF152D21), Color.White, true),
    AppTheme("Plum", Color(0xFF1F122B), Color(0xFF2B1B3B), Color.White, true),
    AppTheme("Light", Color(0xFFF5F4F0), Color.White, Color.Black, false),
    AppTheme("White", Color.White, Color(0xFFF3F4F6), Color.Black, false),
)

val customAccents = listOf(
    Color(0xFF0DAC08),
    Color(0xFF00C48C),
    Color(0xFF26C6DA),
    Color(0xFF3D8EF5),
    Color(0xFF635BFF),
    Color(0xFFB388FF),
    Color(0xFFFF7043),
    Color(0xFFFF4757),
    Color(0xFFFFB300),
    Color(0xFF78909C),
)

val themes = listOf(
    AppTheme("Dark", Color(0xFF2A2A2B), Color(0xFF222222), Color(0xFF0DAC08)),
    AppTheme("Black", Color.Black, Color(0xFF111111), Color(0xFF0DAC08)),
    AppTheme("Light", Color(0xFFF7F7F7), Color.White, Color(0xFF0DAC08), false),
    AppTheme("White", Color.White, Color.White, Color(0xFF0DAC08), false),
    AppTheme("Purple", Color(0xFF2B1F47), Color(0xFF211738), Color(0xFFB794F6)),
    AppTheme("Dark purple", Color(0xFF1A1129), Color(0xFF120B1F), Color(0xFFC79BFF)),
    AppTheme("Green", Color(0xFF14301F), Color(0xFF0E2417), Color(0xFF3DDC6E)),
    AppTheme("Red", Color(0xFF35181C), Color(0xFF281115), Color(0xFFFF7A7A)),
    AppTheme("Blue", Color(0xFF15243F), Color(0xFF0E1A30), Color(0xFF6CA8FF)),
    AppTheme("Bright blue", Color(0xFFEAF3FF), Color.White, Color(0xFF0B63CE), false),
)

fun resolveTheme(prefs: app.myplayer.data.Prefs): AppTheme {
    if (prefs.theme == CUSTOM_THEME) {
        val bg = customBacks.getOrElse(prefs.customBg) { customBacks[0] }
        val accent = customAccents.getOrElse(prefs.customAccent) { customAccents[0] }
        return AppTheme("Custom", bg.back, bg.card, accent, bg.dark)
    }
    return themes.getOrElse(prefs.theme) { themes[0] }
}

private fun onAccent(c: Color): Color {
    val lum = 0.299f * c.red + 0.587f * c.green + 0.114f * c.blue
    return if (lum > 0.62f) Color(0xFF141414) else Color.White
}

@Composable
fun MyTheme(t: AppTheme, content: @Composable () -> Unit) {
    val on = if (t.dark) Color(0xFFE6E6E6) else Color(0xFF222222)
    val quiet = if (t.dark) Color(0xFF8E8E8E) else Color(0xFF757575)
    val base = if (t.dark) darkColorScheme() else lightColorScheme()
    val c = base.copy(
        primary = t.accent, onPrimary = onAccent(t.accent), secondary = t.accent,
        background = t.back, surface = t.back, onBackground = on, onSurface = on, onSurfaceVariant = quiet,
        surfaceVariant = t.card, surfaceContainer = t.card, surfaceContainerLow = t.card, surfaceContainerHigh = t.card, surfaceContainerHighest = t.card, surfaceContainerLowest = t.back,
        primaryContainer = t.accent.copy(alpha = 0.22f), onPrimaryContainer = on, secondaryContainer = t.accent.copy(alpha = 0.22f), onSecondaryContainer = on,
        outline = quiet.copy(alpha = 0.6f), outlineVariant = quiet.copy(alpha = 0.25f),
    )
    // Material spaces its letters out; this app uses the plain system text.
    val type = Typography().run { copy(bodyLarge = bodyLarge.copy(letterSpacing = 0.sp), bodyMedium = bodyMedium.copy(letterSpacing = 0.sp), labelLarge = labelLarge.copy(letterSpacing = 0.sp), titleLarge = titleLarge.copy(letterSpacing = 0.sp)) }
    MaterialTheme(colorScheme = c, typography = type) { Surface(color = t.back, contentColor = on, content = content) }
}

// Icons, drawn from 24-unit paths so the large icon library isn't needed

object Icons {
    private fun icon(d: String): ImageVector = ImageVector.Builder("i", 24.dp, 24.dp, 24f, 24f).addPath(PathParser().parsePathString(d).toNodes(), fill = SolidColor(Color.White)).build()
    val Play = icon("M8 5v14l11-7z")
    val Pause = icon("M6 19h4V5H6v14zM14 5v14h4V5h-4z")
    val Next = icon("M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z")
    val Previous = icon("M6 6h2v12H6zM9.5 12l8.5 6V6z")
    val Cast = icon("M21 3H3a2 2 0 0 0-2 2v3h2V5h18v14h-7v2h7a2 2 0 0 0 2-2V5a2 2 0 0 0-2-2zM1 18v3h3a3 3 0 0 0-3-3zM1 14v2a5 5 0 0 1 5 5h2a7 7 0 0 0-7-7zM1 10v2a9 9 0 0 1 9 9h2A11 11 0 0 0 1 10z")
    val Back = icon("M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z")
    val More = icon("M12 8c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zM12 10c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zM12 16c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z")
    val Close = icon("M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z")
    val Search = icon("M15.5 14h-.79l-.28-.27C15.41 12.59 16 11.11 16 9.5 16 5.91 13.09 3 9.5 3S3 5.91 3 9.5 5.91 16 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zM9.5 14C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z")
    val Folder = icon("M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z")
    val Sort = icon("M3 18h6v-2H3v2zM3 6v2h18V6H3zM3 13h12v-2H3v2z")
    val Lock = icon("M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zM12 17c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zM15.1 8H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z")
    val Unlock = icon("M12 17c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zM18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6h1.9c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zM18 20H6V10h12v10z")
    val Music = icon("M9 4.500L20 2v13.500a3.200 3.200 0 1 1-1.800-2.900V7.300l-7.400 1.700v9.500A3.200 3.200 0 1 1 9 15.600z")
    val Video = icon("M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z")
    val Person = icon("M12 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zM12 14c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z")
    val History = icon("M13 3c-4.97 0-9 4.03-9 9H1l3.89 3.89.07.14L9 12H6c0-3.87 3.13-7 7-7s7 3.13 7 7-3.13 7-7 7c-1.93 0-3.68-.79-4.94-2.06l-1.42 1.42C8.27 19.99 10.51 21 13 21c4.97 0 9-4.03 9-9s-4.03-9-9-9zM12 8v5l4.28 2.54.72-1.21-3.5-2.08V8H12z")
    val Heart = icon("M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z")
    val Trash = icon("M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z")
    val Settings = icon("M19.14 12.94c.04-.3.06-.61.06-.94 0-.32-.02-.64-.07-.94l2.03-1.58c.18-.14.23-.41.12-.61l-1.92-3.32c-.12-.22-.37-.29-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54c-.04-.24-.24-.41-.48-.41h-3.84c-.24 0-.43.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96c-.22-.08-.47 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58c-.18.14-.23.41-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61l-2.01-1.58zM12 15.6c-1.98 0-3.6-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6z")
    val Subtitles = icon("M20 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2zM4 12h4v2H4v-2zM14 18H4v-2h10v2zM20 18h-4v-2h4v2zM20 14H10v-2h10v2z")
    val Headphones = icon("M12 1c-4.97 0-9 4.03-9 9v7c0 1.66 1.34 3 3 3h3v-8H5v-2c0-3.87 3.13-7 7-7s7 3.13 7 7v2h-4v8h3c1.66 0 3-1.34 3-3v-7c0-4.97-4.03-9-9-9z")
    val Ratio = icon("M3.500 4h17A1.500 1.500 0 0 1 22 5.500v13a1.500 1.500 0 0 1-1.500 1.500h-17A1.500 1.500 0 0 1 2 18.500v-13A1.500 1.500 0 0 1 3.500 4zM3.800 5.800v12.400h16.400V5.800zM14 8h4v4h-1.600V9.600H14zM10 16H6v-4h1.600v2.400H10z")
    val Backspace = icon("M8 5h13a1.500 1.500 0 0 1 1.500 1.500v11A1.500 1.500 0 0 1 21 19H8l-6.500-7zM8.800 6.800L4 12l4.800 5.200h11.900V6.800zM11 9.200l1.200-1.200 2.300 2.300L16.800 8 18 9.200 15.700 11.500 18 13.800 16.800 15l-2.300-2.300L12.200 15 11 13.800l2.300-2.300z")
    val Refresh = icon("M17.65 6.35C16.2 4.9 14.21 4 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08c-.82 2.33-3.04 4-5.65 4-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z")
    val Pip = icon("M19 11h-8v6h8v-6zM23 19V4.98C23 3.88 22.1 3 21 3H3c-1.1 0-2 .88-2 1.98V19c0 1.1.9 2 2 2h18c1.1 0 2-.9 2-2zM21 19.02H3V4.97h18v14.05z")
    val Check = icon("M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z")
    val Add = icon("M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z")
    val Volume = icon("M3 9v6h4l5 5V4L7 9H3zM16.5 12c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02z")
    val Sun = icon("M20 8.69V4h-4.69L12 .69 8.69 4H4v4.69L.69 12 4 15.31V20h4.69L12 23.31 15.31 20H20v-4.69L23.31 12 20 8.69zM12 18c-3.31 0-6-2.69-6-6s2.69-6 6-6 6 2.69 6 6-2.69 6-6 6z")
    val Queue = icon("M15 6H3v2h12V6zM15 10H3v2h12v-2zM3 16h8v-2H3v2zM17 6v8.18c-.31-.11-.65-.18-1-.18-1.66 0-3 1.34-3 3s1.34 3 3 3 3-1.34 3-3V8h3V6h-5z")
    val Link = icon("M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1zM8 13h8v-2H8v2zM17 7h-4v1.9h4c1.71 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 5-5s-2.24-5-5-5z")
    val Clean = icon("M15 16h4v2h-4zM15 8h7v2h-7zM15 12h6v2h-6zM3 18c0 1.1.9 2 2 2h6c1.1 0 2-.9 2-2V8H3v10zM14 5h-3l-1-1H6L5 5H2v2h12z")
    val Equalizer = icon("M5 3h1.6v6H5zM5 13h1.6v8H5zM3 9.6h5.6v2.6H3zM11.2 3h1.6v10h-1.6zM11.2 17h1.6v4h-1.6zM9.2 13.7h5.6v2.6H9.2zM17.4 3H19v3h-1.6zM17.4 10H19v11h-1.6zM15.4 6.7H21v2.6h-5.6z")
    val RatioFill = icon("M3.500 4h17A1.500 1.500 0 0 1 22 5.500v13a1.500 1.500 0 0 1-1.500 1.500h-17A1.500 1.500 0 0 1 2 18.500v-13A1.500 1.500 0 0 1 3.500 4zM3.800 5.800v12.400h16.400V5.800zM12 7l2 2.200h-4zM12 17l-2-2.200h4zM5.500 12l2.200-2v4zM18.500 12l-2.200 2v-4z")
    val RatioOriginal = icon("M3.500 4h17A1.500 1.500 0 0 1 22 5.500v13a1.500 1.500 0 0 1-1.500 1.500h-17A1.500 1.500 0 0 1 2 18.500v-13A1.500 1.500 0 0 1 3.500 4zM3.800 5.800v12.400h16.400V5.800zM10 10h4v4h-4z")
    val RatioStretch = icon("M3.500 4h17A1.500 1.500 0 0 1 22 5.500v13a1.500 1.500 0 0 1-1.500 1.500h-17A1.500 1.500 0 0 1 2 18.500v-13A1.500 1.500 0 0 1 3.500 4zM3.800 5.800v12.400h16.400V5.800zM6 8h12v8H6z")
    val Plus = icon("M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z")
    val Minus = icon("M19 13H5v-2h14v2z")
    val Up = icon("M7.41 15.41L12 10.83l4.59 4.58L18 14l-6-6-6 6z")
    val Down = icon("M7.41 8.59L12 13.17l4.59-4.58L18 10l-6 6-6-6z")
    val Film = icon("M4 4h16v16H4zM6 6v2h2V6zM6 11v2h2v-2zM6 16v2h2v-2zM16 6v2h2V6zM16 11v2h2v-2zM16 16v2h2v-2zM10 6v5h4V6zM10 13v5h4v-5z")
    val Clapper = icon("M18 4l2 4h-3l-2-4h-2l2 4h-3l-2-4H8l2 4H7L5 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V4h-4z")
    val Playlist = icon("M3 5h18v2H3zM3 11h9v2H3zM3 17h9v2H3zM15 10.5v9l7-4.5z")
    val Clock = icon("M12 2C6.5 2 2 6.5 2 12s4.5 10 10 10 10-4.5 10-10S17.5 2 12 2zM12 20c-4.4 0-8-3.6-8-8s3.6-8 8-8 8 3.6 8 8-3.6 8-8 8zM12.8 7H11v6l5 3 .8-1.4-4-2.4z")
    val AllVideos = icon("M4 4h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2zM10 8v8l6-4z")
    val FolderLock = icon("M10 4H4a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-8zM18 17h-6v-4.5h.8v-1a2.2 2.2 0 0 1 4.4 0v1h.8zM14 12.5h2v-1a1 1 0 0 0-2 0z")
    val Broom = icon("M10.500 2h3v8H17a2 2 0 0 1 2 2v2H5v-2a2 2 0 0 1 2-2h3.500zM4.500 15.500h15L21 22h-4l-.6-3-.4 3H8l-.4-3L7 22H3z")
    val Globe = icon("M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zM18.9 8h-2.900a15.700 15.700 0 0 0-1.400-3.600A8 8 0 0 1 18.900 8zM12 4a14 14 0 0 1 1.900 4h-3.800A14 14 0 0 1 12 4zM4.300 14a8 8 0 0 1 0-4h3.300a16.500 16.500 0 0 0 0 4zM5.1 16h2.900c.3 1.300.8 2.500 1.400 3.600A8 8 0 0 1 5.100 16zM8 8H5.100a8 8 0 0 1 4.300-3.600A15.700 15.700 0 0 0 8 8zM12 20a14 14 0 0 1-1.900-4h3.800A14 14 0 0 1 12 20zM14.3 14H9.700a14.700 14.700 0 0 1 0-4h4.600a14.700 14.700 0 0 1 0 4zM14.6 19.6c.6-1.100 1.100-2.300 1.400-3.600h2.900a8 8 0 0 1-4.300 3.600zM16.400 14a16.500 16.500 0 0 0 0-4h3.300a8 8 0 0 1 0 4z")
    val ListStyle = icon("M3 4h3v3H3zM8 4.700h13v1.700H8zM3 10.500h3v3H3zM8 11.200h13v1.700H8zM3 17h3v3H3zM8 17.700h13v1.700H8z")
    val GridStyle = icon("M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z")
    val TextStyle = icon("M3 5h18v2H3zM3 9h12v2H3zM3 14h18v2H3zM3 18h12v2H3z")
    val UpDown = icon("M8.200 4H10v16H8.200V8L5 11.200 3.800 10zM14 4h1.800v12l3.200-3.200 1.200 1.200L15.800 20H14z")
    val Select = icon("M19 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-8h-2v8H5V5h10V3zM8 10l-1.400 1.400L11 16 21 6l-1.400-1.400L11 13z")
    val Signal = icon("M6.200 15.600a2.200 2.200 0 1 0 0 4.400 2.200 2.200 0 0 0 0-4.400zM4 4.400v2.900A12.700 12.700 0 0 1 16.700 20h2.900A15.600 15.600 0 0 0 4 4.400zM4 10v2.900A7.100 7.100 0 0 1 11.100 20H14A10 10 0 0 0 4 10z")
    val Shirt = icon("M8 3L2 6v5h3.500v10h13V11H22V6l-6-3c-.5 1.800-2 3-4 3S8.500 4.800 8 3z")
    val Share = icon("M18 16.080c-.76 0-1.440.3-1.960.77L8.910 12.700c.05-.23.09-.46.09-.7s-.04-.47-.09-.7l7.050-4.110c.54.5 1.250.81 2.040.81 1.660 0 3-1.340 3-3s-1.340-3-3-3-3 1.340-3 3c0 .24.04.47.09.7L8.040 9.810C7.500 9.310 6.790 9 6 9c-1.660 0-3 1.340-3 3s1.340 3 3 3c.79 0 1.500-.31 2.040-.81l7.120 4.160c-.05.21-.08.43-.08.65 0 1.610 1.310 2.920 2.920 2.920s2.920-1.310 2.920-2.920-1.310-2.920-2.920-2.920z")
    val Pencil = icon("M3 15.300V19h3.700L17.800 7.900l-3.700-3.700zM20.700 5a1 1 0 0 0 0-1.400l-2.300-2.300a1 1 0 0 0-1.400 0l-1.800 1.800 3.700 3.700zM3 21h18v2H3z")
    val PlusBox = icon("M19 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V5a2 2 0 0 0-2-2zM17 13h-4v4h-2v-4H7v-2h4V7h2v4h4z")
    val Info = icon("M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zM11 11h2v6h-2zM11 7h2v2h-2z")
    val EyeOff = icon("M2.300 3.600L3.700 2.200 21.800 20.300l-1.400 1.400-3.300-3.300A11.600 11.600 0 0 1 12 19.500C7 19.500 2.700 16.400 1 12a11.800 11.800 0 0 1 4.200-5.500zM12 4.500c5 0 9.300 3.100 11 7.500a11.800 11.800 0 0 1-3.600 5l-3-3a5 5 0 0 0-6.400-6.400L7.900 5.500A11.800 11.800 0 0 1 12 4.500zM7.700 9.500A5 5 0 0 0 14.500 16.300l-1.600-1.600a3 3 0 0 1-3.600-3.600z")
    val Moon = icon("M12.500 3a9 9 0 1 0 8.500 12.200A7.500 7.500 0 0 1 12.500 3zM17 3l.7 1.800 1.800.7-1.800.7L17 8l-.7-1.800-1.800-.7 1.800-.7z")
    val Mute = icon("M3 9v6h4l5 5V4L7 9zM15 9.400l1.200-1.200 2.200 2.300 2.200-2.300 1.200 1.200-2.300 2.300 2.300 2.300-1.200 1.200-2.200-2.300-2.200 2.300L15 14l2.300-2.300z")
    val Camera = icon("M9 3L7.200 5H4a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-3.200L15 3zM20 19H4V7h4l1.900-2h4.200L16 7h4zM12 8a5 5 0 1 0 0 10 5 5 0 0 0 0-10zM12 16.2a3.200 3.200 0 1 1 0-6.400 3.200 3.200 0 0 1 0 6.400z")
    val CC = icon("M4 3h16a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zM3.800 4.800v14.400h16.400V4.800zM7.500 8.500H10a1 1 0 0 1 1 1V11H9.500v-1H8v4h1.500v-1H11v1.500a1 1 0 0 1-1 1H7.500a1 1 0 0 1-1-1v-5a1 1 0 0 1 1-1zM14 8.500h2.500a1 1 0 0 1 1 1V11H16v-1h-1.500v4H16v-1h1.500v1.500a1 1 0 0 1-1 1H14a1 1 0 0 1-1-1v-5a1 1 0 0 1 1-1z")
    val Enhance = icon("M4 3h16a2 2 0 0 1 2 2v7h-1.800V4.800H3.800v12.400H11V19H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zM9.500 7v8l6-4zM13 14.500h1.400v2.400h1.700v-2.400h1.400v6h-1.400v-2.300h-1.700v2.300H13zM18.500 14.500h2a2 2 0 0 1 2 2v2a2 2 0 0 1-2 2h-2zM19.900 15.800v3.400h.4c.5 0 .8-.3.8-.8v-1.800c0-.5-.3-.8-.8-.8z")
    val Swap = icon("M7 4L3 8L7 12V9H17V7H7zM17 12V15H7V17H17V20L21 16z")
    val Around = icon("M12 4.500V1.500L7.500 5.300 12 9V6.300a6.700 6.700 0 1 1-6.700 6.700H3.500A8.500 8.500 0 1 0 12 4.500z")
    val Order = icon("M3 6.500h14L14.500 4l1.200-1.200L20.400 7.500l-4.700 4.700L14.500 11 17 8.500H3zM3 15.500h14L14.500 13l1.200-1.200 4.700 4.700-4.700 4.700-1.200-1.200 2.500-2.500H3z")
    val Loop = icon("M7 7h10v3l4-4-4-4v3H5v6h2zM17 17H7v-3l-4 4 4 4v-3h12v-6h-2z")
    val LoopOne = icon("M7 7h10v3l4-4-4-4v3H5v6h2zM17 17H7v-3l-4 4 4 4v-3h12v-6h-2zM13 15V9h-1l-2 1v1h1.500v4z")
    val Shuffle = icon("M10.600 9.200L5.400 4 4 5.400l5.200 5.200zM14.500 4l2 2L4 18.600 5.400 20 18 7.500l2 2V4zM14.800 13.400l-1.400 1.400 3.100 3.100L14.500 20H20v-5.500l-2 2z")
    val NoNext = icon("M3 4.300L4.300 3 21 19.700 19.700 21l-2-2H7v3l-4-4 4-4v3h8.700L5 6.300zM17 13h2v4.200l-2-2zM9 5h8V2l4 4-4 4V7h-6z")
    val Bookmark = icon("M7 2h12a1.500 1.500 0 0 1 1.500 1.500V19h-1.800V3.800H7zM5 5.500h10.500A1.500 1.500 0 0 1 17 7v15.500l-6.700-3.600-6.800 3.600V7A1.500 1.500 0 0 1 5 5.500zM5.300 7.300v12.200l5-2.700 4.900 2.700V7.300z")
    val HeartLine = icon("M16.500 3A6 6 0 0 0 12 5.100 6 6 0 0 0 7.500 3 5.400 5.400 0 0 0 2 8.500c0 3.800 3.400 6.900 8.600 11.500l1.400 1.300 1.500-1.300C18.600 15.400 22 12.300 22 8.500A5.400 5.400 0 0 0 16.500 3zM12.100 18.600l-.1.1-.1-.1C7.100 14.200 4 11.400 4 8.500A3.400 3.400 0 0 1 7.500 5 3.900 3.900 0 0 1 11.100 7.400h1.900A3.900 3.900 0 0 1 16.500 5 3.400 3.400 0 0 1 20 8.500c0 2.900-3.100 5.700-7.900 10.100z")
    val Alarm = icon("M7.300 2.600L3 6.200l1.100 1.400 4.300-3.600zM16.700 2.600L15.600 4l4.300 3.600L21 6.200zM12 5a8.500 8.500 0 1 0 0 17 8.500 8.500 0 0 0 0-17zM12 20.2a6.700 6.700 0 1 1 0-13.400 6.700 6.700 0 0 1 0 13.400zM12.700 9h-1.500v5l3.800 2.300.8-1.300-3.100-1.800z")
    val Mirror = icon("M11.200 2h1.600v4h-1.600zM11.200 8h1.600v3h-1.600zM11.200 13h1.600v3h-1.600zM11.200 18h1.600v4h-1.600zM3 6l6.500 6L3 18zM21 6v12l-6.500-6zM19.300 9.900L17 12l2.300 2.100z")
    val Palette = icon("M12 2a10 10 0 0 0 0 20 1.700 1.700 0 0 0 1.700-1.700c0-.4-.2-.8-.4-1.100a1.700 1.700 0 0 1 1.200-2.800h2A5.600 5.600 0 0 0 22 10.900C22 6 17.500 2 12 2zM6 12.500a1.500 1.500 0 1 1 0-3 1.500 1.500 0 0 1 0 3zM9.300 8a1.500 1.500 0 1 1 0-3 1.500 1.500 0 0 1 0 3zM14.700 8a1.500 1.500 0 1 1 0-3 1.500 1.500 0 0 1 0 3zM18 12.500a1.500 1.500 0 1 1 0-3 1.500 1.500 0 0 1 0 3z")
    val Right = icon("M9 5.500L7.600 6.900 12.700 12l-5.100 5.100L9 18.500l6.500-6.500z")
    val Coffee = icon("M20 3H4v10c0 2.210 1.790 4 4 4h6c2.210 0 4-1.790 4-4v-3h2c1.110 0 2-.900 2-2V5c0-1.110-.890-2-2-2zm0 5h-2V5h2v3zM4 19h16v2H4z")
    val Code = icon("M9.400 16.600L4.800 12l4.600-4.600L8 6l-6 6 6 6 1.400-1.400zm5.200 0l4.600-4.600-4.600-4.600L16 6l6 6-6 6-1.400-1.400z")
    val Document = icon("M14 2H6c-1.100 0-1.990.900-1.990 2L4 20c0 1.100.890 2 1.990 2H18c1.100 0 2-.900 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.500L18.500 9H13z")
    /** A phone standing up and a phone lying down. */
    val Upright = icon("M8.500 2h7a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2h-7a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2zM8.300 5v14h7.400V5z")
    val Lying = icon("M4 6.500h16a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2zM5 8.300v7.400h14V8.300z")
    val PopUp = icon("M4 4h16a1.800 1.800 0 0 1 1.800 1.800V10H20V5.800H4v11.400h6V19H4a1.800 1.800 0 0 1-1.800-1.800V5.800A1.800 1.800 0 0 1 4 4zM12 12h9a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1h-9a1 1 0 0 1-1-1v-6a1 1 0 0 1 1-1zM12.600 13.600v4.800h7.800v-4.800zM6 7.600L7.200 6.400 10 9.200V7.500h1.600V12H7.200v-1.600h1.700z")
    val AB = icon("M7 8h9.500v2.700L20.300 7 16.500 3.300V6H5v6h2zM17 16H7.500v-2.700L3.700 17l3.800 3.700V18H19v-6h-2zM2 1h1.400l1.300 4H3.500l-.2-.8H2.100L1.900 5H.7zM20 19h2a1.200 1.200 0 0 1 .7 2.100A1.300 1.300 0 0 1 22 23.500h-2z")
    val Card = icon("M10 4H4a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-8zM12 9a4 4 0 1 1 0 8 4 4 0 0 1 0-8z")
    val FindFile = icon("M5 2h9l6 6v7.300a5 5 0 0 0-7.500 6.200l.4.5H5a1.500 1.500 0 0 1-1.500-1.500v-17A1.500 1.500 0 0 1 5 2zM16.500 14.500a3.500 3.500 0 1 0 1.900 6.500l2 2 1.100-1.100-2-2a3.500 3.500 0 0 0-3-5.400zM16.5 16.1a1.900 1.900 0 1 1 0 3.800 1.900 1.900 0 0 1 0-3.800z")
    val Drag = icon("M4 9h16v1.800H4zM4 13.500h16v1.800H4z")
}

// Building blocks

/** A folder in words: "Internal storage › Movies". */
fun place(path: String) = path.replace(android.os.Environment.getExternalStorageDirectory().path, "Internal storage").trim('/').replace("/", " › ")

/** A height that grows with the phone's text size, so large text is never cut off. */
@Composable
fun tall(dp: Int) = (dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f, 1.8f)).dp

/** A text size that stays the same whatever the phone's text size, for labels with a fixed amount of room. */
@Composable
fun fixed(size: Int) = (size / androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)).sp

/** Text tabs with a line under the open one. */
@Composable
fun Tabs(names: List<String>, at: Int, pick: (Int) -> Unit) = Row(Modifier.fillMaxWidth().height(46.dp).background(MaterialTheme.colorScheme.surfaceContainer)) {
    val ink = LocalContentColor.current
    names.forEachIndexed { i, n ->
        Box(Modifier.weight(1f).fillMaxHeight().clickable { pick(i) }, Alignment.Center) {
            androidx.compose.foundation.text.BasicText(n, Modifier.padding(horizontal = 4.dp), androidx.compose.material3.LocalTextStyle.current.copy(fontSize = fixed(14), fontWeight = FontWeight.Medium, color = ink.copy(alpha = if (i == at) 1f else 0.7f)), maxLines = 1, softWrap = false)
            if (i == at) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp).background(ink))
        }
    }
}

fun time(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) String.format(Locale.US, "%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) else String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
}

fun bytes(n: Long) = when {
    n >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", n / 1073741824.0)
    n >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", n / 1048576.0)
    else -> "${n / 1024} KB"
}

@Composable
fun Btn(icon: ImageVector, label: String, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current, size: Int = 24, onClick: () -> Unit) =
    IconButton(onClick, modifier) { Icon(icon, label, Modifier.size(size.dp), tint) }

@Composable
fun Bar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) Btn(Icons.Back, "Back", Modifier.padding(start = 4.dp), onClick = onBack)
        // Long titles shrink a little before they are cut off.
        androidx.compose.foundation.text.BasicText(title, Modifier.weight(1f).padding(start = 16.dp, end = 4.dp), androidx.compose.material3.LocalTextStyle.current.copy(color = LocalContentColor.current, fontWeight = FontWeight.Medium, fontSize = 20.sp),
            overflow = TextOverflow.Ellipsis, maxLines = 1, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(11.sp, 20.sp, 0.5.sp))
        actions()
        Spacer(Modifier.width(2.dp))
    }

/** The menu behind the three dots in a title bar. */
@Composable
fun MoreMenu(items: List<Triple<String, ImageVector, () -> Unit>>, icon: ImageVector = Icons.More, label: String = "More") = Box {
    var open by remember { mutableStateOf(false) }
    Btn(icon, label) { open = true }
    DropdownMenu(open, { open = false }, containerColor = MaterialTheme.colorScheme.background, shape = RoundedCornerShape(2.dp)) {
        items.forEach { (n, i, f) ->
            Row(Modifier.widthIn(min = 196.dp).clickable { open = false; f() }.height(tall(48)).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(i, null, Modifier.size(24.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                Text(n, Modifier.padding(start = 16.dp), fontSize = 16.sp)
            }
        }
    }
}

/** A plain row: title, small grey text, optional icon in front and control at the end. */
@Composable
fun Line(title: String, sub: String? = null, icon: ImageVector? = null, selected: Boolean = false, end: @Composable (() -> Unit)? = null, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLong).heightIn(min = 50.dp).padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(icon, null, Modifier.size(24.dp), LocalContentColor.current.copy(alpha = 0.8f)); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (selected) scheme.primary else Color.Unspecified)
            if (!sub.isNullOrEmpty()) Text(sub, Modifier.padding(top = 2.dp), fontSize = 13.sp, lineHeight = 17.sp, color = scheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
        end?.invoke()
    }
}

/** A small switch: a thin track with a round knob. */
@Composable
fun Knob(on: Boolean, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier.size(38.dp, 22.dp)) {
        val r = 10.dp.toPx()
        drawRoundRect(if (on) accent.copy(alpha = 0.4f) else Color(0x66999999), Offset(2.dp.toPx(), size.height / 2 - 7.dp.toPx()), Size(size.width - 4.dp.toPx(), 14.dp.toPx()), CornerRadius(7.dp.toPx()))
        drawCircle(if (on) accent else Color(0xFFBDBDBD), r, Offset(if (on) size.width - r else r, size.height / 2))
    }
}

@Composable
fun SwitchLine(title: String, sub: String? = null, value: Boolean, onChange: (Boolean) -> Unit) = Line(title, sub, end = { Knob(value, Modifier.padding(start = 12.dp)) }) { onChange(!value) }

@Composable
fun Section(text: String) = Text(text, Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp), color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)

@Composable
fun Empty(text: String, action: String? = null, pull: Boolean = false, onAction: () -> Unit = {}) = Column(Modifier.fillMaxSize().then(if (pull) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(40.dp), Arrangement.Center, Alignment.CenterHorizontally) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    if (action != null) { Spacer(Modifier.height(20.dp)); GreenButton(action, onClick = onAction) }
}

/** Branded loading screen used on app launch and while connecting/loading a stream on the TV. */
@Composable
fun BrandLoading(status: String, note: String? = null, modifier: Modifier = Modifier, showSpinner: Boolean = true, onClick: (() -> Unit)? = null) {
    Box(
        modifier
            .fillMaxSize()
            .background(Color(0xFF0B0D10))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Image(
            painterResource(R.drawable.logo_scales),
            null,
            Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            alpha = 0.14f,
        )
        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(painterResource(R.drawable.logo_play), null, Modifier.size(84.dp))
            Text("ZPlayer", Modifier.padding(top = 12.dp), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFF2F4F8))
            Text("by Huerte", Modifier.padding(top = 4.dp), fontSize = 12.5.sp, color = Color(0x99FFFFFF))
            Row(
                Modifier.padding(top = 22.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (showSpinner) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.primary)
                }
                Text(status, fontSize = 14.sp, color = Color(0xD9FFFFFF), textAlign = TextAlign.Center)
            }
            if (!note.isNullOrEmpty()) {
                Text(note, Modifier.padding(top = 10.dp), fontSize = 12.5.sp, color = Color(0x99FFFFFF), textAlign = TextAlign.Center)
            }
        }
    }
}

/** Single-slot floating pill notice that updates in place on rapid taps and supports an optional inline action like Undo. */
@Composable
fun BoxScope.ToastOverlay(
    text: String?,
    bottomPadding: Dp = 76.dp,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    var last by remember { mutableStateOf("") }
    var lastAction by remember { mutableStateOf<String?>(null) }
    if (text != null) {
        last = text
        lastAction = actionLabel
    }
    AnimatedVisibility(
        visible = text != null,
        modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp).padding(bottom = bottomPadding),
        enter = fadeIn(tween(140)),
        exit = fadeOut(tween(180)),
    ) {
        Row(
            Modifier
                .widthIn(max = 360.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xEB1E2126))
                .border(1.dp, Color(0x24FFFFFF), RoundedCornerShape(24.dp))
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                last,
                Modifier.weight(1f, fill = false),
                color = Color(0xFFF3F5F8),
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                textAlign = if (lastAction == null) TextAlign.Center else TextAlign.Start,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (lastAction != null && onAction != null) {
                Text(
                    lastAction!!,
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onAction)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/** Placeholder card rows shown while a list or its thumbnails load for the first time. */
@Composable
fun SkeletonList(rows: Int = 10, thumbWidth: Dp = 72.dp, thumbHeight: Dp = 46.dp, roundThumb: Boolean = false) {
    val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "skeleton")
    val alpha by pulse.animateFloat(
        0.08f, 0.20f,
        androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(850),
            androidx.compose.animation.core.RepeatMode.Reverse,
        ),
        label = "pulse",
    )
    val fill = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)
    Column(Modifier.fillMaxSize().padding(top = 6.dp)) {
        repeat(rows) { i ->
            Row(Modifier.fillMaxWidth().height(tall(64)).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(thumbWidth, thumbHeight).clip(RoundedCornerShape(if (roundThumb) 24.dp else 4.dp)).background(fill))
                Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.fillMaxWidth(if (i % 2 == 0) 0.68f else 0.52f).height(14.dp).clip(RoundedCornerShape(4.dp)).background(fill))
                    Box(Modifier.fillMaxWidth(if (i % 3 == 0) 0.34f else 0.44f).height(10.dp).clip(RoundedCornerShape(4.dp)).background(fill))
                }
            }
        }
    }
}

/** Wraps a list row so swiping right-to-left removes it immediately, while keeping taps and long-press menus intact. */
@Composable
fun SwipeLeftToRemove(
    itemKey: Any,
    enabled: Boolean = true,
    label: String = "Remove",
    onRemove: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        content()
        return
    }
    val haptic = LocalHapticFeedback.current
    val currentRemove by rememberUpdatedState(onRemove)
    val dismissState = key(itemKey) {
        rememberSwipeToDismissBoxState(
            positionalThreshold = { distance -> distance * 0.36f },
            confirmValueChange = { target ->
                if (target == SwipeToDismissBoxValue.EndToStart) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    currentRemove()
                    true
                } else {
                    false
                }
            },
        )
    }
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            val active = dismissState.dismissDirection == SwipeToDismissBoxValue.EndToStart
            Box(
                Modifier
                    .fillMaxSize()
                    .background(if (active) Color(0xFFFF4757) else Color.Transparent)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                if (active) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Icon(Icons.Trash, label, Modifier.size(20.dp), Color.White)
                    }
                }
            }
        },
    ) {
        Box(Modifier.background(MaterialTheme.colorScheme.background)) {
            content()
        }
    }
}

/** Pulling the list down refreshes it. What is inside must scroll, even when it is empty. */
@Composable
fun Pull(
    modifier: Modifier = Modifier,
    refresh: suspend () -> Unit,
    onBusyChange: (Boolean) -> Unit = {},
    content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val state = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
    var busy by remember { mutableStateOf(false) }
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(busy, {
        busy = true
        onBusyChange(true)
        // Long enough to be seen, so it is clear that something happened.
        scope.launch { try { val seen = launch { kotlinx.coroutines.delay(600) }; refresh(); seen.join() } finally { busy = false; onBusyChange(false) } }
    }, modifier, state, indicator = {
        androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(state, busy, Modifier.align(Alignment.TopCenter), MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.primary)
    }, content = content)
}

@Composable
fun GreenButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, modifier.fillMaxWidth().height(tall(48)), enabled, shape = RoundedCornerShape(24.dp)) { Text(text, fontSize = 18.sp) }

/** Bottom menu of the lists: the file's name in grey, then plain rows. */
@Composable
fun Sheet(title: String?, onClose: () -> Unit, scroll: Boolean = true, handle: Boolean = false, end: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val keys = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    ModalBottomSheet(onClose, sheetState = state, containerColor = MaterialTheme.colorScheme.background, dragHandle = null, shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)) {
        Column(Modifier.fillMaxWidth().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier).imePadding().padding(bottom = 12.dp)) {
            // Tall panels with a list in them get a handle and an arrow, so there is always a place to pull them down by.
            if (handle) {
                Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp).size(36.dp, 4.dp).background(LocalContentColor.current.copy(alpha = 0.3f), CircleShape))
                Row(Modifier.padding(start = 16.dp, end = 6.dp, top = 2.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title.orEmpty(), Modifier.weight(1f), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    end()
                    Btn(Icons.Down, "Close panel") { keys?.hide(); scope.launch { state.hide() }.invokeOnCompletion { onClose() } }
                }
            } else if (title != null) Text(title, Modifier.padding(16.dp, 22.dp, 16.dp, 18.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            content()
        }
    }
}

@Composable
fun Choices(options: List<String>, chosen: Int, onPick: (Int) -> Unit) = options.forEachIndexed { i, o ->
    Row(Modifier.fillMaxWidth().clickable { onPick(i) }.height(tall(46)).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(i == chosen, null, colors = RadioButtonDefaults.colors(unselectedColor = LocalContentColor.current.copy(alpha = 0.8f)))
        Text(o, Modifier.padding(start = 14.dp), fontSize = 16.sp)
    }
}

/** A centred dialog with green capital buttons. */
@Composable
fun Box2(title: String, onNo: () -> Unit, yes: String?, no: String? = "Cancel", enabled: Boolean = true, onYes: () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) =
    Dialog(onNo) {
        Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
            Column(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp)) {
                Text(title, Modifier.padding(horizontal = 22.dp), fontSize = 18.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState()), content = content)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, end = 12.dp), Arrangement.End) {
                    if (no != null) TextButton(onNo) { Text(no.uppercase()) }
                    if (yes != null) TextButton(onYes, enabled = enabled) { Text(yes.uppercase()) }
                }
            }
        }
    }

@Composable
fun Ask(title: String, text: String?, yes: String, onYes: () -> Unit, onNo: () -> Unit, no: String = "Cancel") =
    Box2(title, onNo, yes, no, onYes = onYes) { if (text != null) Text(text, Modifier.padding(22.dp, 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable
fun AskText(title: String, start: String, yes: String, hint: String = "", number: Boolean = false, onNo: () -> Unit, onYes: (String) -> Unit) {
    var v by remember { mutableStateOf(start) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box2(title, onNo, yes, enabled = v.isNotBlank(), onYes = { onYes(v) }) {
        Entry(v, hint, Modifier.padding(horizontal = 22.dp).focusRequester(focus), type = if (number) KeyboardType.Number else KeyboardType.Text) { v = it }
    }
}

/** A thin line with a white knob. */
@Composable
fun Seek(value: Float, range: ClosedFloatingPointRange<Float>, modifier: Modifier = Modifier, marks: List<Float> = emptyList(), onDone: () -> Unit = {}, onChange: (Float) -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val span = (range.endInclusive - range.start).coerceAtLeast(0.0001f)
    Slider(value.coerceIn(range), onChange, modifier, onValueChangeFinished = onDone, valueRange = range,
        thumb = { Box(Modifier.size(16.dp).background(Color.White, CircleShape)) },
        track = { s ->
            Canvas(Modifier.fillMaxWidth().height(3.dp)) {
                val at = ((s.value - range.start) / span).coerceIn(0f, 1f) * size.width
                drawRect(Color(0x99808080)); drawRect(accent, size = Size(at, size.height))
                marks.forEach { drawCircle(Color(0xFFFFAE00), 4.dp.toPx(), Offset(((it - range.start) / span) * size.width, size.height / 2)) }
            }
        })
}

@Composable
fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, show: String, onChange: (Float) -> Unit) = Column(Modifier.padding(horizontal = 16.dp)) {
    Text(label, Modifier.padding(top = 10.dp), fontSize = 14.sp, color = LocalContentColor.current.copy(alpha = 0.8f))
    Row(verticalAlignment = Alignment.CenterVertically) { Seek(value, range, Modifier.weight(1f), onChange = onChange); Text(show, Modifier.width(62.dp), textAlign = TextAlign.End, fontSize = 14.sp) }
}

@Composable
fun Swatches(colors: List<Int>, chosen: Int, onPick: (Int) -> Unit) = Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
    colors.forEach { c -> Box(Modifier.size(32.dp).clip(CircleShape).background(if (c == chosen) MaterialTheme.colorScheme.primary else Color(0x66999999)).clickable { onPick(c) }.padding(3.dp).clip(CircleShape).background(Color(c)), Alignment.Center) {
        if (c == chosen) Icon(Icons.Check, "Chosen", Modifier.size(18.dp), if (androidx.core.graphics.ColorUtils.calculateLuminance(c or (0xFF shl 24)) > 0.45) Color.Black else Color.White)
    } }
}

/** The dark strip with the length on a thumbnail. */
@Composable
fun Tag(text: String, modifier: Modifier = Modifier, play: Boolean = false) = Row(modifier.background(Color(0x99000000), RoundedCornerShape(1.dp)).padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
    if (play) { Icon(Icons.Play, null, Modifier.size(13.dp), Color.White); Spacer(Modifier.width(3.dp)) }
    Text(text, color = Color.White, fontSize = fixed(13), lineHeight = fixed(17), maxLines = 1, softWrap = false)
}

@Composable
fun NewBadge(modifier: Modifier = Modifier) = Text("NEW", modifier.background(Color.Red, RoundedCornerShape(2.dp)).padding(horizontal = 4.dp), color = Color.White, fontSize = 8.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold)

@Composable
fun FormatBadge(text: String, modifier: Modifier = Modifier) = Text(text, modifier.border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)).padding(horizontal = 3.dp), color = MaterialTheme.colorScheme.primary, fontSize = 10.sp, lineHeight = 13.sp)

/** Rounded buttons above the lists. */
@Composable
fun Chip(text: String, icon: ImageVector, onClick: () -> Unit) = Row(Modifier.height(tall(35)).clip(RoundedCornerShape(18.dp)).background(LocalContentColor.current.copy(alpha = 0.1f)).clickable(onClick = onClick).padding(start = 10.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(icon, null, Modifier.size(15.dp), LocalContentColor.current.copy(alpha = 0.6f)); Text(text, Modifier.padding(start = 6.dp), fontSize = 14.sp)
}

/** The text field inside a title bar. */
@Composable
fun SearchField(text: String, hint: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) = Entry(text, hint, modifier.padding(start = 6.dp, end = 4.dp), type = KeyboardType.Text, line = false, end = { if (text.isNotEmpty()) Btn(Icons.Close, "Clear", size = 20) { onChange("") } }, onChange = onChange)

/** A text box whose cursor starts exactly at its left edge, in line with the hint and the text around it. */
@Composable
fun Entry(value: String, hint: String, modifier: Modifier = Modifier, label: String? = null, secret: Boolean = false, type: KeyboardType = KeyboardType.Uri, line: Boolean = true, end: @Composable () -> Unit = {}, onChange: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    // Text set from outside puts the cursor behind it, not in front.
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().then(modifier)) {
        if (label != null) Text(label, fontSize = 12.sp, color = if (focused) scheme.primary else scheme.onSurfaceVariant)
        Row(Modifier.heightIn(min = 42.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, color = scheme.onSurfaceVariant.copy(alpha = 0.7f), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(field, { field = it; if (it.text != value) onChange(it.text) }, Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label ?: hint },
                    textStyle = TextStyle(color = LocalContentColor.current, fontSize = 16.sp, textAlign = TextAlign.Start), singleLine = true, cursorBrush = SolidColor(scheme.primary),
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None, keyboardOptions = KeyboardOptions(autoCorrectEnabled = type == KeyboardType.Text, keyboardType = if (secret) KeyboardType.Password else type))
            }
            end()
        }
        if (line) Box(Modifier.fillMaxWidth().height(if (focused) 2.dp else 1.dp).background(if (focused) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.6f)))
    }
}
