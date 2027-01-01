package app.clipforge.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.clipforge.core.model.SettingsRepository
import app.clipforge.core.model.settings.AppSettings
import app.clipforge.core.model.settings.AppSettingsDefaults
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "clipforge_settings")

/** DataStore-backed settings repository. */
class DataStoreSettingsRepository(private val context: Context) : SettingsRepository {

    private object Keys {
        val THEME = stringPreferencesKey("theme_mode")
        val ACCENT = stringPreferencesKey("accent_id")
        val PREVIEW = stringPreferencesKey("preview_quality")
        val PERFORMANCE = stringPreferencesKey("performance_mode")
        val LANGUAGE = stringPreferencesKey("app_language")
        val SHOW_PREVIEW_PERF = booleanPreferencesKey("show_preview_perf")
    }

    override val settings: Flow<AppSettings> = context.dataStore.data
        .catch { e ->
            // An unreadable/corrupted preferences file (IOException during migration or a
            // failed read) must degrade to DEFAULTS, not crash every collector forever —
            // the next successful write heals the file.
            if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw e
        }
        .map { prefs ->
        AppSettings(
            themeMode = prefs[Keys.THEME]?.let { runCatching { AppSettings.ThemeMode.valueOf(it) }.getOrNull() }
                ?: AppSettingsDefaults.THEME_MODE,
            accentId = prefs[Keys.ACCENT] ?: AppSettingsDefaults.ACCENT_ID,
            previewQuality = prefs[Keys.PREVIEW]?.let { runCatching { AppSettings.PreviewQuality.valueOf(it) }.getOrNull() }
                ?: AppSettingsDefaults.PREVIEW_QUALITY,
            performanceMode = prefs[Keys.PERFORMANCE]?.let { runCatching { AppSettings.PerformanceMode.valueOf(it) }.getOrNull() }
                ?: AppSettingsDefaults.PERFORMANCE_MODE,
            appLanguage = prefs[Keys.LANGUAGE]?.takeIf { AppSettings.languageIsValid(it) }
                ?: AppSettingsDefaults.APP_LANGUAGE,
            showPreviewPerf = prefs[Keys.SHOW_PREVIEW_PERF] ?: AppSettingsDefaults.SHOW_PREVIEW_PERF,
        )
    }

    override suspend fun current(): AppSettings = settings.first()

    override suspend fun setThemeMode(mode: AppSettings.ThemeMode) = edit { it[Keys.THEME] = mode.name }
    override suspend fun setAccent(id: String) = edit { it[Keys.ACCENT] = id }
    override suspend fun setPreviewQuality(quality: AppSettings.PreviewQuality) =
        edit { it[Keys.PREVIEW] = quality.name }
    override suspend fun setPerformanceMode(mode: AppSettings.PerformanceMode) =
        edit { it[Keys.PERFORMANCE] = mode.name }
    override suspend fun setShowPreviewPerf(enabled: Boolean) =
        edit { it[Keys.SHOW_PREVIEW_PERF] = enabled }
    override suspend fun setAppLanguage(language: String) {
        // Persist only VALID codes: a garbage value (legacy bug, hand-edited file) would
        // otherwise round-trip forever and the MainActivity recreate gate also refuses it.
        require(AppSettings.languageIsValid(language)) { "Invalid app language code: $language" }
        edit { it[Keys.LANGUAGE] = language }
    }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.dataStore.edit(block)
    }
}
