package app.clipforge.feature.editor

import app.clipforge.core.model.command.EditingCommand

/**
 * Narrow edit contract for editor controllers: the one gated command path plus the
 * user-visible error channel. [EditorEditGate] is the only production implementation.
 */
interface EditorEditCommands {

    /** Runs [command] through the edit gate (stale-session and track-lock checks included). */
    fun edit(command: EditingCommand, reload: Boolean = true)

    /** Shows a user-visible editor error message. */
    fun showError(message: String)
}
