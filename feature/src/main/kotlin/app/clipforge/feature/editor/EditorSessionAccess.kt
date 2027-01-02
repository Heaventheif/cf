package app.clipforge.feature.editor

import app.clipforge.core.model.project.EditorProject

/**
 * Narrow editor-session contract. [ProjectSessionCoordinator] is the single implementation:
 * controllers read the project and session metadata through it instead of resolving
 * ProjectRepository.activeSession() themselves, so the resolution rule lives in one place.
 */
interface EditorSessionAccess {

    /**
     * The project the editor is showing, for read-only UI projections: the live session
     * project, else the read-only snapshot of the last loaded project. Never an edit target.
     */
    fun currentProject(): EditorProject?

    /**
     * The live repository session project; null when no active session exists. This is the
     * only editable source: edits must go through [EditorEditGate], which refuses them when
     * this returns null (stale snapshot protection).
     */
    fun liveProject(): EditorProject?

    /** Id of the project the repository's active session belongs to, or null. */
    fun activeSessionProjectId(): String?

    /** Undo/redo availability and revision of the live session (false/0 without one). */
    fun undoState(): EditorUndoState
}

/** Session-owned undo metadata mirrored into the editor UI state. */
data class EditorUndoState(
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val sessionRevision: Long = 0L,
)
