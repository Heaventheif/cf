package app.clipforge.feature.export

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.AutoSaveState
import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.ProjectSummary
import app.clipforge.core.model.SettingsRepository
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.settings.AppSettings
import app.clipforge.feature.navigation.AppDependencies
import app.clipforge.feature.navigation.AppDependenciesProvider
import app.clipforge.core.model.MediaEngine
import app.clipforge.core.model.export.BackendResult
import app.clipforge.media.api.FrameExtractor
import app.clipforge.media.api.MediaProbing
import app.clipforge.media.api.PreviewSession
import app.clipforge.media.api.ResourceWatching
import app.clipforge.media.api.TextMeasurement
import app.clipforge.media.api.ThumbnailSource
import app.clipforge.media.api.WaveformSource
import app.clipforge.media.export.ExportBackend
import app.clipforge.media.export.ExportBackendRouter
import app.clipforge.media.export.ExportEngine
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.media.export.OutputValidator
import app.clipforge.media.probe.MediaProber
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * P4.19 REGRESSION: the cancellation/terminal-notification race in [ExportService].
 *
 * THE defects: (1) the cancel path launched a waiter coroutine and called stopSelf()
 * immediately — onDestroy() cancelled the scope BEFORE the waiter posted, so the
 * cancellation notification was silently discarded on every notification-cancel;
 * (2) the cancel path and the export-completion waiter could BOTH post a terminal
 * notification for the same export (duplicates).
 *
 * The fix: the cancel path posts the CANCELLATION notification SYNCHRONOUSLY (before any
 * stopForeground/stopSelf), both posters share an exactly-once gate, and a stale cancel
 * action (nothing RUNNING) posts nothing at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ExportServiceNotificationRaceTest.TestApp::class)
class ExportServiceNotificationRaceTest {

    /** Test Application implementing [AppDependenciesProvider] for the service. */
    class TestApp : Application(), AppDependenciesProvider {

        val projectRepo: ProjectRepository = object : ProjectRepository {
            override suspend fun create(name: String) = error("not used")
            override suspend fun createInitial(project: EditorProject) = error("not used")
            override suspend fun open(projectId: String): OpenProjectResult =
                OpenProjectResult.Success(TestProjects.sampleProject())
            override suspend fun save(project: EditorProject) = Unit
            override suspend fun delete(projectId: String) = Unit
            override suspend fun rename(projectId: String, name: String) = Unit
            override suspend fun loadSnapshot(projectId: String): EditorProject? = TestProjects.sampleProject()
            override fun observeSummaries(): Flow<List<ProjectSummary>> =
                MutableStateFlow(emptyList())
            override fun activeSession(): EditingSession? = null
            override fun activeSessionProjectId(): String? = null
            override fun edit(command: EditingCommand): EditorProject? = null
            override fun undo(): EditorProject? = null
            override fun redo(): EditorProject? = null
            override suspend fun saveNow() = Unit
            override val autosaveState: StateFlow<AutoSaveState> =
                MutableStateFlow(AutoSaveState.IDLE)
            override fun flushPendingEdits() = Unit
        }

        /** GATED backend: holds the export RUNNING until the test releases it. */
        class GatedBackend : ExportBackend {
            override val id = app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION
            var release = CompletableDeferred<Unit>()

            /**
             * Holds the cancellation unwind. `repository.cancel()` cancels the export Job on a
             * real worker; this gate keeps the job inside the backend until the test has
             * observed the SYNCHRONOUS effects of the cancel path (notification posted,
             * state still RUNNING). No timing assumption is involved: the test opens the gate.
             */
            var cancelGate = CompletableDeferred<Unit>()
            var startedLatch = java.util.concurrent.CountDownLatch(1)

            override suspend fun export(
                project: EditorProject,
                settings: ExportSettings,
                output: java.io.File,
                onProgress: (Float) -> Unit,
                isCancelled: () -> Boolean,
            ): BackendResult {
                startedLatch.countDown()
                try {
                    release.await()   // hold RUNNING until the test decides the outcome
                } catch (e: kotlinx.coroutines.CancellationException) {
                    withContext(NonCancellable) { cancelGate.await() }
                    throw e
                }
                throw kotlinx.coroutines.CancellationException("Export cancelled")
            }

            fun reset() {
                release = CompletableDeferred()
                cancelGate = CompletableDeferred()
                startedLatch = java.util.concurrent.CountDownLatch(1)
            }
        }

        val backend = GatedBackend()

        /**
         * The ONE repository per test app (lazy: built after Robolectric attaches the base
         * context). exportFreeBytes() is OVERRIDDEN: Robolectric's in-memory filesystem
         * reports 0 usable bytes on cacheDir, and the production pre-flight honestly
         * refuses to export onto a "full" disk — the whole suite would fail at the
         * storage gate. 2 GB stands in for a healthy device; the storage logic itself is
         * unit-tested in ExportPreFlightTest against REAL numbers.
         */
        val exportRepo: ExportRepository by lazy {
            object : ExportRepository(
                applicationContext,
                MediaProber(applicationContext),
                projectRepo,
                ExportEngine(mapOf(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION to backend)),
                OutputValidator(applicationContext),
                app.clipforge.media.export.ExportPreFlight,
                app.clipforge.media.export.DefaultAudioMixdown(applicationContext),
            ) {
                override fun exportFreeBytes(): Long = 2L * 1024 * 1024 * 1024
            }
        }

        private val deps: AppDependencies = object : AppDependencies {
            override val projectRepository = projectRepo
            // Never exercised here; a no-op keeps the graph complete.
            override val mediaJanitor = app.clipforge.core.model.MediaJanitorPort { 0L }
            override val settingsRepository = object : SettingsRepository {
                override val settings: Flow<AppSettings> = MutableStateFlow(AppSettings())
                override suspend fun current(): AppSettings = AppSettings()
                override suspend fun setThemeMode(mode: AppSettings.ThemeMode) = Unit
                override suspend fun setAccent(id: String) = Unit
                override suspend fun setPreviewQuality(quality: AppSettings.PreviewQuality) = Unit
                override suspend fun setPerformanceMode(mode: AppSettings.PerformanceMode) = Unit
                override suspend fun setAppLanguage(language: String) = Unit
            }
            // The archive port is never exercised by this suite — the members fail loudly
            // if a future test path starts using them (the interface has no defaults).
            override val archivePort = object : app.clipforge.core.model.ProjectArchivePort {
                override suspend fun archive(
                    project: EditorProject,
                    output: java.io.OutputStream,
                ): app.clipforge.core.model.ProjectArchivePort.ArchiveResult = error("not used")

                override suspend fun import(
                    input: java.io.InputStream,
                    repository: ProjectRepository,
                ): app.clipforge.core.model.ProjectArchivePort.ImportResult = error("not used")
            }
            override val exportEngine = ExportEngine(
                mapOf(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION to backend),
            )
            // LAZY getters (same rule as the throwers above): an object expression's PROPERTY
            // INITIALIZERS run eagerly when the TestApp is CONSTRUCTED — before Robolectric
            // attaches the base context — and `applicationContext` would NPE there. The
            // service resolves these only AFTER the app is up, so lazy access works.
            override val outputValidator: OutputValidator
                get() = OutputValidator(applicationContext)
            override val exportPreflight: app.clipforge.media.api.ExportPreflightPort
                get() = app.clipforge.media.export.ExportPreFlight
            override val audioMixdown: app.clipforge.media.api.AudioMixdownPort
                get() = app.clipforge.media.export.DefaultAudioMixdown(applicationContext)
            override val mediaProber: MediaProbing
                get() = MediaProber(applicationContext)

            // Phase 1.2 members: the export path needs the ONE exportRepository (lazily built,
            // cached — the service and the assertions must share the same state machine); the
            // editor-only ports fail loudly if a future test path starts using them (same
            // rule as archivePort).
            override val mediaEngine: MediaEngine
                get() = error("not used by this suite")
            override val exportRepository: ExportRepository
                get() = exportRepo
            override val previewSessionFactory: () -> PreviewSession
                get() = error("not used by this suite")
            override val resourceWatchFactory: () -> ResourceWatching
                get() = error("not used by this suite")
            override val textMeasurement: TextMeasurement
                get() = error("not used by this suite")
            override val frameExtractor: FrameExtractor
                get() = error("not used by this suite")
            override val thumbnailSourceFactory: (java.io.File) -> ThumbnailSource
                get() = error("not used by this suite")
            override val waveformSourceFactory: (java.io.File) -> WaveformSource
                get() = error("not used by this suite")
        }

        override fun appDependencies(): AppDependencies = deps
    }

    private fun ctx(): Context = ApplicationProvider.getApplicationContext()

    private fun app(): TestApp = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        app().backend.reset()
    }

    /** The active service controller — every test's service is DESTROYED in tearDown. */
    private var controller: org.robolectric.android.controller.ServiceController<ExportService>? = null

    /**
     * The test's service, tracked so [tearDown] can destroy it. Without the destroy, the
     * START waiter coroutine (scope on Dispatchers.Default) outlives the test: its
     * stopForeground() then runs AFTER Robolectric has torn the application down
     * (RuntimeEnvironment.getApplication() == null → NPE on the worker thread), and the
     * uncaught exception fails whichever test class runs next
     * (UncaughtExceptionsBeforeTest) — a pure test-infrastructure leak: in production
     * stopSelf() is followed by onDestroy(), which cancels the scope before that.
     */
    private fun trackedService(): ExportService =
        Robolectric.buildService(ExportService::class.java).also { controller = it }.get()

    @After
    fun tearDown() {
        // Release every backend gate so no coroutine leaks across tests.
        app().backend.cancelGate.complete(Unit)
        app().backend.release.complete(Unit)
        // Destroy the service like the platform would after stopSelf() — cancels the
        // service scope so the waiter never touches a torn-down Robolectric environment.
        controller?.destroy()
        controller = null
    }

    private fun manager() = ctx().getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun terminalNotifications() =
        manager().activeNotifications.filter { it.id == ExportService.TERMINAL_NOTIFICATION_ID }

    private fun progressNotifications() =
        manager().activeNotifications.filter { it.id == ExportService.NOTIFICATION_ID }

    private fun startIntent() = Intent(ctx(), ExportService::class.java)
        .putExtra(ExportService.EXTRA_PROJECT_ID, "project-1")

    private fun cancelIntent() = Intent(ctx(), ExportService::class.java)
        .setAction(ExportService.ACTION_CANCEL)

    private fun repository(): ExportRepository = app().exportRepo

    /** Waits (bounded, event-driven) until the repository reaches a state matching [predicate]. */
    private fun awaitState(
        repo: ExportRepository = repository(),
        predicate: (ExportRepository.State) -> Boolean,
    ): ExportRepository.ExportState = runBlocking {
        withTimeout(10_000) { repo.state.first { predicate(it.state) } }
    }

    @Test
    fun `cancel posts the cancellation notification BEFORE the service is destroyed`() {
        val service = trackedService()

        // Start the export: the gated backend holds it RUNNING.
        service.onStartCommand(startIntent(), 0, 1)
        assertTrue("export backend must have started", app().backend.startedLatch.await(10, TimeUnit.SECONDS))

        // The cancel action arrives (as it does from the notification's PendingIntent).
        service.onStartCommand(cancelIntent(), 0, 2)

        // THE regression: the terminal notification must ALREADY be posted when
        // onStartCommand returns — the old code "posted later, from a waiter coroutine"
        // and killed that coroutine via stopSelf()/onDestroy before it could run.
        val terminals = terminalNotifications()
        assertEquals(1, terminals.size)
        assertEquals(
            ctx().getString(app.clipforge.feature.R.string.export_cancelled),
            terminals.first().notification.extras.getCharSequence(NotificationCompat.EXTRA_TITLE)?.toString(),
        )
        // The export's coroutine has not even finished yet (its unwind is gated): the
        // notification did not wait for it — the service is being destroyed NOW.
        assertEquals(ExportRepository.State.RUNNING, repository().state.value.state)

        app().backend.cancelGate.complete(Unit)
        awaitState { it == ExportRepository.State.CANCELLED }
    }

    @Test
    fun `exactly ONE terminal notification - cancel and completion waiter do not both post`() {
        val service = trackedService()
        val waiterDone = java.util.concurrent.CountDownLatch(1)
        service.onWaiterFinishedForTest = { waiterDone.countDown() }

        service.onStartCommand(startIntent(), 0, 1)
        assertTrue(app().backend.startedLatch.await(10, TimeUnit.SECONDS))

        // Cancel posts the terminal synchronously; the export coroutine then unwinds as
        // cancelled once the gate opens, and the waiter runs its own (gated) terminal step.
        service.onStartCommand(cancelIntent(), 0, 2)
        app().backend.cancelGate.complete(Unit)
        awaitState { it == ExportRepository.State.CANCELLED }
        assertTrue("service waiter never finished its terminal step", waiterDone.await(10, TimeUnit.SECONDS))

        assertEquals(1, terminalNotifications().size)
    }

    @Test
    fun `a stale cancel action when nothing is running posts NOTHING`() {
        val service = trackedService()

        // No export has ever run: a stale cancel action must not fabricate a terminal
        // notification.
        service.onStartCommand(cancelIntent(), 0, 1)

        assertTrue(terminalNotifications().isEmpty())
    }

    @Test
    fun `a completed-then-cancelled sequence never duplicates the terminal`() {
        val service = trackedService()
        val waiterDone = java.util.concurrent.CountDownLatch(1)
        service.onWaiterFinishedForTest = { waiterDone.countDown() }

        service.onStartCommand(startIntent(), 0, 1)
        assertTrue(app().backend.startedLatch.await(10, TimeUnit.SECONDS))
        app().backend.release.complete(Unit)

        // The backend ends as cancelled; the waiter posts exactly one terminal notification
        // and signals when its terminal step is complete.
        awaitState { it == ExportRepository.State.CANCELLED }
        assertTrue("terminal notification waiter never finished", waiterDone.await(10, TimeUnit.SECONDS))
        assertEquals(1, terminalNotifications().size)

        // A cancel action arriving AFTER the export ended (stale button tap) adds nothing.
        service.onStartCommand(cancelIntent(), 0, 2)
        assertEquals(1, terminalNotifications().size)
    }

    @Test
    fun `the progress notification is live while running and cancel swaps in the terminal`() {
        val service = trackedService()

        service.onStartCommand(startIntent(), 0, 1)
        assertTrue(app().backend.startedLatch.await(10, TimeUnit.SECONDS))
        assertEquals(1, progressNotifications().size)

        service.onStartCommand(cancelIntent(), 0, 2)
        assertEquals(1, terminalNotifications().size)
        app().backend.cancelGate.complete(Unit)
        awaitState { it == ExportRepository.State.CANCELLED }
    }

    /**
     * THE reused-instance regression: [ExportService.terminalPosted] was never reset between
     * exports, so the SECOND run on a reused service instance never posted its terminal
     * notification (the stale gate swallowed it). Two consecutive run cycles on the SAME
     * service instance must each post exactly one terminal. The gated backend ends every run
     * as CANCELLED once released — a real terminal state that flows through the exact
     * postExportTerminalOnce() gate the fix re-arms per run.
     */
    @Test
    fun `two consecutive runs on a reused service instance both post terminal notifications`() {
        val service = trackedService()

        fun runToCancelled(startId: Int, cancelId: Int) {
            val waiterDone = java.util.concurrent.CountDownLatch(1)
            service.onWaiterFinishedForTest = { waiterDone.countDown() }
            service.onStartCommand(startIntent(), 0, startId)
            assertTrue("backend must start (startId=$startId)", app().backend.startedLatch.await(10, TimeUnit.SECONDS))
            service.onStartCommand(cancelIntent(), 0, cancelId)
            app().backend.cancelGate.complete(Unit)
            awaitState { it == ExportRepository.State.CANCELLED }
            assertTrue("waiter must finish (cancelId=$cancelId)", waiterDone.await(10, TimeUnit.SECONDS))
        }

        // ── Run 1 ──
        runToCancelled(startId = 1, cancelId = 2)
        assertEquals(1, terminalNotifications().size)

        // Both runs post under the SAME terminal notification id — the second post
        // would REPLACE the first (active count stays 1). DISMISS run 1's terminal:
        // if (and only if) the gate re-armed for run 2, the second terminal appears
        // again on the dismissed id.
        manager().cancel(ExportService.TERMINAL_NOTIFICATION_ID)
        assertTrue(terminalNotifications().isEmpty())

        // ── Run 2 on the SAME instance (Android reuses the service after stopSelf()
        // until onDestroy — the gate must have been re-armed for the next run). ──
        app().backend.reset()
        runToCancelled(startId = 3, cancelId = 4)
        assertEquals(1, terminalNotifications().size)
    }
}
