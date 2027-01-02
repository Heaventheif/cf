package app.clipforge.core.model

import app.clipforge.core.model.settings.AppSettings
import kotlinx.coroutines.flow.Flow

/**
 * Pure :core-model (Android-free): ViewModels and app code program against this seam; :data's
 * DataStoreSettingsRepository is the implementation and ServiceLocator the single app-scoped
 * source.
 */
interface SettingsRepository {

    /** Live settings; emits the current value immediately and on every change. */
    val settings: Flow<AppSettings>

    /** One-shot read of the current settings. */
    suspend fun current(): AppSettings

    // setters
    suspend fun setThemeMode(mode: AppSettings.ThemeMode)
    suspend fun setAccent(id: String)
    suspend fun setPreviewQuality(quality: AppSettings.PreviewQuality)
    suspend fun setPerformanceMode(mode: AppSettings.PerformanceMode)
    suspend fun setAppLanguage(language: String)
    /** Shows the playback performance pill over the preview (default off). */
    suspend fun setShowPreviewPerf(enabled: Boolean) {}
}
