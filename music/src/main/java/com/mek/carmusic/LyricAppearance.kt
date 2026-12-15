package com.mek.carmusic

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface

enum class LyricFont(val label: String, private val asset: String? = null) {
    AUTO("样式默认"), MODERN("现代黑体"), HEAVY("超粗黑体", "heavy.otf"), ROUND("圆体", "round.ttf"),
    SERIF("思源宋体", "serif.otf"), KAI("霞鹜文楷", "kai.ttf"), THIN("轻细黑体", "thin.otf"), MONO("等宽体");

    private var cached: Typeface? = null
    fun load(context: Context): Typeface = cached ?: when {
        asset != null -> Typeface.createFromAsset(context.assets, "lyric-fonts/$asset")
        this == MONO -> Typeface.MONOSPACE
        this == MODERN -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
        else -> Typeface.DEFAULT_BOLD
    }.also { cached = it }
}

enum class LyricInk(val label: String, val active: Int, val accent: Int) {
    ICE("月白", -1, 0xff77e6ff.toInt()),
    MINT("薄荷", 0xff91ffdf.toInt(), 0xff46e6af.toInt()),
    AMBER("琥珀", 0xffffdc99.toInt(), 0xffffb04e.toInt()),
    LILAC("浅紫", 0xffd9c2ff.toInt(), 0xffbaa1ff.toInt()),
    ROSE("蔷薇", 0xffffb6cd.toInt(), 0xffff759c.toInt()),
    BLUE("冰蓝", 0xffa7d8ff.toInt(), 0xff64b5ff.toInt()),
}

enum class WordEffect(val label: String) { FLOW("流光填色"), BOUNCE("弹跳逐字"), GLOW("发光逐字") }
enum class TranslationMode(val label: String) {
    ORIGINAL_FIRST("原文优先"), TRANSLATION_FIRST("译文优先"), ORIGINAL_ONLY("仅原文"), ROMANIZED("加罗马音")
}

/** Lyric typography and animation have their own preferences, independent of the player and stage. */
data class LyricAppearance(
    val font: LyricFont = LyricFont.AUTO,
    val ink: LyricInk = LyricInk.ICE,
    val reducedMotion: Boolean = false,
    val wordEffect: WordEffect = WordEffect.FLOW,
    val translationMode: TranslationMode = TranslationMode.ORIGINAL_FIRST,
    val translationSizePercent: Int = 75,
    val interludes: Boolean = false,
    val face: Typeface = Typeface.DEFAULT_BOLD,
) {
    val activeColor get() = ink.active
    val accentColor get() = ink.accent
    val mutedColor get() = 0xffc0ccde.toInt()

    fun resolved(context: Context, mode: LyricMode): LyricAppearance {
        val selected = if (font != LyricFont.AUTO) font else when (mode) {
            LyricMode.VERTICAL -> LyricFont.SERIF
            LyricMode.CONCERT -> LyricFont.HEAVY
            LyricMode.TYPEWRITER -> LyricFont.MONO
            else -> LyricFont.AUTO
        }
        return copy(face = selected.load(context))
    }

    fun save(editor: SharedPreferences.Editor) {
        editor.putString("lyric_font", font.name).putString("lyric_ink", ink.name)
            .putBoolean("lyric_reduce_motion", reducedMotion).putString("lyric_word_effect", wordEffect.name)
            .putString("lyric_translation", translationMode.name).putInt("lyric_translation_size", translationSizePercent)
            .putBoolean("lyric_interludes", interludes)
    }

    companion object {
        fun read(p: SharedPreferences) = LyricAppearance(
            font = LyricFont.entries.firstOrNull { it.name == p.getString("lyric_font", null) } ?: LyricFont.AUTO,
            ink = LyricInk.entries.firstOrNull { it.name == p.getString("lyric_ink", null) } ?: LyricInk.ICE,
            reducedMotion = p.getBoolean("lyric_reduce_motion", false),
            wordEffect = WordEffect.entries.firstOrNull { it.name == p.getString("lyric_word_effect", null) } ?: WordEffect.FLOW,
            translationMode = TranslationMode.entries.firstOrNull { it.name == p.getString("lyric_translation", null) } ?: TranslationMode.ORIGINAL_FIRST,
            translationSizePercent = p.getInt("lyric_translation_size", 75).coerceIn(50, 110),
            interludes = p.getBoolean("lyric_interludes", false),
        )
    }
}
