package app.clipforge.core.model.command

import app.clipforge.core.model.animation.TextAnimation
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.TextClip
import kotlinx.serialization.json.JsonElement

/**
 * Sets (or, with null, removes) the entrance / exit / loop animation of a text or subtitle clip.
 * Stored in the clip's extras under [TextAnimation.EXTRA_KEY]; undo restores the previous entry.
 */
data class SetTextAnimationCommand(
    val clipId: String,
    val settings: TextAnimation.Settings?,
) : EditingCommand {

    override val description = if (settings == null) "remove text animation of $clipId" else "set text animation of $clipId"

    private var previous: JsonElement? = null
    private var hadPrevious = false

    private fun TextClip.patched(): TextClip {
        val cmd = this@SetTextAnimationCommand
        val s = cmd.settings
        return copy(
            extras = when {
                s == null -> extras - TextAnimation.EXTRA_KEY
                else -> extras + (TextAnimation.EXTRA_KEY to TextAnimation.encode(s))
            },
        )
    }

    private fun TextClip.restored(): TextClip = copy(
        extras = if (hadPrevious) extras + (TextAnimation.EXTRA_KEY to requireNotNull(previous)) else extras - TextAnimation.EXTRA_KEY,
    )

    private inline fun patchTracks(
        tracks: List<app.clipforge.core.model.project.TextTrack>,
        patch: (TextClip) -> TextClip,
    ): List<app.clipforge.core.model.project.TextTrack> = tracks.map { t ->
        t.copy(clips = t.clips.map { if (it.id == clipId) patch(it) else it })
    }

    private inline fun patchSubtitles(
        tracks: List<app.clipforge.core.model.project.SubtitleTrack>,
        patch: (TextClip) -> TextClip,
    ): List<app.clipforge.core.model.project.SubtitleTrack> = tracks.map { t ->
        t.copy(clips = t.clips.map { if (it.id == clipId) patch(it) else it })
    }

    override fun execute(project: EditorProject): EditorProject {
        val clip = (project.timeline.textTracks + project.timeline.subtitleTracks).flatMap { it.clips }.firstOrNull { it.id == clipId }
        previous = clip?.extras?.get(TextAnimation.EXTRA_KEY)
        hadPrevious = previous != null
        return project.copy(
            timeline = project.timeline.copy(
                textTracks = patchTracks(project.timeline.textTracks) { it.patched() },
                subtitleTracks = patchSubtitles(project.timeline.subtitleTracks) { it.patched() },
            ),
        )
    }

    override fun undo(project: EditorProject): EditorProject = project.copy(
        timeline = project.timeline.copy(
            textTracks = patchTracks(project.timeline.textTracks) { it.restored() },
            subtitleTracks = patchSubtitles(project.timeline.subtitleTracks) { it.restored() },
        ),
    )
}
