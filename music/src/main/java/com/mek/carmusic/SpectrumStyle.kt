package com.mek.carmusic

/**
 * Fullscreen spectrum identities. [THEME] follows the current player theme. Every other
 * style owns a fixed palette and deliberately ignores the app theme.
 */
enum class SpectrumStyle(
    val label: String,
    val description: String,
    val fixedPalette: LedPalette?,
) {
    THEME(
        "极光潮汐",
        "低音推起光浪，高音点亮浪尖，随主题变色",
        null,
    ),
    LED_EQUALIZER(
        "经典均衡器",
        "冰蓝电平灯随乐跳动，琥珀峰值缓缓回落",
        palette(0xFF050B11, 0xFF32E6BE, 0xFF3999FF, 0xFFFFC45A),
    ),
    RADIAL_CORONA(
        "日冕光环",
        "金红日珥环绕暗核，随低频舒展",
        palette(0xFF06070B, 0xFFFFB703, 0xFFFB8500, 0xFFFF006E),
    ),
    SIDE_COLUMNS(
        "星轨弧幕",
        "金色彗星沿星轨穿行，刻度跟随节拍",
        palette(0xFF100C09, 0xFFFFBE72, 0xFFB98150, 0xFFFF785A),
    ),
    PHOSPHOR_SCOPE(
        "荧光示波",
        "绿磷余辉描摹波形，光点沿声轨扫过",
        palette(
            0xFF020506, 0xFF39FF14, 0xFF1FAE0F, 0xFFB6FFB0,
            text = 0xFFD6FFD2, muted = 0xFF86D982,
        ),
    ),
    STARDUST(
        "星尘爆裂",
        "双色星云随乐流转，起音迸发星芒",
        palette(0xFF03040A, 0xFF9BF6FF, 0xFFFF006E, 0xFFFFD6A5),
    ),
    TIME_TUNNEL(
        "时光隧道",
        "霓虹棱门层层穿行，节拍点亮光轨",
        palette(0xFF02030A, 0xFF00E5FF, 0xFFFF006E, 0xFFFFD166),
    ),
    SPECTRUM_RIBBON(
        "折光弧线",
        "蓝紫光束交汇成星芒，随旋律扇形散开",
        palette(0xFF080714, 0xFFAF8CFF, 0xFF53B7FF, 0xFFFF8BC9),
    ),
    BEAT_GRID(
        "声场地平线",
        "频谱化作山脊，从落日下向前铺开",
        palette(0xFF08100E, 0xFF94E85E, 0xFF3BC9AA, 0xFFFFD26C),
    ),
    LYRA_DYNAMIC("灵动", "青绿与珊瑚色的粒子流交错起舞", palette(0xFF071014, 0xFF42D6C6, 0xFFFF7868, 0xFFE8C56A)),
    LYRA_POP("流行", "舞台光束交织，琥珀星随节奏闪耀", palette(0xFF130A20, 0xFFFF78AA, 0xFF5AD9DE, 0xFFFFC56C)),
    LYRA_ROCK("摇滚", "霓虹光柱斜穿舞台，重拍点亮频谱", palette(0xFF0A090E, 0xFFFF30C9, 0xFF33E6ED, 0xFFF6F65B)),
    LYRA_GUFENG("国风", "金线描出层峦，湖光随乐荡漾", palette(0xFF101713, 0xFFC6A15B, 0xFF789282, 0xFFE1D3AD)),
    LYRA_EMO("情绪", "心形星座随鼓点跳动，心电轨迹穿过星空", palette(0xFF0D0918, 0xFFE58BAD, 0xFF977CDE, 0xFFFFCADC)),
    LYRA_DREAM("梦境", "月光照亮花海，金色流萤随乐起伏", palette(0xFF08101C, 0xFF8FB9FF, 0xFFB999F4, 0xFFF5DDFF)),
    LYRA_OCEAN("深海", "透光水母随低频舒展，光束穿过海面", palette(0xFF04121B, 0xFF57D8D1, 0xFF4389D3, 0xFFB6FFF0)),
    LYRA_CYBER("赛博", "霓虹落日映照城市，楼群随频段跃动", palette(0xFF080B17, 0xFF45E3E9, 0xFFB46CFC, 0xFFFF75B5));

    fun ledPalette(theme: MusicTheme): LedPalette = fixedPalette ?: theme.ledPalette()

    companion object {
        fun fromPersisted(value: String?): SpectrumStyle =
            entries.firstOrNull { it.name == value } ?: THEME
    }
}

private fun palette(
    background: Long,
    accent: Long,
    secondary: Long,
    hot: Long,
    text: Long = 0xFFF5F7FF,
    muted: Long = 0xFFA9B6CC,
): LedPalette {
    val accentInt = accent.toInt()
    val accentRgb = accentInt and 0x00FFFFFF
    return LedPalette(
        background = background.toInt(),
        accent = accentInt,
        secondary = secondary.toInt(),
        hot = hot.toInt(),
        text = text.toInt(),
        muted = muted.toInt(),
        outline = accentRgb or (0x66 shl 24),
        card = 0x24FFFFFF,
        onAccent = 0xFF080B18.toInt(),
        glow = accentRgb or (0xAA shl 24),
    )
}
