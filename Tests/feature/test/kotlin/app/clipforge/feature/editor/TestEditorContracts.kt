package app.clipforge.feature.editor

import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.project.Clip

/** TEST fake for [EditorEditCommands]: records commands and errors, then delegates the edit. */
class FakeEditCommands(
    private val onEdit: (EditingCommand) -> Unit = {},
) : EditorEditCommands {
    val commands = mutableListOf<EditingCommand>()
    val errors = mutableListOf<String>()

    override fun edit(command: EditingCommand, reload: Boolean) {
        commands.add(command)
        onEdit(command)
    }

    override fun showError(message: String) {
        errors.add(message)
    }
}

/** TEST fake for [EditorSelectionAccess]. */
class FakeSelectionAccess(
    private val clip: () -> Clip? = { null },
    private val onSelect: (String?) -> Unit = {},
) : EditorSelectionAccess {
    override fun selectedClip(): Clip? = clip()

    override fun selectedClipId(): String? = clip()?.id

    override fun selectClip(clipId: String?) = onSelect(clipId)
}

/** TEST fake for [EditorPlaybackAccess]. */
class FakePlaybackAccess(
    private val positionUs: () -> Long = { 0L },
    private val frameDuration: () -> Long = { 33_333L },
) : EditorPlaybackAccess {
    val sought = mutableListOf<Long>()
    var reloads = 0
    var pollingStarts = 0

    override fun currentPositionUs(): Long = positionUs()

    override fun seekTo(positionUs: Long) {
        sought.add(positionUs)
    }

    override fun frameDurationUs(): Long = frameDuration()

    override fun reloadPreview() {
        reloads++
    }

    override fun ensurePolling() {
        pollingStarts++
    }
}
