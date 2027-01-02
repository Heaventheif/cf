package app.clipforge.feature.editor

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.AutoSaveState
import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.ProjectSummary
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.command.SetCanvasCommand
import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Phase 4 session ownership: ProjectSessionCoordinator is the single resolver of the editor's
 * current project (live session first, loaded-project cache second) and the source of the
 * session's undo metadata.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ProjectSessionCoordinatorTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private class FakeRepository(
        var session: EditingSession?,
        var openResult: (String) -> OpenProjectResult = { OpenProjectResult.NotFound(it) },
    ) : ProjectRepository {
        var openCount = 0
        val renames = mutableListOf<Pair<String, String>>()

        override suspend fun create(name: String) = error("not used")
        override suspend fun createInitial(project: EditorProject) = error("not used")
        override suspend fun open(projectId: String): OpenProjectResult {
            openCount++
            return openResult(projectId)
        }
        override suspend fun save(project: EditorProject) = Unit
        override suspend fun delete(projectId: String) = Unit
        override suspend fun rename(projectId: String, name: String) {
            renames += projectId to name
        }
        override suspend fun loadSnapshot(projectId: String): EditorProject? = null
        override fun observeSummaries(): Flow<List<ProjectSummary>> = MutableStateFlow(emptyList())
        override fun activeSession(): EditingSession? = session
        override fun activeSessionProjectId(): String? = session?.project?.metadata?.projectId
        override fun edit(command: EditingCommand): EditorProject? = session?.apply(command)
        override fun undo(): EditorProject? = session?.undo()
        override fun redo(): EditorProject? = session?.redo()
        override suspend fun saveNow() = Unit
        override val autosaveState: StateFlow<AutoSaveState> = MutableStateFlow(AutoSaveState.IDLE)
        override fun flushPendingEdits() = Unit
    }

    private class Harness(session: EditingSession?) {
        val repository = FakeRepository(session)
        val state = MutableStateFlow(UiState())
        val missingMedia = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 1)
        var published: EditorProject? = null
        var afterLoaded = 0
        var refreshes = 0
        private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val env = object : EditorContext by editorContextForTest(context) {
            // Every source is "reachable" so loadProject takes the normal load path.
            override fun isReadable(uri: Uri): Boolean = true
        }
        val coordinator = ProjectSessionCoordinator(
            repository = repository,
            env = env,
            dispatchers = EditorDispatchers(io = UnconfinedTestDispatcher(), default = UnconfinedTestDispatcher()),
            scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher()),
            state = state,
            missingMediaEvent = missingMedia,
            publishLoadedState = { published = it },
            afterLoaded = { afterLoaded++ },
            refreshFromSession = { refreshes++ },
        )
    }

    private fun harness(project: EditorProject = TestProjects.sampleProject()): Harness {
        val session = EditingSession(project)
        return Harness(session)
    }

    @Test
    fun `current project is the live session project, then the read-only loaded snapshot`() {
        val project = TestProjects.sampleProject()
        val h = Harness(EditingSession(project))
        assertEquals(project, h.coordinator.currentProject())
        assertEquals(project, h.coordinator.liveProject())
        assertEquals(project.metadata.projectId, h.coordinator.activeSessionProjectId())

        // The session disappears: the cached project keeps the editor readable.
        h.repository.session = null
        assertNull(h.coordinator.liveProject())
        assertEquals(project, h.coordinator.currentProject())
        assertNull(h.coordinator.activeSessionProjectId())
    }

    @Test
    fun `live session project wins over the loaded snapshot`() {
        val first = TestProjects.sampleProject()
        val second = first.copy(metadata = first.metadata.copy(name = "Another project"))
        val h = Harness(EditingSession(first))
        assertEquals(first, h.coordinator.currentProject())

        h.repository.session = EditingSession(second)
        assertEquals(second, h.coordinator.currentProject())
        assertEquals(second, h.coordinator.liveProject())
    }

    @Test
    fun `undo state mirrors the active session`() {
        val project = TestProjects.sampleProject()
        val session = EditingSession(project)
        val h = Harness(session)
        assertEquals(EditorUndoState(), h.coordinator.undoState())

        session.apply(SetCanvasCommand(Canvas.AspectRatio.R9_16))
        assertEquals(
            EditorUndoState(canUndo = true, canRedo = false, sessionRevision = session.revision),
            h.coordinator.undoState(),
        )

        session.undo()
        assertEquals(
            EditorUndoState(canUndo = false, canRedo = true, sessionRevision = session.revision),
            h.coordinator.undoState(),
        )
    }

    @Test
    fun `loadProject reuses the active session for the same project`() {
        val project = TestProjects.sampleProject()
        val h = harness(project)
        h.coordinator.loadProject(project.metadata.projectId)

        assertEquals(0, h.repository.openCount)
        assertEquals(project, h.published)
        assertEquals(project, h.coordinator.currentProject())
        assertEquals(1, h.afterLoaded)
        assertFalse(h.state.value.missingMedia)
    }

    @Test
    fun `loadProject opens the project when no active session matches`() {
        val project = TestProjects.sampleProject()
        val h = Harness(null)
        h.repository.openResult = { OpenProjectResult.Success(project) }
        h.coordinator.loadProject(project.metadata.projectId)

        assertEquals(1, h.repository.openCount)
        assertEquals(project, h.published)
        assertEquals(project, h.coordinator.currentProject())
    }

    @Test
    fun `edit gate refuses edits when the live session is gone and keeps the snapshot readable`() {
        val project = TestProjects.sampleProject()
        val h = harness(project)
        h.coordinator.loadProject(project.metadata.projectId)
        h.repository.session = null
        var applied = 0
        val gate = EditorEditGate(
            session = h.coordinator,
            env = h.env,
            state = h.state,
            applyEdit = { applied++ },
            refresh = {},
            reloadPreview = {},
        )

        gate.edit(SetCanvasCommand(Canvas.AspectRatio.R9_16))

        assertEquals(0, applied)
        assertEquals(
            h.env.string(app.clipforge.feature.R.string.error_session_lost),
            h.state.value.errorMessage,
        )
        assertEquals(project, h.coordinator.currentProject())
        assertNull(h.coordinator.liveProject())
    }

    @Test
    fun `renameProject trims the name and refreshes the session state`() {
        val project = TestProjects.sampleProject()
        val h = harness(project)
        h.coordinator.loadProject(project.metadata.projectId)

        h.coordinator.renameProject("  New name  ")

        assertEquals(listOf(project.metadata.projectId to "New name"), h.repository.renames)
        assertEquals(1, h.refreshes)
    }
}
