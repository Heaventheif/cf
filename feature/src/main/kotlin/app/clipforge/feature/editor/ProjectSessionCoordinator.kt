package app.clipforge.feature.editor

import android.net.Uri
import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.relink.MissingMediaDetector
import app.clipforge.feature.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ProjectSessionCoordinator: the authoritative editor session owner. It loads/reloads/renames
 * the project, emits the missing-media one-shot event, and resolves the current project for
 * every controller. The live repository session is the only editable source; the loaded
 * snapshot is a read-only display fallback for when that session is gone.
 */
internal class ProjectSessionCoordinator(
    private val repository: ProjectRepository,
    private val env: EditorContext,
    private val dispatchers: EditorDispatchers,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<UiState>,
    private val missingMediaEvent: MutableSharedFlow<Unit>,
    private val publishLoadedState: suspend (EditorProject) -> Unit,
    private val afterLoaded: () -> Unit,
    private val refreshFromSession: () -> Unit,
) : EditorSessionAccess {

    var projectId: String? = null
        private set

    /**
     * Read-only snapshot of the last project handed to [loadIntoPreview]. Valid from that load
     * until the next load replaces it; never a target for edits (the edit gate refuses edits
     * when no live session exists). Keeps the editor readable if the session disappears.
     */
    private var loadedSnapshot: EditorProject? = null
    private var clip: VideoClip? = null
    private var sourceUri: String? = null

    /** The project the user already dismissed the missing-media prompt for. */
    private var missingMediaDismissedFor: String? = null

    override fun currentProject(): EditorProject? = liveProject() ?: loadedSnapshot

    override fun liveProject(): EditorProject? =
        repository.activeSession()?.project?.also { observeProject(it) }

    override fun activeSessionProjectId(): String? = repository.activeSessionProjectId()

    override fun undoState(): EditorUndoState {
        val session = repository.activeSession()
        return EditorUndoState(
            canUndo = session?.canUndo == true,
            canRedo = session?.canRedo == true,
            sessionRevision = session?.revision ?: 0L,
        )
    }

    fun firstVideoClip(): VideoClip? = clip

    /** Records the loaded project snapshot and its derived read-only pointers. */
    private fun observeProject(project: EditorProject) {
        loadedSnapshot = project
        clip = project.timeline.videoTracks.firstOrNull()?.clips?.firstOrNull()
        sourceUri = project.mediaSources.videos.firstOrNull()?.uri
    }

    private fun emitMissingMedia() {
        val dismissedFor = missingMediaDismissedFor
        if (dismissedFor != null && dismissedFor == projectId) return
        state.update { it.copy(missingMedia = true) }
        missingMediaEvent.tryEmit(Unit)
    }

    /** Called by the UI after handling the missing-media navigation. */
    fun consumeMissingMedia() {
        projectId?.let { missingMediaDismissedFor = it }
        state.update { it.copy(missingMedia = false) }
    }

    /**
     * Loads the current project. A null/unknown projectId is an error — no silent fallback.
     */
    fun loadProject(id: String?) {
        scope.launch {
            if (id == null) {
                state.update { it.copy(
                    errorMessage = env.string(R.string.error_no_project_selected),
                ) }
                return@launch
            }
            projectId = id
            try {
                loadProjectFromRepository(id)
            } catch (e: Exception) {
                state.update { it.copy(
                    errorMessage = e.message ?: env.string(R.string.error_project_corrupted),
                ) }
            }
        }
    }

    private suspend fun loadProjectFromRepository(projectId: String) {
        // Reuse an already active session for THIS project instead of reopening from disk.
        val activeId = activeSessionProjectId()
        val result = if (activeId == projectId) {
            val active = liveProject()
            if (active != null) {
                OpenProjectResult.Success(active)
            } else {
                repository.open(projectId)
            }
        } else {
            repository.open(projectId)
        }
        val project = when (result) {
            is OpenProjectResult.Success -> result.project
            is OpenProjectResult.SaveFailed -> {
                state.update { it.copy(errorMessage = env.string(R.string.error_save_failed)) }
                null
            }
            is OpenProjectResult.NewerSchema -> {
                state.update { it.copy(errorMessage = env.string(R.string.error_newer_schema)) }
                null
            }
            is OpenProjectResult.Corrupted -> {
                state.update { it.copy(errorMessage = env.string(R.string.error_project_corrupted)) }
                null
            }
            is OpenProjectResult.NotFound -> {
                state.update { it.copy(errorMessage = env.string(R.string.error_project_missing)) }
                null
            }
        } ?: return

        // Media reachability checks are Content-Resolver I/O — never on Main.
        val missing = withContext(dispatchers.io) {
            MissingMediaDetector.detect(project) { uri ->
                env.isReadable(Uri.parse(uri))
            }
        }
        if (missing.isNotEmpty()) {
            val dismissed = missingMediaDismissedFor == projectId
            if (!dismissed) {
                emitMissingMedia()   // navigate to relink/{projectId}
                return
            }
            // "Skip for now" keeps the dismissal but still loads the project.
        } else {
            // All sources reachable: a future missing-media detection may alert again.
            missingMediaDismissedFor = null
        }

        loadIntoPreview(project)
    }

    /**
     * The Editor ↔ Relink reload deadlock: re-runs the full load path when the project
     * never actually loaded.
     */
    fun reloadAfterRelink() {
        val id = projectId ?: return
        if (state.value.hasProject) return   // already loaded — nothing to reload
        scope.launch {
            try {
                loadProjectFromRepository(id)
            } catch (e: Exception) {
                state.update { it.copy(
                    errorMessage = e.message ?: env.string(R.string.error_project_corrupted),
                ) }
            }
        }
    }

    /** Publishes the loaded project's derived UI state, then starts polling/reloads preview. */
    suspend fun loadIntoPreview(project: EditorProject) {
        observeProject(project)
        publishLoadedState(project)
        afterLoaded()
    }

    /** Renames the open project (session-aware) for the top-bar title. */
    fun renameProject(name: String) {
        val id = projectId ?: return
        if (name.isBlank()) return
        scope.launch {
            try {
                repository.rename(id, name.trim())
                refreshFromSession()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                state.update { it.copy(
                    errorMessage = e.message ?: env.string(R.string.error_rename_failed),
                ) }
            }
        }
    }
}
