package app.clipforge

import android.app.Application
import android.util.Log
import app.clipforge.data.archive.ProjectArchiver
import app.clipforge.data.repository.RepositoryOverrides
import app.clipforge.data.repository.RoomProjectRepository
import app.clipforge.data.db.ClipForgeDatabase
import app.clipforge.data.settings.DataStoreSettingsRepository
import app.clipforge.data.storage.AppMediaJanitor
import app.clipforge.feature.export.ExportRepository
import app.clipforge.feature.navigation.AppDependencies
import app.clipforge.feature.navigation.AppDependenciesProvider
import app.clipforge.media.DefaultMediaEngine
import app.clipforge.media.api.AudioMixdownPort
import app.clipforge.media.api.ResourceWatching
import app.clipforge.media.export.ExportPreFlight
import app.clipforge.media.monitor.ResourceMonitor
import app.clipforge.media.source.ThumbnailCoverRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Boot site and THE composition root (Phase 1.2): every app-scoped dependency — repository,
 * settings, archive port, engine parts and the export state machine — is constructed HERE,
 * once, and flows through [AppDependencies]. The static singletons this used to lean on
 * (ServiceLocator, ExportRepository.shared, the database provider) are gone.
 */
class ClipForgeApplication : Application(), AppDependenciesProvider {

    private val appScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /**
     * The ONE repository instance, kept TYPED so the boot-time crash-recovery call
     * (recoverAfterCrash — a RoomProjectRepository member, not on the ProjectRepository
     * port) does not need a cast and cannot drift out of sync with the graph below.
     */
    private val roomProjectRepository: RoomProjectRepository by lazy {
        val app = this@ClipForgeApplication
        RoomProjectRepository(
            context = app,
            overrides = RepositoryOverrides(
                // The ONE Room database — injected into the repository (no global provider).
                // Direct class reference (the OLD `app.clipforge.…` spelling resolved `app` to the
                // LOCAL val and never compiled); the import makes it unambiguous.
                database = ClipForgeDatabase.build(app),

                // Phase 1.2: the cover renderer is a CONSTRUCTOR dependency now — the order-dependent
                // installCoverRenderer hook could silently leave covers null forever.
                coverRenderer = ThumbnailCoverRenderer(app)
            ),
        )
    }

    private val projectArchiver by lazy { ProjectArchiver(this) }

    /** The lazily built graph; every member is a process-wide singleton. */
    private val dependencies: AppDependencies by lazy {
        val app = this@ClipForgeApplication
        val projectRepository = roomProjectRepository

        // The engine parts the editor needs, all from the DefaultMediaEngine facade.
        val prober = DefaultMediaEngine.prober(app)
        val exportEngine = DefaultMediaEngine.exportEngine(app)
        val outputValidator = DefaultMediaEngine.outputValidator(app)
        val textMeasurement = DefaultMediaEngine.textRenderer(app)
        val frameExtractor = DefaultMediaEngine.freezeFrameExtractor(app)
        // One mixdown for the dependency and the export repository alike.
        val audioMixdown = DefaultMediaEngine.audioMixdown(app)

        object : AppDependencies {
            override val projectRepository = projectRepository
            override val settingsRepository = DataStoreSettingsRepository(app)
            override val archivePort = projectArchiver
            override val mediaEngine = DefaultMediaEngine
            override val exportEngine = exportEngine
            override val outputValidator = outputValidator
            override val exportPreflight = ExportPreFlight
            override val audioMixdown: AudioMixdownPort = audioMixdown
            override val mediaProber = prober
            override val mediaJanitor = AppMediaJanitor(app.filesDir, app.cacheDir)
            override val exportRepository = ExportRepository(
                app,
                prober = prober,
                projectRepository = projectRepository,
                exportEngine = exportEngine,
                validator = outputValidator,
                preflight = ExportPreFlight,
                audioMixdown = audioMixdown,
            )
            override val previewSessionFactory = { DefaultMediaEngine.previewController(app) }
            override val resourceWatchFactory: () -> ResourceWatching = { ResourceMonitor(app) }
            override val textMeasurement = textMeasurement
            override val frameExtractor = frameExtractor
            override val thumbnailSourceFactory = { diskCacheDir: File ->
                DefaultMediaEngine.thumbnailProvider(app, diskCacheDir)
            }
            override val waveformSourceFactory = { cacheDir: File ->
                DefaultMediaEngine.waveformProvider(cacheDir)
            }
        }
    }

    override fun appDependencies(): AppDependencies = dependencies

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            enableStrictMode()
        }
        // Crash recovery: rewrite a main project file left corrupt by an interrupted
        // save from its .bak. Disk + Room I/O — run on IO, never blocking app startup.
        appScope.launch {
            runCatching { roomProjectRepository.recoverAfterCrash() }
                .onFailure { Log.w(TAG, "crash recovery failed", it) }
            // Orphaned export temps: an export killed by process death leaves its
            // encode/mixdown files behind (the failure paths that normally delete them —
            // ExportRepository.cleanupTemp — never ran). At process start no export can be
            // running, so every `export_`-prefixed file in cacheDir is garbage
            // (export_<ts>.mp4 + export_mix_<ts>.wav; the same prefix filter cleanupTemp
            // uses on its own failure paths).
            runCatching {
                cacheDir.listFiles()
                    ?.filter { it.isFile && it.name.startsWith("export_") }
                    ?.forEach { it.delete() }
            }.onFailure { Log.w(TAG, "export temp cleanup failed", it) }
            // Media of an archive import that died with the process: nothing imports at app
            // start, so a tree that still carries the import marker is abandoned (the archiver
            // also sweeps before every import).
            runCatching { projectArchiver.purgeAbandonedImports() }
                .onFailure { Log.w(TAG, "abandoned import cleanup failed", it) }
        }
    }

    private companion object {
        const val TAG = "ClipForgeApp"
    }

    /** Development-only strict mode: catches I/O and slow calls on the main thread. */
    private fun enableStrictMode() {
        android.os.StrictMode.setThreadPolicy(
            android.os.StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyLog()
                .build()
        )
        android.os.StrictMode.setVmPolicy(
            android.os.StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectLeakedSqlLiteObjects()
                .penaltyLog()
                .build()
        )
    }
}
