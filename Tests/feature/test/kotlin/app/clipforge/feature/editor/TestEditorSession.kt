package app.clipforge.feature.editor

import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject

/**
 * TEST adapter for [EditorSessionAccess]: controllers take the narrow session contract, so
 * tests supply only the project and undo state they need instead of a whole ProjectRepository.
 */
class TestEditorSession(
    private val project: () -> EditorProject?,
    private val live: () -> EditorProject? = project,
    private val activeId: () -> String? = { live()?.metadata?.projectId },
    private val undo: EditorUndoState = EditorUndoState(),
) : EditorSessionAccess {

    override fun currentProject(): EditorProject? = project()

    override fun liveProject(): EditorProject? = live()

    override fun activeSessionProjectId(): String? = activeId()

    override fun undoState(): EditorUndoState = undo

    companion object {
        /** Session-access fake over an [EditingSession] (project, id and undo metadata). */
        fun of(session: EditingSession?): EditorSessionAccess = TestEditorSession(
            project = { session?.project },
            undo = EditorUndoState(
                canUndo = session?.canUndo == true,
                canRedo = session?.canRedo == true,
                sessionRevision = session?.revision ?: 0L,
            ),
        )
    }
}
