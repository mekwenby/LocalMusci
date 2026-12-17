package com.mek.carmusic

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable

enum class PlayerArtworkStyle { FLAT_COVER, VINYL, CASSETTE, APPLE, FUTURE }

enum class MusicTheme(
    val label: String, val description: String,
    val background: Int, val panel: Int, val text: Int, val muted: Int, val accent: Int,
    val secondary: Int, val light: Boolean = false,
    val flatChrome: Boolean = false,
    val playerArtwork: PlayerArtworkStyle = PlayerArtworkStyle.VINYL,
) {
    MINIMAL("极简深色", "石墨黑 · 冰蓝", c("#0C0F14"), c("#181D25"), c("#F5F9FF"), c("#A5B1C3"), c("#83CEFF"), c("#4D9BF5"),
        flatChrome = true, playerArtwork = PlayerArtworkStyle.FLAT_COVER),
    RETRO("复古黑胶", "暖黑 · 香槟金", c("#171311"), c("#29221D"), c("#FFF3DE"), c("#C7B5A2"), c("#EBC68F"), c("#C88C5D"),
        flatChrome = true, playerArtwork = PlayerArtworkStyle.VINYL),
    AURORA("极光磨砂", "蓝紫渐变 · 冰晶玻璃", c("#0B1026"), c("#1C2544"), c("#F7F7FF"), c("#B5C5E4"), c("#8CEDFF"), c("#BD9AFF"),
        flatChrome = true, playerArtwork = PlayerArtworkStyle.FLAT_COVER),
    WARM("暖色浅色", "象牙白 · 湖蓝", c("#F8F4EB"), c("#FFFEFA"), c("#28211C"), c("#706258"), c("#2169D7"), c("#6195DA"),
        light = true, flatChrome = true, playerArtwork = PlayerArtworkStyle.FLAT_COVER),
    APPLE_MUSIC("Apple Music 风格", "白瓷 · 玫红 · 专辑取色", c("#F5F5F7"), Color.WHITE, c("#19191C"), c("#68686F"), c("#D42548"), c("#FA586A"),
        light = true, playerArtwork = PlayerArtworkStyle.APPLE),
    CASSETTE("卡带随身听", "奶油白 · 朱红 · 机械按键", c("#F2E6D3"), c("#FFF8EB"), c("#302822"), c("#745C49"), c("#B93C22"), c("#DB9255"),
        light = true, playerArtwork = PlayerArtworkStyle.CASSETTE),
    CITY("赛博都市", "雨夜列车 · 玫红霓虹", c("#080A14"), c("#151827"), c("#F7F8FF"), c("#B7C1D7"), c("#FF437B"), c("#56E9FF"),
        flatChrome = true, playerArtwork = PlayerArtworkStyle.FUTURE),
    ORBITAL("星舰仪表", "金属舷窗 · 琥珀背光", c("#0B0D10"), c("#1C2024"), c("#F5F7F8"), c("#B9C2C9"), c("#FF862E"), c("#FFB461"),
        flatChrome = true, playerArtwork = PlayerArtworkStyle.FUTURE),
    TRAILS("霓虹光轨", "光纤双环 · 六色光谱", c("#050B0C"), c("#111C1C"), c("#F5FDFA"), c("#AEC3C2"), c("#ADFF68"), c("#5DE7DF"),
        flatChrome = true, playerArtwork = PlayerArtworkStyle.FUTURE),
    BLADE_WORLD("无限剑制", "赤铜暮色 · 无尽剑丘", c("#100E12"), c("#25191B"), c("#FFF1DF"), c("#C5AC9D"), c("#FF6038"), c("#E7A45D"),
        flatChrome = true, playerArtwork = PlayerArtworkStyle.FUTURE),
    TREASURY("王之财宝", "黄金王座 · 乌鲁克之夜", c("#060810"), c("#141B2C"), c("#FFF6DF"), c("#C4BEAF"), c("#FFDA88"), c("#ED5350"),
        flatChrome = true, playerArtwork = PlayerArtworkStyle.FUTURE),
    SABER("誓约胜利", "Saber · 银甲湖光", c("#061326"), c("#122743"), c("#F5FAFF"), c("#B2C8DD"), c("#8FF4DF"), c("#FFDA83"),
        flatChrome = true, playerArtwork = PlayerArtworkStyle.FUTURE);

    internal val hasPoster get() = this == BLADE_WORLD || this == TREASURY || this == SABER
    internal val artworkBehindHeader get() = this == CITY || hasPoster
    internal val hasSongSpectra get() = this == TREASURY || this == SABER
    internal fun songSpectrumKey(trackId: Long) = when (this) {
        TREASURY -> "treasury_song_$trackId"
        SABER -> "saber_song_$trackId"
        else -> null
    }
    internal val spectrumKey get() = when (this) {
        BLADE_WORLD -> "blade_world_spectrum_style"
        TREASURY -> "treasury_spectrum_style"
        SABER -> "saber_spectrum_style"
        else -> "spectrum_style"
    }
    internal fun spectrumSelection(saved: String?) =
        SpectrumStyle.entries.firstOrNull { it.name == saved } ?: when (this) {
            BLADE_WORLD -> SpectrumStyle.BLADE_RIDGE
            TREASURY -> SpectrumStyle.TREASURY_GATES
            SABER -> SpectrumStyle.SABER_LIGHT
            else -> SpectrumStyle.SPRING
        }

    val cardRadiusDp: Int get() = when (this) {
        AURORA -> 21
        CASSETTE, RETRO -> 13
        CITY, ORBITAL, BLADE_WORLD, TREASURY, SABER -> 9
        TRAILS -> 23
        else -> 17
    }
    val dialogRadiusDp: Int get() = if (flatChrome) 22 else 18
    val navPillRadiusDp: Int get() = if (flatChrome) 14 else 12
    val outline: Int get() = if (this == CASSETTE) c("#D8C4AC") else blend(panel, muted, .23f)
    val accentText: Int get() = when (this) {
        MINIMAL, AURORA, RETRO, ORBITAL, TRAILS, BLADE_WORLD, TREASURY, SABER -> background
        else -> Color.WHITE
    }
    val playerText: Int get() = if (this == APPLE_MUSIC) Color.WHITE else text
    val playerMuted: Int get() = if (this == APPLE_MUSIC) c("#EBE7EC") else muted
    val playerAccent: Int get() = if (this == APPLE_MUSIC) Color.WHITE else accent
    val playerOutline: Int get() = if (this == APPLE_MUSIC) 0x50FFFFFF else outline
    fun playerCard(radius: Float) = if (this == APPLE_MUSIC) GradientDrawable().apply {
        cornerRadius = radius; setColor(0x23FFFFFF); setStroke(1, 0x36FFFFFF)
    } else card(radius)

    /** Tonal surface for controls nested inside a card, where a same-color panel would disappear. */
    fun control(radius: Float) = if (flatChrome) GradientDrawable().apply {
        cornerRadius = radius
        if (this@MusicTheme == AURORA) {
            orientation = GradientDrawable.Orientation.TL_BR
            colors = intArrayOf(0x35E9F8FF, 0x1AAB9BFF)
            setStroke(1, 0x40E5F6FF)
        } else setColor(blend(panel, text, if (light) .065f else .09f))
    } else card(radius)

    fun card(radius: Float, selected: Boolean = false) = GradientDrawable().apply {
        cornerRadius = radius
        when {
            this@MusicTheme == AURORA -> {
                // Cool highlights and a translucent tint let the static aurora show through.
                orientation = GradientDrawable.Orientation.TL_BR
                colors = if (selected) intArrayOf(0xE3355479.toInt(), 0xD734325A.toInt())
                    else intArrayOf(0xDC283959.toInt(), 0xD51E2344.toInt(), 0xDB302A54.toInt())
                setStroke(if (selected) 2 else 1, if (selected) accent else 0x38DBEAFF)
            }
            this@MusicTheme == RETRO -> {
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                colors = if (selected) intArrayOf(c("#4C392A"), c("#35281E"))
                    else intArrayOf(c("#2D2621"), panel)
                setStroke(if (selected) 2 else 1, if (selected) accent else 0x33E5BC83)
            }
            this@MusicTheme == CASSETTE -> {
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                colors = intArrayOf(c("#FFFCF5"), panel, c("#F6EAD8"))
                setStroke(if (selected) 2 else 1, if (selected) accent else outline)
            }
            this@MusicTheme == APPLE_MUSIC -> {
                setColor(panel)
                if (selected) setStroke(2, accent)
            }
            flatChrome -> {
                setColor(if (selected) blend(panel, accent, .14f) else panel)
                if (selected) setStroke(2, accent)
            }
            else -> {
                setColor(panel)
                setStroke(if (selected) 2 else 1, if (selected) accent else outline)
            }
        }
    }
    fun backdrop() = when (this) {
        SABER -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(c("#102B50"), background, c("#0D2239"), c("#071729")))
        TREASURY -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(c("#151D31"), background, c("#0D1323"), c("#080B14")))
        BLADE_WORLD -> GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(c("#381C19"), c("#191116"), background, c("#21151A")))
        CITY -> GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(c("#101D34"), c("#110E20"), c("#080A14"), c("#180F20")))
        ORBITAL -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(c("#191C20"), background))
        TRAILS -> GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(c("#0E2121"), c("#060D0D"), c("#081915")))
        AURORA -> GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(c("#143758"), c("#151B3E"), c("#2D2051"), c("#111733")))
        RETRO -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(c("#221B15"), background, c("#110F0D")))
        CASSETTE -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(c("#FBF4E9"), background, c("#EAD7BC")))
        else -> GradientDrawable().apply { setColor(background) }
    }
}

/** The key cap sinks into the socket without changing the control's hit area. */
internal fun MusicTheme.cassetteKey(radius: Float, primary: Boolean = false): Drawable {
    val keyRadius = radius.coerceAtLeast(0f)
    val depth = (keyRadius * .24f).toInt().coerceAtLeast(1)
    val face = if (primary) accent else panel
    fun cap(down: Boolean): Drawable {
        val socket = GradientDrawable().apply {
            cornerRadius = keyRadius
            setColor(if (primary) c("#822815") else c("#BEA17E"))
        }
        val color = if (down) blend(face, c("#613623"), .14f) else face
        val surface = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(blend(color, Color.WHITE, if (primary) .17f else .48f), color, blend(color, c("#9D7658"), .1f)),
        ).apply {
            cornerRadius = keyRadius
            setStroke(1, if (primary) c("#AC371E") else c("#D8C1A2"))
        }
        return LayerDrawable(arrayOf(socket, surface)).apply {
            setLayerInset(1, 0, if (down) depth else 0, 0, if (down) 0 else depth)
            setPaddingMode(LayerDrawable.PADDING_MODE_STACK)
        }
    }
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), cap(true))
        addState(intArrayOf(), cap(false))
    }
}

private fun c(value: String) = Color.parseColor(value)
internal fun blend(a: Int, b: Int, ratio: Float): Int = Color.rgb(
    (Color.red(a) * (1 - ratio) + Color.red(b) * ratio).toInt(),
    (Color.green(a) * (1 - ratio) + Color.green(b) * ratio).toInt(),
    (Color.blue(a) * (1 - ratio) + Color.blue(b) * ratio).toInt(),
)
