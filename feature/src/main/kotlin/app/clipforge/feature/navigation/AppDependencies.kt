package app.clipforge.feature.navigation

import app.clipforge.core.model.MediaEngine
import app.clipforge.core.model.ProjectArchivePort
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.SettingsRepository
import app.clipforge.feature.export.ExportRepository
import app.clipforge.media.api.AudioMixdownPort
import app.clipforge.media.api.ExportPreflightPort
import app.clipforge.media.api.ExportServicePort
import app.clipforge.media.api.ExportValidationPort
import app.clipforge.media.api.FrameExtractor
import app.clipforge.media.api.MediaProbing
import app.clipforge.media.api.PreviewSession
import app.clipforge.media.api.ResourceWatching
import app.clipforge.media.api.TextMeasurement
import app.clipforge.media.api.ThumbnailSource
import app.clipforge.media.api.WaveformSource
import java.io.File

/**
 * AppDependencies: the SOLE composition seam between :app and :feature (Phase 1.2). Every
 * app-scoped dependency is constructed ONCE in the application's composition root and flows
 * through this interface — :feature never reaches a static singleton (ServiceLocator,
 * ExportRepository.shared and the database provider are gone) and never constructs engine
 * parts itself (the engine ports come from the same graph).
 */
interface AppDependencies {
    /** Single app-scoped project repository (Room + atomic files in :data). */
    val projectRepository: ProjectRepository

    /** Single app-scoped settings repository (DataStore in :data). */
    val settingsRepository: SettingsRepository

    /** .clipforge archive/import implementation (:data ProjectArchiver). */
    val archivePort: ProjectArchivePort

    /** The engine family aggregate (identity/logs); the parts below come from it. */
    val mediaEngine: MediaEngine

    /** Export engine over both backends (Transformer + GL composition). */
    val exportEngine: ExportServicePort

    /** Output validation (duration/tracks/samples) for finished exports. */
    val outputValidator: ExportValidationPort

    /** Export pre-flight checks (storage, codec bounds, missing sources, routing). */
    val exportPreflight: ExportPreflightPort

    /** Audio-only (WAV) mixdown used by the audio export path. */
    val audioMixdown: AudioMixdownPort

    /** Media probing + device codec capabilities. */
    val mediaProber: MediaProbing

    /** Sweeps unreferenced app media (stickers, LUTs, export scratch) for the settings screen. */
    val mediaJanitor: app.clipforge.core.model.MediaJanitorPort

    /**
     * The process-wide export state machine — ONE instance, injected into ExportScreen and
     * ExportService (the old ExportRepository.shared static is gone).
     */
    val exportRepository: ExportRepository

    // Editor-scoped engine parts (a factory = one instance per EditorViewModel).

    /** One preview session per editor (owns EGL + decoders; released with the ViewModel). */
    val previewSessionFactory: () -> PreviewSession

    /** Thermal/memory pressure watcher for the editor's performance governor. */
    val resourceWatchFactory: () -> ResourceWatching

    /** Text bounds measurement shared by the selection frame and the PiP overlay. */
    val textMeasurement: TextMeasurement

    /** Freeze-frame extraction (freeze-frame-at-playhead tool). */
    val frameExtractor: FrameExtractor

    /** Timeline thumbnails with the caller's disk cache dir. */
    val thumbnailSourceFactory: (diskCacheDir: File) -> ThumbnailSource

    /** Waveform peaks with the caller's cache dir. */
    val waveformSourceFactory: (cacheDir: File) -> WaveformSource
}

/**
 * Process-wide accessor for Android-constructed components (Services, Applications) that
 * cannot receive constructor arguments. :app's Application implements it at boot;
 * ExportService resolves its dependencies through it.
 */
interface AppDependenciesProvider {
    fun appDependencies(): AppDependencies
}
