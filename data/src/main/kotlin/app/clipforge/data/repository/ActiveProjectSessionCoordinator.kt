package app.clipforge.data.repository

import app.clipforge.core.model.AutoSaveState
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.command.SessionAutosaveCoordinator
import app.clipforge.core.model.project.EditorProject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * ActiveProjectSessionCoordinator: owns the single active editing session — the immutable
 * (projectId, session) pair, session activation/discard, undo/redo application and the
 * autosave pipeline (debounced save, stop flush, live autosave indicator).
 * Persistence stays outside through [saveProject] (RoomProjectRepository's
 * ProjectPersistenceCoordinator).
 */
internal class ActiveProjectSessionCoordinator(
    private val scope: CoroutineScope,
    private val saveProject: suspend (EditorProject) -> Unit,
    private val defaultDebounceMs: Long = RoomProjectRepository.DEFAULT_DEBOUNCE_MS,
) {

    /** The immutable (projectId, session) pair — swapped atomically, never mutated. */
    data class ActiveSession(val projectId: String, val session: EditingSession)

    // ONE immutable pair in ONE @Volatile field: every operation reads the reference ONCE
    // into a local and decides on the immutable pair, so the session and its project id
    // can never disagree after a concurrent swap/clear.
    @Volatile private var active: ActiveSession? = null

    /** Defects 3.3 / 4.1 / 4.2: the pure session + autosave state machine (JVM-tested). */
    private val coordinator = SessionAutosaveCoordinator(scope, defaultDebounceMs)

    // Autosave state exposed to the UI (silent indicator).
    private val _autosaveState = MutableStateFlow(AutoSaveState.IDLE)
    val autosaveState: StateFlow<AutoSaveState> = _autosaveState

    init {
        // LIVE autosave indicator: emit the REAL transitions (PENDING inside scheduleAutosave,
        // SAVING/SAVED inside the debounce task itself) as they happen. Single writer of
        // _autosaveState: the state machine's StateFlow is the source of truth.
        scope.launch {
            coordinator.stateFlow.collect { st ->
                _autosaveState.value = when (st) {
                    SessionAutosaveCoordinator.State.IDLE -> AutoSaveState.IDLE
                    SessionAutosaveCoordinator.State.PENDING -> AutoSaveState.PENDING
                    SessionAutosaveCoordinator.State.SAVING -> AutoSaveState.SAVING
                    SessionAutosaveCoordinator.State.SAVED -> AutoSaveState.SAVED
                    // DEFECT #9: a flush that failed all bounded retries is a PERSISTENT
                    // error state (the UI shows "unsaved changes" until it clears).
                    SessionAutosaveCoordinator.State.ERROR -> AutoSaveState.ERROR
                }
            }
        }
    }

    /** ONE atomic read of the active pair. */
    fun current(): ActiveSession? = active

    fun activeSession(): EditingSession? = active?.session

    fun activeSessionProjectId(): String? = active?.projectId

    /** The editing session for [pid] while it is the ACTIVE one, else null. */
    fun sessionFor(pid: String): EditingSession? =
        active?.takeIf { it.projectId == pid }?.session

    fun hasPendingWork(): Boolean = coordinator.hasPendingWork()

    /**
     * Installs [project] as the active session. The outgoing session's pending edits are
     * flushed first; the autosave handle and the active pair publish as ONE indivisible
     * update (onActivated), so no edit/autosave can observe a torn pair.
     */
    suspend fun activate(projectId: String, project: EditorProject) {
        coordinator.openSessionPaired(
            projectId,
            { pid -> saveSession(pid) },
        ) { active = ActiveSession(projectId, EditingSession(project)) }
    }

    /**
     * Drops the session for [projectId] WITHOUT saving (delete flow), paired with the
     * autosave handle clear inside the same critical section.
     */
    fun discard(projectId: String) {
        coordinator.discardSession(projectId) { active = null }
    }

    /** Applies an edit within the session, marks dirty, schedules autosave. */
    fun edit(command: EditingCommand): EditorProject? {
        val s = active?.session ?: return null
        val result = s.apply(command)
        scheduleAutosave()
        return result
    }

    // P4.20: a no-op undo/redo (nothing left to undo/redo) must not schedule an autosave —
    // it rewrote an unchanged project's file (re-stamping updatedAt) for nothing.
    fun undo(): EditorProject? {
        // ONE read for BOTH the canUndo check and the undo call — a second read could pick
        // up a swapped session and undo a DIFFERENT project's edit.
        val s = active?.session ?: return null
        val couldUndo = s.canUndo
        val result = s.undo()
        if (couldUndo) scheduleAutosave()
        return result
    }

    fun redo(): EditorProject? {
        val s = active?.session ?: return null
        val couldRedo = s.canRedo
        val result = s.redo()
        if (couldRedo) scheduleAutosave()
        return result
    }

    /** Debounced autosave of the active session, pinned to its handle (never saves another id). */
    fun scheduleAutosave(debounceMs: Long = defaultDebounceMs) {
        if (active == null) return
        coordinator.scheduleAutosave(debounceMs) { pid -> saveSession(pid) }
    }

    /** Immediate save of the active session; failures propagate to the caller. */
    suspend fun saveNow() = saveNow(saveProject)

    /**
     * Immediate save with a caller-supplied persistence step (rename saves under the
     * project mutex it already holds).
     */
    suspend fun saveNow(saveWith: suspend (EditorProject) -> Unit) {
        val pid = coordinator.activeProjectId
        if (pid != null) {
            coordinator.saveNow { p -> sessionFor(p)?.let { s -> saveWith(s.project) } }
        } else {
            active?.session?.project?.let { saveWith(it) }
        }
    }

    /**
     * DEFECT #9: ON_STOP / onCleared flush on [scope] (the repository's own scope, which
     * outlives the ViewModel) with bounded retry; ends in [AutoSaveState.ERROR] on
     * persistent failure and keeps the session + unsaved edits in memory.
     */
    fun flushPendingEdits() {
        scope.launch {
            coordinator.flushForStop(
                maxRetries = 3,
                backoffStepMs = 500L,
                save = { pid -> saveSession(pid) },
            )
        }
    }

    private suspend fun saveSession(pid: String) {
        sessionFor(pid)?.let { s -> saveProject(s.project) }
    }
}
