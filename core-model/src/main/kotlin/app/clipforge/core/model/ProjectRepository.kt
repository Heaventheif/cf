package app.clipforge.core.model

import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * The REAL ProjectRepository contract — promoted from the P0-1 `isInitialized` marker exactly
 * the way SettingsRepository was promoted in :feature and :app compile against THIS
 * abstraction, never against Room/DataStore directly.
 */
interface ProjectRepository {

    // CRUD

    suspend fun create(name: String): EditorProject

    /**
     * Creates a project whose initial state was ALREADY built in memory (Home's instant creation):
     * the setup steps never reach the Undo stack; the session opens with an EMPTY history.
     */
    suspend fun createInitial(project: EditorProject): EditorProject

    suspend fun open(projectId: String): OpenProjectResult

    suspend fun save(project: EditorProject)

    suspend fun delete(projectId: String)

    suspend fun rename(projectId: String, name: String)

    /**
     * P3.12: READ-ONLY project load — reads and deserializes the stored file WITHOUT touching
     * the active editing session (no flush, no session swap, no undo-history restore). For
     * flows that must not disturb the editor state (archiving from Home). Null when the
     * project has no file or it cannot be decoded.
     */
    suspend fun loadSnapshot(projectId: String): EditorProject?

    fun observeSummaries(): Flow<List<ProjectSummary>>

    // session

    /** The single active editing session, if any. */
    fun activeSession(): EditingSession?

    /** Id of the project the active session belongs to, or null. */
    fun activeSessionProjectId(): String?

    /** Applies an edit within the session, marks dirty, schedules autosave. */
    fun edit(command: EditingCommand): EditorProject?

    fun undo(): EditorProject?

    fun redo(): EditorProject?

    // persistence

    /** Immediate save — called before export and other heavy operations. */
    suspend fun saveNow()

    /**
     * DEFECT #9: flush pending edits when the app is BACKGROUNDED (ON_STOP) or the ViewModel
     * is being destroyed — runs in the repository's OWN long-lived scope, retries a failed
     * save with bounded backoff and ends in [AutoSaveState.ERROR] (persistent UI error state)
     * instead of dropping the edits.
     */
    fun flushPendingEdits()

    /** Live autosave state (silent indicator). */
    val autosaveState: StateFlow<AutoSaveState>
}

/**
 * Lightweight listing row for the projects screen (promoted to :core-model together
 * with the repository contract).
 */
data class ProjectSummary(
    val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val thumbnailPath: String?,
    val schemaVersion: Int,
    val width: Int = 1920,
    val height: Int = 1080,
    val fps: Double = 30.0,
    val durationMs: Long = 0L,
)

/**
 * Result of opening a project by id (typed verdict, never exceptions). Promoted to :core-model
 * with the repository contract.
 */
sealed class OpenProjectResult {
    abstract val projectId: String

    data class Success(val project: EditorProject) : OpenProjectResult() {
        override val projectId: String get() = project.metadata.projectId
    }
    data class NewerSchema(val fileVersion: Int) : OpenProjectResult() {
        override val projectId: String = ""
    }
    /**
     * DEFECT #10: the PREVIOUS project's pending edits could not be persisted while opening
     * (or creating) another project. That previous session and its unsaved data are KEPT in
     * memory; the caller should tell the user saving failed — it is NOT corruption of the
     * newly opened project.
     */
    data class SaveFailed(override val projectId: String) : OpenProjectResult()
    data class Corrupted(override val projectId: String) : OpenProjectResult()
    data class NotFound(override val projectId: String) : OpenProjectResult()
}

/**
 * Autosave pipeline state for the silent-saving UI indicator. Promoted to :core-model with the
 * repository contract.
 */
enum class AutoSaveState {
    IDLE, PENDING, SAVING, SAVED,
    /** DEFECT #9: a flush/save failed after bounded retries — edits are NOT on disk. */
    ERROR,
}
