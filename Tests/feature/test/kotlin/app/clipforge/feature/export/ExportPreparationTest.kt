package app.clipforge.feature.export

import app.clipforge.core.model.AutoSaveState
import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.ProjectSummary
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.export.AutoFPS
import app.clipforge.core.model.export.ExportErrorCodes
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.probe.DeviceCapabilities
import app.clipforge.core.model.probe.ProbeResult
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.media.api.ExportBackendKind
import app.clipforge.media.api.ExportPreflightPort
import app.clipforge.media.api.ExportPreflightResult
import app.clipforge.media.api.ExportRoute
import app.clipforge.media.api.MediaProbing
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 3: preparation saves, loads, resolves AUTO fps and runs pre-flight. */
class ExportPreparationTest {

    private class FakeProjectRepository : ProjectRepository {
        var saved = false
        override suspend fun create(name: String) = error("not used")
        override suspend fun createInitial(project: EditorProject) = error("not used")
        override suspend fun open(projectId: String): OpenProjectResult =
            OpenProjectResult.NotFound(projectId)
        override suspend fun save(project: EditorProject) = Unit
        override suspend fun delete(projectId: String) = Unit
        override suspend fun rename(projectId: String, name: String) = Unit
        override suspend fun loadSnapshot(projectId: String): EditorProject? = null
        override fun observeSummaries(): Flow<List<ProjectSummary>> = MutableStateFlow(emptyList())
        override fun activeSession(): EditingSession? = null
        override fun activeSessionProjectId(): String? = null
        override fun edit(command: EditingCommand): EditorProject? = null
        override fun undo(): EditorProject? = null
        override fun redo(): EditorProject? = null
        override suspend fun saveNow() {
            saved = true
        }
        override val autosaveState: StateFlow<AutoSaveState> = MutableStateFlow(AutoSaveState.IDLE)
        override fun flushPendingEdits() = Unit
    }

    private class FakePreflight(
        private val result: ExportPreflightResult,
        private val trace: MutableList<String>,
    ) : ExportPreflightPort {
        var seenFreeBytes: Long? = null
        var seenSettings: ExportSettings? = null

        override fun check(
            project: EditorProject,
            probes: Map<String, ProbeResult>,
            caps: DeviceCapabilities?,
            settings: ExportSettings,
            freeBytes: Long,
        ): ExportPreflightResult {
            trace += "preflight"
            seenFreeBytes = freeBytes
            seenSettings = settings
            return result
        }
    }

    private class FakeProber : MediaProbing {
        override suspend fun probe(uriString: String) = error("not used")
        override fun deviceCapabilities(): DeviceCapabilities =
            DeviceCapabilities(emptySet(), emptySet(), 0, 0)
    }

    private fun readyResult(project: EditorProject) = ExportPreflightResult.Ready(
        routing = ExportRoute(ExportBackendKind.TRANSFORMER, "router reason"),
        renderPlan = TimelineRenderPlan.fromProject(project),
        expectedDurationUs = 10_000_000L,
        expectsAudio = false,
    )

    @Test
    fun `missing project saves first and fails with the open code`() = runBlocking {
        val repo = FakeProjectRepository()
        val trace = mutableListOf<String>()
        val preparation = ExportPreparation(
            projectRepository = repo,
            preflight = FakePreflight(readyResult(TestProjects.sampleProject()), trace),
            prober = FakeProber(),
            freeBytes = { 123L },
            projectFor = { null },
        )

        val outcome = preparation.prepare("project-1", ExportSettings()) {
            trace += "preparing"
        }

        assertTrue(repo.saved)
        assertTrue(outcome is ExportPreparation.Outcome.Failed)
        assertEquals(ExportErrorCodes.PROJECT_OPEN_FAILED, (outcome as ExportPreparation.Outcome.Failed).code)
        assertTrue(trace.isEmpty())
    }

    @Test
    fun `preflight refusal is returned with its code and skips preparing progress`() = runBlocking {
        val repo = FakeProjectRepository()
        val trace = mutableListOf<String>()
        val preparation = ExportPreparation(
            projectRepository = repo,
            preflight = FakePreflight(ExportPreflightResult.Failed("No space", ""), trace),
            prober = FakeProber(),
            freeBytes = { 5L },
            projectFor = { TestProjects.sampleProject() },
        )

        val outcome = preparation.prepare("project-1", ExportSettings()) {
            trace += "preparing"
        }

        val failed = outcome as ExportPreparation.Outcome.Failed
        assertEquals("No space", failed.reason)
        assertNull("empty preflight code maps to null", failed.code)
        assertEquals(listOf("preflight"), trace)
    }

    @Test
    fun `auto fps is resolved into the prepared settings and preparing runs after preflight`() =
        runBlocking {
            val project = TestProjects.sampleProject()
            val trace = mutableListOf<String>()
            val preflight = FakePreflight(readyResult(project), trace)
            val preparation = ExportPreparation(
                projectRepository = FakeProjectRepository(),
                preflight = preflight,
                prober = FakeProber(),
                freeBytes = { 777L },
                projectFor = { project },
            )

            val outcome = preparation.prepare(
                "project-1",
                ExportSettings(fpsMode = ExportSettings.FpsMode.AUTO),
            ) {
                trace += "preparing"
            }

            val ready = outcome as ExportPreparation.Outcome.Ready
            assertEquals(AutoFPS.resolve(project).fps, ready.settings.resolvedAutoFps)
            assertEquals(AutoFPS.resolve(project).fps, preflight.seenSettings?.resolvedAutoFps)
            assertEquals(777L, preflight.seenFreeBytes)
            assertEquals("preparing must run after preflight", listOf("preflight", "preparing"), trace)
        }

    @Test
    fun `manual fps is left untouched`() = runBlocking {
        val project = TestProjects.sampleProject()
        val preparation = ExportPreparation(
            projectRepository = FakeProjectRepository(),
            preflight = FakePreflight(readyResult(project), mutableListOf()),
            prober = FakeProber(),
            freeBytes = { Long.MAX_VALUE },
            projectFor = { project },
        )

        val outcome = preparation.prepare(
            "project-1",
            ExportSettings(fpsMode = ExportSettings.FpsMode.MANUAL, fps = 25),
        ) {}

        val ready = outcome as ExportPreparation.Outcome.Ready
        assertNull(ready.settings.resolvedAutoFps)
        assertEquals(ExportSettings.FpsMode.MANUAL, ready.settings.fpsMode)
    }
}
