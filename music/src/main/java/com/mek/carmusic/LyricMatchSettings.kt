package com.mek.carmusic

import android.content.SharedPreferences

internal data class LyricMatchSettings(
    val enabledProviders: Set<LyricProviderId> = LyricProviderId.entries.filter { it.defaultEnabled }.toSet(),
    val includeTranslation: Boolean = true,
) {
    val summary: String
        get() = if (enabledProviders.isEmpty()) "未启用歌词源"
        else LyricProviderId.entries.filter { it in enabledProviders }.joinToString("、") { it.label }
}

internal object LyricMatchSettingsStore {
    private const val PREFIX = "lyric_source_"
    private const val INCLUDE_TRANSLATION = "lyric_include_translation"

    fun read(prefs: SharedPreferences): LyricMatchSettings {
        val enabled = LyricProviderId.entries
            .filter { prefs.getBoolean(PREFIX + it.name, it.defaultEnabled) }
            .toSet()
        return LyricMatchSettings(
            enabledProviders = enabled,
            includeTranslation = prefs.getBoolean(INCLUDE_TRANSLATION, true),
        )
    }

    fun write(prefs: SharedPreferences, settings: LyricMatchSettings) {
        val editor = prefs.edit()
        LyricProviderId.entries.forEach { editor.putBoolean(PREFIX + it.name, it in settings.enabledProviders) }
        editor.putBoolean(INCLUDE_TRANSLATION, settings.includeTranslation)
        editor.apply()
    }
}
