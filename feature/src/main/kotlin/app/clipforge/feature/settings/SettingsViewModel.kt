package app.clipforge.feature.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.clipforge.core.model.settings.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Settings ViewModel over DataStore: theme, accent, preview quality, performance mode, cache
 * clean, about info.
 */
class SettingsViewModel(
    application: Application,
    // Injected by the caller (app composition root) — was a ServiceLocator lookup inside the
    // ViewModel.
    private val repo: app.clipforge.core.model.SettingsRepository,
    // Optional so tests and the default factory need no data layer; the settings screen passes it.
    private val mediaJanitor: app.clipforge.core.model.MediaJanitorPort? = null,
) : AndroidViewModel(application) {

    val settings: StateFlow<AppSettings> = repo.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    private val _cacheFreedBytes = MutableStateFlow<Long?>(null)
    val cacheFreedBytes: StateFlow<Long?> = _cacheFreedBytes

    fun setThemeMode(mode: AppSettings.ThemeMode) = viewModelScope.launch { repo.setThemeMode(mode) }
    fun setAccent(id: String) = viewModelScope.launch { repo.setAccent(id) }
    fun setPreviewQuality(q: AppSettings.PreviewQuality) = viewModelScope.launch { repo.setPreviewQuality(q) }
    fun setPerformanceMode(m: AppSettings.PerformanceMode) = viewModelScope.launch { repo.setPerformanceMode(m) }
    fun setShowPreviewPerf(enabled: Boolean) = viewModelScope.launch { repo.setShowPreviewPerf(enabled) }
    /**
     * P3.14: AWAIT-completion variant — the caller's `recreate()` must run only AFTER the
     * language code actually landed in DataStore (the old fire-and-forget launch raced: the
     * activity recreated BEFORE the write, attachBaseContext re-read the OLD locale and the
     * switch appeared to do nothing). [onSaved] runs after persistence (viewModelScope is
     * Main-dispatched — the callback is on the UI thread).
     */
    fun setAppLanguage(code: String, onSaved: () -> Unit = {}) = viewModelScope.launch {
        repo.setAppLanguage(code)
        onSaved()
    }

    fun cleanCache() = viewModelScope.launch {
        val app = getApplication<Application>()
        // The caches the app ACTUALLY writes are cacheDir/timeline-thumbs (TimelineVisuals) and
        // cacheDir/waveforms (TimelineVisuals/ WaveformProvider) — cacheDir/thumbnails was a directory
        // nothing ever wrote to, so "Clean cache" freed ~0 bytes. walkBottomUp + deleteRecursively are
        // blocking disk I/O proportional to cache size — off the main thread (viewModelScope is Main).
        val freed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            var bytes = 0L
            listOf("timeline-thumbs", "waveforms", "thumbnails", "cover-thumbs").forEach { dir ->
                val d = java.io.File(app.cacheDir, dir)
                if (d.exists()) {
                    bytes += d.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
                    d.deleteRecursively()
                }
            }
            // Stickers, drawings, LUTs and export scratch no saved project references.
            bytes + (mediaJanitor?.sweepOrphans() ?: 0L)
        }
        _cacheFreedBytes.value = freed
    }

    companion object {
        fun factory(
            app: Application,
            settingsRepository: app.clipforge.core.model.SettingsRepository,
            mediaJanitor: app.clipforge.core.model.MediaJanitorPort? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                SettingsViewModel(app, settingsRepository, mediaJanitor) as T
        }
    }
}
