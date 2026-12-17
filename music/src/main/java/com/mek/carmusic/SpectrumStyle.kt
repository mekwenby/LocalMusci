package com.mek.carmusic

/** Persistent fullscreen spectrum identities. Each stage has its own palette. */
enum class SpectrumStyle(
    val label: String,
    val description: String,
    val fixedPalette: LedPalette,
) {
    SPRING("春", "花枝随低音舒展，粉色花瓣乘风飘落", palette(0xFF101E28, 0xFFFFA8C6, 0xFF72DAC0, 0xFFFFE3AC)),
    SUMMER("夏", "落日映照碧海，节拍推起层层浪花", palette(0xFF04253F, 0xFF42E7E4, 0xFF4294F1, 0xFFFFD571)),
    AUTUMN("秋", "金色山林随旋律起伏，鼓点卷起枫叶", palette(0xFF241321, 0xFFFF9253, 0xFFE55745, 0xFFFFD587)),
    WINTER("冬", "低音托起冰峰，高音点亮漫天飞雪", palette(0xFF071530, 0xFF99E6FF, 0xFF8799F9, 0xFFE6FCFF)),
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
    LYRA_CYBER("赛博", "霓虹落日映照城市，楼群随频段跃动", palette(0xFF080B17, 0xFF45E3E9, 0xFFB46CFC, 0xFFFF75B5)),
    BLADE_RIDGE("无限剑制 · 赤原剑脊", "金色频谱沿山脊起伏，低音从中央向两侧扩散", palette(0xFF160D12, 0xFFFF9B47, 0xFFFF5424, 0xFFFFEAB0)),
    BLADE_GEAR("无限剑制 · 熔金齿轮", "双层齿轮反向旋转，环形刻度随乐伸展", palette(0xFF190D13, 0xFFFFBA52, 0xFFE96938, 0xFFFFF4BC)),
    BLADE_PROJECTION("无限剑制 · 苍蓝投影", "冰蓝剑阵悬于夜空，剑身随各频段逐段点亮", palette(0xFF07142B, 0xFF4CEFFF, 0xFF2C9AFF, 0xFFD2FFFF)),
    BLADE_FIELD("无限剑制 · 剑之丘", "齿轮掠过暮色，剑阵随节拍亮起", palette(0xFF100E12, 0xFFFF6038, 0xFF68DFFF, 0xFFFFE3AC)),
    TREASURY_GATES("王之财宝 · 千门齐射", "金色涟漪随低音展开，刀剑长枪应声射出", palette(0xFF060810, 0xFFFFDA88, 0xFFEE9854, 0xFFFFEBAC)),
    TREASURY_CHAIN("王之财宝 · 天之锁", "青光沿着金链流动，八芒星随低音起伏", palette(0xFF031328, 0xFF7FEFDB, 0xFFE0B558, 0xFFFFE7A4)),
    TREASURY_RIFT("王之财宝 · 天地乖离", "三重黑金转轴交错旋转，重拍撕开赤色裂隙", palette(0xFF170516, 0xFFFF9174, 0xFFE62A3C, 0xFFFFDE8C)),
    SABER_LIGHT("誓约胜利 · 圣剑解放", "金色剑光随重拍升起，低音推开湖面涟漪", palette(0xFF061326, 0xFFFFDA83, 0xFF66B9FF, 0xFFFFF5D1)),
    SABER_WIND("誓约胜利 · 风王结界", "青色风旋勾勒隐形剑刃，高音卷起碎叶", palette(0xFF041A29, 0xFF75F5DF, 0xFF60AFFC, 0xFFE0FFF7)),
    SABER_AVALON("誓约胜利 · 遥远理想乡", "星光在城堡上空连成拱门，花瓣随旋律飘落", palette(0xFF121531, 0xFFD2BBFF, 0xFFFFA7C9, 0xFFFFE7A6));

    internal val isBladeScene get() = this == BLADE_RIDGE || this == BLADE_GEAR ||
        this == BLADE_PROJECTION || this == BLADE_FIELD

    internal val isTreasuryScene get() = this == TREASURY_GATES || this == TREASURY_CHAIN || this == TREASURY_RIFT
    internal val isSaberScene get() = this == SABER_LIGHT || this == SABER_WIND || this == SABER_AVALON
    internal val edgeToEdge get() = isBladeScene || isTreasuryScene || isSaberScene
    internal val shortLabel get() = label.substringAfter(" · ")

    companion object {
        fun fromPersisted(value: String?): SpectrumStyle =
            entries.firstOrNull { it.name == value } ?: SPRING
    }
}

private fun palette(
    background: Long,
    accent: Long,
    secondary: Long,
    hot: Long,
): LedPalette {
    val accentInt = accent.toInt()
    val accentRgb = accentInt and 0x00FFFFFF
    return LedPalette(
        background = background.toInt(),
        accent = accentInt,
        secondary = secondary.toInt(),
        hot = hot.toInt(),
        text = 0xFFF5F7FF.toInt(),
        muted = 0xFFA9B6CC.toInt(),
        outline = accentRgb or (0x66 shl 24),
        card = 0x24FFFFFF,
        onAccent = 0xFF080B18.toInt(),
        glow = accentRgb or (0xAA shl 24),
    )
}
