package app.clipforge.feature.export

import app.clipforge.core.model.AutoSaveState
import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.ProjectSummary
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.media.export.ExportEngine
import app.clipforge.media.export.OutputValidator
import app.clipforge.media.probe.MediaProber
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * [ExportRepository.projectFor] — the seam that decides where an export reads its project
 * from: the live editing session when it holds the requested project, otherwise the disk copy.
 */
@RunWith(RobolectricTestRunner::class)
class ExportProjectForTest {

    private class FakeRepository(
        private val session: EditingSession? = null,
        private val onDisk: MutableMap<String, OpenProjectResult> = mutableMapOf(),
    ) : ProjectRepository {
        var opened: String? = null
        var snapshotRead: String? = null
        override suspend fun create(name: String) = error("not used")
        override suspend fun createInitial(project: EditorProject) = error("not used")
        override suspend fun open(projectId: String): OpenProjectResult {
            opened = projectId
            return onDisk[projectId] ?: OpenProjectResult.NotFound(projectId)
        }
        override suspend fun save(project: EditorProject) = Unit
        override suspend fun delete(projectId: String) = Unit
        override suspend fun rename(projectId: String, name: String) = Unit
        // P3.12: the read-only load of the same "disk" (what the export must use).
        override suspend fun loadSnapshot(projectId: String): EditorProject? {
            snapshotRead = projectId
            return (onDisk[projectId] as? OpenProjectResult.Success)?.project
        }
        override fun observeSummaries(): Flow<List<ProjectSummary>> = MutableStateFlow(emptyList())
        override fun activeSession(): EditingSession? = session
        override fun activeSessionProjectId(): String? = session?.project?.metadata?.projectId
        override fun edit(command: EditingCommand): EditorProject? = session?.apply(command)
        override fun undo(): EditorProject? = session?.undo()
        override fun redo(): EditorProject? = session?.redo()
        override suspend fun saveNow() = Unit
        override val autosaveState: StateFlow<AutoSaveState> = MutableStateFlow(AutoSaveState.IDLE)
        // DEFECT #9 contract addition: the ON_STOP flush is a no-op for these fakes.
        override fun flushPendingEdits() = Unit
    }

    /** Fresh repository per test (each test constructs its own instance — no singleton). */
    private fun repositoryWith(repo: FakeRepository): ExportRepository =
        ExportRepository(
            context = stubContext,
            prober = MediaProber(stubContext),
            projectRepository = repo,
            exportEngine = ExportEngine(emptyMap()),
            validator = OutputValidator(stubContext),
            preflight = app.clipforge.media.export.ExportPreFlight,
            audioMixdown = app.clipforge.media.export.DefaultAudioMixdown(stubContext),
        )

    // Robolectric supplies a working Context (only stored by the deps).
    private val stubContext = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

    /** A fresh repository per test — no shared state, so each test wires its own FakeRepository. */
    @Test
    fun activeSessionProjectWinsForMatchingId() = runTest {
        val session = EditingSession(TestProjects.sampleProject())
        val diskCopy = TestProjects.sampleProject()
        val repo = FakeRepository(
            session = session,
            onDisk = mutableMapOf("project-1" to OpenProjectResult.Success(diskCopy)),
        )
        val export = repositoryWith(repo)

        val project = export.projectFor("project-1")

        // The LIVE session project is returned, not the disk copy.
        assertSame(session.project, project)
        assertNull("no disk open when the session matches", repo.opened)
    }

    @Test
    fun fallsBackToDiskWhenSessionIsAnotherProject() = runTest {
        val otherProject = TestProjects.sampleProject().let {
            it.copy(metadata = it.metadata.copy(projectId = "other"))
        }
        val session = EditingSession(otherProject)
        val disk = TestProjects.sampleProject()
        val repo = FakeRepository(
            session = session,
            onDisk = mutableMapOf("project-1" to OpenProjectResult.Success(disk)),
        )
        val export = repositoryWith(repo)

        val project = export.projectFor("project-1")

        assertEquals(disk, project)
        // Read-only: the saved file is read, the repository's session is never opened or swapped.
        assertEquals("project-1", repo.snapshotRead)
        assertEquals(null, repo.opened)
    }

    @Test
    fun nullWhenDiskOpenFails() = runTest {
        val repo = FakeRepository(
            onDisk = mutableMapOf("gone" to OpenProjectResult.Corrupted("gone")),
        )
        val export = repositoryWith(repo)

        assertNull(export.projectFor("gone"))
    }

    @Test
    fun nullWhenNotFound() = runTest {
        val export = repositoryWith(FakeRepository())

        assertNull(export.projectFor("never-existed"))
    }
}
