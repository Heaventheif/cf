package app.clipforge.feature.editor

import android.view.Surface
import app.clipforge.core.model.AutoSaveState
import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.ProjectSummary
import app.clipforge.core.model.SettingsRepository
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.model.settings.AppSettings
import app.clipforge.media.preview.PreviewController
import app.clipforge.media.preview.PreviewState
import app.clipforge.media.preview.core.PreviewTuning
import app.clipforge.media.preview.core.QualityGovernor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Shared fakes for the EditorViewModel test harness (PanelRoundFixesTest,
 * EditorViewModelTransitionEdgeTest, EditorViewModelSelectionRaceTest and
 * TransitionsPanelEdgeMappingTest). They used to be copy-pasted verbatim into each of those classes
 * (~120 lines × 4), so a change to ProjectRepository needed four synchronized edits.
 *
 * The narrower controller-level fakes (edit / selection / playback access) live in
 * TestEditorContracts.kt.
 */
class FakeProjectRepository(session: EditingSession?) : ProjectRepository {
    val session: EditingSession? = session

    override suspend fun create(name: String) = error("not used")

    override suspend fun createInitial(project: EditorProject) = error("not used")

    override suspend fun open(projectId: String): OpenProjectResult = error("not used")

    override suspend fun save(project: EditorProject) = Unit

    override suspend fun delete(projectId: String) = Unit

    override suspend fun rename(projectId: String, name: String) = Unit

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

class FakeSettingsRepository : SettingsRepository {
    override val settings: Flow<AppSettings> = MutableStateFlow(AppSettings())

    override suspend fun current(): AppSettings = AppSettings()

    override suspend fun setThemeMode(mode: AppSettings.ThemeMode) = Unit

    override suspend fun setAccent(id: String) = Unit

    override suspend fun setPreviewQuality(quality: AppSettings.PreviewQuality) = Unit

    override suspend fun setPerformanceMode(mode: AppSettings.PerformanceMode) = Unit

    override suspend fun setAppLanguage(language: String) = Unit
}

/**
 * No-op preview seam. [seekTo] does NOT move [positionUs]; a test that exercises playhead-anchored
 * edits needs the live contract and must override it (see EditorViewModelSelectionRaceTest) —
 * controller-level tests use [FakePlaybackAccess] instead.
 */
open class FakePreviewController : PreviewController {
    override val state = MutableStateFlow(PreviewState())
    override val positionUs = MutableStateFlow(0L)

    override fun attachSurface(surface: Surface) {}

    override fun detachSurface() {}

    override fun setProject(project: EditorProject) {}

    override fun setTransientOverride(override: TransientOverride?) {}

    override fun play() {}

    override fun pause() {}

    override fun clearError() {}

    override fun seekTo(us: Long, precise: Boolean) {}

    override fun stepFrames(frames: Int) {}

    override fun setScrubbing(active: Boolean) {}

    override fun onMemoryPressure(pressed: Boolean) {}

    override fun tuningFor(
        previewQuality: AppSettings.PreviewQuality,
        performanceMode: AppSettings.PerformanceMode,
    ): PreviewTuning = PreviewTuning(QualityGovernor.Quality.FULL, 12, 4, 1280)

    override fun applyTuning(tuning: PreviewTuning) {}

    override fun setEditTimeFrameCap(maxFps: Int?) {}

    override fun diagnostics(): String = ""

    override fun release() {}
}
