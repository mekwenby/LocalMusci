package com.mek.carmusic

import android.graphics.Color

/** Dark stage colours used only by the optional concert-LED fullscreen lyrics mode. */
data class LedPalette(
    val background: Int,
    val accent: Int,
    val secondary: Int,
    val hot: Int,
    val text: Int,
    val muted: Int,
    val outline: Int,
    val card: Int,
    val onAccent: Int,
    val glow: Int,
)

internal fun MusicTheme.ledPalette(): LedPalette = when (this) {
    MusicTheme.CITY, MusicTheme.ORBITAL, MusicTheme.TRAILS, MusicTheme.BLADE_WORLD, MusicTheme.TREASURY, MusicTheme.SABER -> LedPalette(
        background, accent, secondary, text, text, muted, withAlpha(accent, 96),
        withAlpha(text, 34), accentText, withAlpha(accent, 150),
    )
    MusicTheme.MINIMAL -> LedPalette(
        background = 0xFF05070C.toInt(),
        accent = 0xFF3A82F7.toInt(),
        secondary = 0xFF6EA8FF.toInt(),
        hot = 0xFFDCE8FF.toInt(),
        text = 0xFFF2F6FF.toInt(),
        muted = 0xFF9FB3D1.toInt(),
        outline = 0x663A82F7,
        card = 0x24FFFFFF,
        onAccent = 0xFF06101F.toInt(),
        glow = 0xAA3A82F7.toInt(),
    )
    MusicTheme.RETRO -> LedPalette(
        background = 0xFF0B0805.toInt(),
        accent = 0xFFE0A458.toInt(),
        secondary = 0xFFFF7A3D.toInt(),
        hot = 0xFFFFE7BF.toInt(),
        text = 0xFFFFF5E6.toInt(),
        muted = 0xFFC9AD8C.toInt(),
        outline = 0x66E0A458,
        card = 0x24FFFFFF,
        onAccent = 0xFF1A0D03.toInt(),
        glow = 0xAAE0A458.toInt(),
    )
    MusicTheme.AURORA -> LedPalette(
        background = 0xFF050817.toInt(),
        accent = 0xFF6FA8FF.toInt(),
        secondary = 0xFF8ED0FF.toInt(),
        hot = 0xFFEAF4FF.toInt(),
        text = 0xFFF5F8FF.toInt(),
        muted = 0xFFA6B6D4.toInt(),
        outline = 0x666FA8FF,
        card = 0x24FFFFFF,
        onAccent = 0xFF0C0620.toInt(),
        glow = 0xAA6FA8FF.toInt(),
    )
    MusicTheme.WARM -> LedPalette(
        background = 0xFF0A0E17.toInt(),
        accent = 0xFF2F6FE0.toInt(),
        secondary = 0xFF7AA7FF.toInt(),
        hot = 0xFFE4EEFF.toInt(),
        text = 0xFFF7F9FF.toInt(),
        muted = 0xFFB8C6DD.toInt(),
        outline = 0x662F6FE0,
        card = 0x24FFFFFF,
        onAccent = Color.WHITE,
        glow = 0xAA2F6FE0.toInt(),
    )
    MusicTheme.APPLE_MUSIC -> LedPalette(
        background = 0xFF08070A.toInt(),
        accent = 0xFFFA586A.toInt(),
        secondary = 0xFFD92F50.toInt(),
        hot = Color.WHITE,
        text = Color.WHITE,
        muted = 0xFFE8DDE2.toInt(),
        outline = 0x66FA586A,
        card = 0x24FFFFFF,
        onAccent = Color.WHITE,
        glow = 0xAAFA586A.toInt(),
    )
    MusicTheme.CASSETTE -> LedPalette(
        background = 0xFF120D0A.toInt(),
        accent = 0xFFD97555.toInt(),
        secondary = 0xFFC39A65.toInt(),
        hot = 0xFFF4D8B7.toInt(),
        text = 0xFFF6EBDC.toInt(),
        muted = 0xFFC4A993.toInt(),
        outline = 0x55D97555,
        card = 0x18F3EBDD,
        onAccent = 0xFF24140D.toInt(),
        glow = 0x70D97555,
    )
}
