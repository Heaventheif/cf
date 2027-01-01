package app.clipforge.feature.editor

import app.clipforge.core.model.project.Clip

/**
 * Narrow selection contract for editor controllers: read the selected clip and change the
 * selection. [EditorStateCoordinator] is the production implementation.
 */
interface EditorSelectionAccess {

    /** The selected clip in the displayed project, or null. */
    fun selectedClip(): Clip?

    /** The selected clip id, or null. */
    fun selectedClipId(): String?

    /** Selects [clipId] (null clears the selection). */
    fun selectClip(clipId: String?)
}
