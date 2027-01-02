package app.clipforge.core.model.settings

/**
 * User-facing settings (plan promoted from :data so the
 * [app.clipforge.core.model.SettingsRepository] contract is Android-free and consumable from
 * every module).
 */
data class AppSettings(
    val themeMode: ThemeMode = AppSettingsDefaults.THEME_MODE,
    val accentId: String = AppSettingsDefaults.ACCENT_ID,
    val previewQuality: PreviewQuality = AppSettingsDefaults.PREVIEW_QUALITY,
    val performanceMode: PerformanceMode = AppSettingsDefaults.PERFORMANCE_MODE,
    /** UI language: "system" | "en" | "ar". */
    val appLanguage: String = AppSettingsDefaults.APP_LANGUAGE,
    /** Show playback performance text over the preview (default off). */
    val showPreviewPerf: Boolean = AppSettingsDefaults.SHOW_PREVIEW_PERF,
) {
    enum class ThemeMode { AUTO, DARK, LIGHT }
    enum class PreviewQuality { LOW, MEDIUM, HIGH }
    enum class PerformanceMode { BALANCED, QUALITY, BATTERY }

    companion object {
        const val LANGUAGE_SYSTEM = "system"
        const val LANGUAGE_ENGLISH = "en"
        const val LANGUAGE_ARABIC = "ar"

        /** True for one of the three supported language codes. */
        fun languageIsValid(value: String): Boolean =
            value == LANGUAGE_SYSTEM || value == LANGUAGE_ENGLISH || value == LANGUAGE_ARABIC
    }
}

object AppSettingsDefaults {
    val THEME_MODE = AppSettings.ThemeMode.AUTO
    const val ACCENT_ID = "emerald"     // product decision #59
    val PREVIEW_QUALITY = AppSettings.PreviewQuality.MEDIUM
    val PERFORMANCE_MODE = AppSettings.PerformanceMode.BALANCED
    const val APP_LANGUAGE = AppSettings.LANGUAGE_SYSTEM
    const val SHOW_PREVIEW_PERF = false
}
