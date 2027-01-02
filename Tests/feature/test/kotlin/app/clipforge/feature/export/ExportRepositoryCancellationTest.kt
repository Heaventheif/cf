package app.clipforge.feature.export

import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.AutoSaveState
import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.ProjectSummary
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.export.BackendResult
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.media.export.ExportBackend
import app.clipforge.media.export.ExportBackendRouter
import app.clipforge.media.export.ExportEngine
import app.clipforge.media.export.OutputValidator
import app.clipforge.media.probe.MediaProber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real [ExportRepository] cancellation: launchExport starts the engine, cancel() cancels the
 * owning Job, the backend observes coroutine cancellation, the state lands on CANCELLED, and
 * the launch gate is released for the next export.
 */
@RunWith(RobolectricTestRunner::class)
class ExportRepositoryCancellationTest {

    private class FakeRepository : ProjectRepository {
        override suspend fun create(name: String) = error("not used")
        override suspend fun createInitial(project: EditorProject) = error("not used")
        override suspend fun open(projectId: String): OpenProjectResult =
            OpenProjectResult.Success(TestProjects.sampleProject())
        override suspend fun save(project: EditorProject) = Unit
        override suspend fun delete(projectId: String) = Unit
        override suspend fun rename(projectId: String, name: String) = Unit
        override suspend fun loadSnapshot(projectId: String): EditorProject? = TestProjects.sampleProject()
        override fun observeSummaries(): Flow<List<ProjectSummary>> = MutableStateFlow(emptyList())
        override fun activeSession(): EditingSession? = null
        override fun activeSessionProjectId(): String? = null
        override fun edit(command: EditingCommand): EditorProject? = null
        override fun undo(): EditorProject? = null
        override fun redo(): EditorProject? = null
        override suspend fun saveNow() = Unit
        override val autosaveState: StateFlow<AutoSaveState> = MutableStateFlow(AutoSaveState.IDLE)
        override fun flushPendingEdits() = Unit
    }

    /** Suspends inside the engine until the repository's Job is cancelled. */
    private class SuspendingBackend : ExportBackend {
        override val id = app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION
        val calls = AtomicInteger(0)
        val starts = Channel<Int>(Channel.UNLIMITED)
        val cancellations = Channel<Boolean>(Channel.UNLIMITED)

        override suspend fun export(
            project: EditorProject,
            settings: ExportSettings,
            output: File,
            onProgress: (Float) -> Unit,
            isCancelled: () -> Boolean,
        ): BackendResult {
            starts.trySend(calls.incrementAndGet())
            return try {
                CompletableDeferred<BackendResult>().await()   // never completes normally
            } catch (e: CancellationException) {
                cancellations.trySend(isCancelled())
                throw e
            }
        }
    }

    private val backend = SuspendingBackend()

    private fun repository(): ExportRepository {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        return object : ExportRepository(
            context,
            MediaProber(context),
            FakeRepository(),
            ExportEngine(mapOf(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION to backend)),
            OutputValidator(context),
            app.clipforge.media.export.ExportPreFlight,
            app.clipforge.media.export.DefaultAudioMixdown(context),
        ) {
            override fun exportFreeBytes(): Long = 2L * 1024 * 1024 * 1024
        }
    }

    @Test
    fun `cancel stops the running backend and publishes the CANCELLED terminal state`() = runBlocking {
        val repo = repository()
        repo.launchExport("project-1", ExportSettings()) { _, _, _ -> }

        assertEquals(1, withTimeout(5_000) { backend.starts.receive() })
        assertEquals(ExportRepository.State.RUNNING, repo.state.value.state)

        repo.cancel()

        // The production isCancelled hook received by the backend now reports the cancelled Job.
        assertTrue(
            "backend must observe caller-context cancellation",
            withTimeout(5_000) { backend.cancellations.receive() },
        )
        withTimeout(5_000) { repo.state.first { it.state == ExportRepository.State.CANCELLED } }
        val state = repo.state.value
        assertEquals("Export cancelled", state.message)
        assertNull(state.outputFileUri)
        assertNull(state.errorReason)
    }

    @Test
    fun `after cancellation the launch gate is free for the next export`() = runBlocking {
        val repo = repository()
        repo.launchExport("project-1", ExportSettings()) { _, _, _ -> }
        assertEquals(1, withTimeout(5_000) { backend.starts.receive() })
        repo.cancel()
        withTimeout(5_000) { backend.cancellations.receive() }
        withTimeout(5_000) { repo.state.first { it.state == ExportRepository.State.CANCELLED } }

        repo.reset()
        assertEquals(ExportRepository.State.IDLE, repo.state.value.state)

        repo.launchExport("project-1", ExportSettings()) { _, _, _ -> }
        assertEquals("second export must actually reach the backend", 2, withTimeout(5_000) { backend.starts.receive() })
        assertEquals(ExportRepository.State.RUNNING, repo.state.value.state)

        repo.cancel()
        withTimeout(5_000) { backend.cancellations.receive() }
        withTimeout(5_000) { repo.state.first { it.state == ExportRepository.State.CANCELLED } }
        Unit
    }

    @Test
    fun `cancel with no running export is a safe no-op`() {
        val repo = repository()
        repo.cancel()
        assertEquals(ExportRepository.State.IDLE, repo.state.value.state)
        assertEquals(0, backend.calls.get())
        assertTrue(backend.starts.tryReceive().isFailure)
        assertFalse(repo.state.value.state == ExportRepository.State.CANCELLED)
    }
}
