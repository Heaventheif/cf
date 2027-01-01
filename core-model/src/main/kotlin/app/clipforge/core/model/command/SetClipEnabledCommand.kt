package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject

/** SetClipEnabledCommand (P5, "Clip state"): toggles ONE clip's enabled flag. */
data class SetClipEnabledCommand(
    val clipId: String,
    val enabled: Boolean,
) : EditingCommand {

    override val description = "clip $clipId ${if (enabled) "enabled" else "disabled"}"
    private var prev: Boolean? = null

    private fun <T : app.clipforge.core.model.project.Clip> withEnabled(clips: List<T>): List<T> =
        clips.map { c ->
            if (c.id != clipId) c
            else { prev = c.enabled; withEnabled(c) }
        }

    private fun <T : app.clipforge.core.model.project.Clip> withEnabled(c: T): T {
        prev = c.enabled
        @Suppress("UNCHECKED_CAST")
        val v = when (c) {
            is app.clipforge.core.model.project.VideoClip -> c.copy(enabled = enabled)
            is app.clipforge.core.model.project.AudioClip -> c.copy(enabled = enabled)
            is app.clipforge.core.model.project.TextClip -> c.copy(enabled = enabled)
            is app.clipforge.core.model.project.OverlayClip -> c.copy(enabled = enabled)
            else -> c
        }
        return v as T
    }

    override fun execute(project: EditorProject): EditorProject = project.copy(
        timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = withEnabled(t.clips)) },
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = withEnabled(t.clips)) },
            textTracks = project.timeline.textTracks.map { t ->
                t.copy(clips = withEnabled(t.clips)) },
            subtitleTracks = project.timeline.subtitleTracks.map { t ->
                t.copy(clips = withEnabled(t.clips)) },
            overlayTracks = project.timeline.overlayTracks.map { t ->
                t.copy(clips = withEnabled(t.clips)) },
        ),
    )

    override fun undo(project: EditorProject): EditorProject =
        SetClipEnabledCommand(clipId, prev ?: true).let { cmd ->
            cmd.prev = prev
            cmd.execute(project)
        }
}
