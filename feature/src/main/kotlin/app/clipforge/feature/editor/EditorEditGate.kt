package app.clipforge.feature.editor

import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.TrackLockGate
import app.clipforge.feature.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * EditorEditGate: the ONE command path for the editor. Every controller mutates the
 * project through [edit], which keeps the error clear, track-lock gate, repository
 * edit, UI refresh and preview reload in one fixed order.
 */
internal class EditorEditGate(
    private val session: EditorSessionAccess,
    private val env: EditorContext,
    private val state: MutableStateFlow<UiState>,
    /** Applies the command to the repository session (the only write to the project). */
    private val applyEdit: (EditingCommand) -> Unit,
    private val refresh: () -> Unit,
    private val reloadPreview: () -> Unit,
) : EditorEditCommands {

    /** Runs [command], refreshes the UI state and reloads the preview when [reload] is true. */
    override fun edit(command: EditingCommand, reload: Boolean) {
        state.update { it.copy(errorMessage = null) }
        // Stale snapshot gate: a command must never run against a read-only loaded project
        // after the repository session is gone (repository.edit would silently no-op).
        if (session.liveProject() == null) {
            showError(env.string(R.string.error_session_lost))
            return
        }
        // Track lock gate: clip-mutating commands on a locked or hidden track are refused
        // with a visible error instead of no-op'ing.
        if (isBlockedByTrackLock(command)) {
            showError(env.string(R.string.error_track_locked))
            return
        }
        applyEdit(command)
        refresh()
        if (reload) reloadPreview()
    }

    /** True when [command] mutates a clip that lives on a locked or hidden track. */
    private fun isBlockedByTrackLock(command: EditingCommand): Boolean =
        TrackLockGate.isBlocked(command, session.currentProject())

    override fun showError(message: String) {
        state.update { it.copy(errorMessage = message) }
    }

    fun dismissError() {
        state.update { it.copy(errorMessage = null) }
    }
}
