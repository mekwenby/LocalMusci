package com.mek.carmusic

/** How the fullscreen page presents synced lyrics. [SCROLL] keeps the original ListView. */
enum class LyricMode(val label: String, val description: String) {
    DUAL("双行接唱", "当前句放大，下一句接替上移"),
    SCROLL("居中滚动", "居中跟随，边缘渐隐"),
    LEFT("左对齐滚动", "靠左排列，逐行错落上移"),
    FOCUS("三行聚焦", "保留前后句，聚焦当前行"),
    SINGLE("单行大字", "当前句大字淡入淡出"),
    CINEMA("电影字幕", "字幕沉在下方，留出上方空间"),
    WORD("逐字点亮", "优先逐字时间，普通歌词按句估算"),
    KARAOKE("逐行卡拉 OK", "按句长连续填色"),
    BILINGUAL("双语字幕", "原文与译文同步，缺译文时显示原文"),
    DUET("对唱分屏", "按歌手标记分侧，合唱居中"),
    POSTER("海报大字", "短句分层，突出重点词"),
    CONCERT("演唱会巨幕", "粗体大字，随音乐强弱舒展"),
    VERTICAL("竖排诗笺", "纵向排字，自右向左换列"),
    FLOAT("悬浮歌词", "相邻歌词向远处淡出"),
    TYPEWRITER("磁带打字机", "光标跟随文字逐字显现"),
    STARS("星河文字", "换句时星尘聚散"),
    VINYL("黑胶圆弧", "当前句水平，前后句沿弧线排列"),
    WAVE("声波文字", "文字跟随音量轻微起伏"),
    PAGE("翻页歌词", "每页数句，按段翻页"),
    SPECTRUM_ONLY("纯频谱", "隐藏歌词，只看频谱");

    val scrolling get() = this == SCROLL || this == LEFT

    companion object {
        fun fromPersisted(value: String?): LyricMode =
            entries.firstOrNull { it.name == value } ?: SCROLL
    }
}

internal object LyricTiming {
    const val FALLBACK_LINE_MS = 4_000L

    /** Milliseconds before the next entrance, zero for the outro. No speculative breaks in ordinary lines. */
    fun rest(lines: List<LyricLine>, position: Long, duration: Long): Long? {
        if (lines.isEmpty()) return null
        var lo = 0
        var hi = lines.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= position) lo = mid + 1 else hi = mid
        }
        val current = lines.getOrNull(lo - 1)
        val next = lines.getOrNull(lo)
        val end = next?.timeMs ?: duration
        val start = when {
            current == null -> 0L
            current.text.isBlank() -> current.timeMs
            current.words.lastOrNull()?.endMs != null -> current.words.last().endMs!!
            end - current.timeMs >= 14_000 -> current.timeMs + 8_000
            else -> return null
        }
        if (end - start < 4_000 || position < start || position >= end) return null
        return if (next == null || next.text.isBlank()) 0L else end - position
    }

    /** End of a lyric line: next line, then track duration, then a 4 s fallback. */
    fun lineEndMs(lines: List<LyricLine>, index: Int, durationMs: Long): Long {
        if (index !in lines.indices) return FALLBACK_LINE_MS
        val start = lines[index].timeMs
        val next = lines.getOrNull(index + 1)?.timeMs ?: 0L
        if (next > start) return next
        if (durationMs > start) return durationMs
        return start + FALLBACK_LINE_MS
    }

    fun fraction(positionMs: Long, startMs: Long, endMs: Long): Float {
        if (endMs <= startMs) return if (positionMs >= startMs) 1f else 0f
        return ((positionMs - startMs).toFloat() / (endMs - startMs).toFloat()).coerceIn(0f, 1f)
    }
}
