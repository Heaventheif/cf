package app.clipforge.core.model.command

import app.clipforge.core.model.audio.FadeShape
import app.clipforge.core.model.project.EditorProject

/** Sets the fade curve of an audio clip (null = back to the default linear); undo restores it. */
data class SetFadeShapeCommand(
    val clipId: String,
    val shape: FadeShape?,
) : EditingCommand {

    override val description = "fade shape ${shape?.name ?: "linear"} on $clipId"

    private var previous: String? = null
    private var found = false

    private fun EditorProject.patched(name: String?): EditorProject = copy(
        timeline = timeline.copy(
            audioTracks = timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { if (it.id == clipId) it.copy(fadeShape = name) else it })
            },
        ),
    )

    override fun execute(project: EditorProject): EditorProject {
        val clip = project.timeline.audioTracks.flatMap { it.clips }.firstOrNull { it.id == clipId }
        previous = clip?.fadeShape
        found = clip != null
        return project.patched(shape?.name)
    }

    override fun undo(project: EditorProject): EditorProject =
        if (found) project.patched(previous) else project
}
