package app.clipforge.core.model

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.settings.AppSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Smoke test: module test infrastructure works and skeleton seams exist. */
class SkeletonSmokeTest {

    private class NoopMediaEngine : MediaEngine {
        override val name = "noop"
    }

    /**
     * ProjectRepository now carries the REAL contract (CRUD + session + autosave), so the noop is
     * a full inert implementation — proving the interface is implementable OUTSIDE :data.
     */
    private class NoopProjectRepository : ProjectRepository {
        val project = EditorProject(
            metadata = app.clipforge.core.model.project.ProjectMetadata(
                projectId = "noop", name = "noop",
                createdAt = 0L, updatedAt = 0L,
            ),
        )
        override suspend fun create(name: String): EditorProject = project
        override suspend fun createInitial(project: EditorProject): EditorProject = project
        override suspend fun open(projectId: String): OpenProjectResult =
            OpenProjectResult.NotFound(projectId)
        override suspend fun save(project: EditorProject) {}
        override suspend fun delete(projectId: String) {}
        override suspend fun rename(projectId: String, name: String) {}
        override suspend fun loadSnapshot(projectId: String): EditorProject? = null   // P3.12
        override fun observeSummaries(): Flow<List<ProjectSummary>> =
            kotlinx.coroutines.flow.flowOf(emptyList())
        override fun activeSession(): app.clipforge.core.model.command.EditingSession? = null
        override fun activeSessionProjectId(): String? = null
        override fun edit(command: app.clipforge.core.model.command.EditingCommand): EditorProject? = null
        override fun undo(): EditorProject? = null
        override fun redo(): EditorProject? = null
        override suspend fun saveNow() {}
        // DEFECT #9 contract addition: the ON_STOP flush is a no-op here.
        override fun flushPendingEdits() {}
        override val autosaveState: kotlinx.coroutines.flow.StateFlow<AutoSaveState> =
            kotlinx.coroutines.flow.MutableStateFlow(AutoSaveState.IDLE)
    }

    private class NoopSettingsRepository : SettingsRepository {
        private val state = MutableStateFlow(AppSettings())
        override val settings: Flow<AppSettings> = state
        override suspend fun current(): AppSettings = state.value
        override suspend fun setThemeMode(mode: AppSettings.ThemeMode) =
            state.apply { value = value.copy(themeMode = mode) }.let { }
        override suspend fun setAccent(id: String) {
            state.value = state.value.copy(accentId = id)
        }
        override suspend fun setPreviewQuality(quality: AppSettings.PreviewQuality) {
            state.value = state.value.copy(previewQuality = quality)
        }
        override suspend fun setPerformanceMode(mode: AppSettings.PerformanceMode) {
            state.value = state.value.copy(performanceMode = mode)
        }
        override suspend fun setAppLanguage(language: String) {
            state.value = state.value.copy(appLanguage = language)
        }
    }

    @Test
    fun mediaEngine_implementableOutsideMedia() {
        val engine = NoopMediaEngine()
        assertEquals("noop", engine.name)
    }

    @Test
    fun repositorySeams_exposeCapabilities() {
        val repo = NoopProjectRepository()
        assertTrue(kotlinx.coroutines.runBlocking { repo.create("x") } === repo.project)
        assertTrue(repo.autosaveState.value == AutoSaveState.IDLE)
    }

    @Test
    fun settingsRepository_contractIsImplementableOutsideData() {
        val repo = NoopSettingsRepository()
        val snapshot = kotlinx.coroutines.runBlocking { repo.current() }
        assertEquals(AppSettings.ThemeMode.AUTO, snapshot.themeMode)
    }
}
