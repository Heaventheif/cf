package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Names the 3D LUT a clip's `effect.lut` grades with (ClipForge 3.2 Phase 7). The table is stored
 * by the app as `luts/<id>.cube`; the project only keeps the id in the clip's extras under
 * [EXTRA_KEY], so a project file stays small. Undo restores the previous id.
 *
 * The id ends up in a file path, so it must satisfy [isStoredLutId] — an imported project cannot
 * carry an id that walks out of the LUT folder.
 */
data class SetClipLutCommand(
    val clipId: String,
    val lutId: String?,
) : EditingCommand {

    companion object {
        const val EXTRA_KEY = "lut"

        /** Longest id accepted; the app stores LUTs under UUIDs. */
        private const val MAX_ID_LENGTH = 64

        /** True for an id that may name a stored LUT: plain letters, digits, `_` and `-`, nothing a path can use. */
        fun isStoredLutId(lutId: String): Boolean =
            lutId.isNotEmpty() && lutId.length <= MAX_ID_LENGTH &&
                lutId.all { it.isLetterOrDigit() || it == '_' || it == '-' }
    }

    override val description =
        if (lutId == null) "remove the LUT of $clipId" else "set the LUT of $lutId for $clipId"

    private var previous: JsonElement? = null
    private var hadPrevious = false

    override fun execute(project: EditorProject): EditorProject {
        require(lutId == null || isStoredLutId(lutId)) { "A LUT id must be a plain name, not a path." }
        val video = project.timeline.videoTracks.patchVideo()
        val overlays = project.timeline.overlayTracks.patchOverlays()
        val audio = project.timeline.audioTracks.patchAudio()
        return project.copy(
            timeline =
                project.timeline.copy(
                    videoTracks = video,
                    overlayTracks = overlays,
                    audioTracks = audio,
                )
        )
    }

    private fun List<VideoTrack>.patchVideo(): List<VideoTrack> = map { t ->
        t.copy(clips = t.clips.map { c -> if (c.id == clipId) c.patched() else c })
    }

    private fun List<OverlayTrack>.patchOverlays(): List<OverlayTrack> = map { t ->
        t.copy(clips = t.clips.map { c -> if (c.id == clipId) c.patched() else c })
    }

    private fun List<AudioTrack>.patchAudio(): List<AudioTrack> = map { t ->
        t.copy(clips = t.clips.map { c -> if (c.id == clipId) c.patched() else c })
    }

    private fun VideoClip.patched(): VideoClip = copy(extras = extrasPatched(extras))

    private fun OverlayClip.patched(): OverlayClip = copy(extras = extrasPatched(extras))

    private fun AudioClip.patched(): AudioClip = copy(extras = extrasPatched(extras))

    private fun extrasPatched(extras: Map<String, JsonElement>): Map<String, JsonElement> {
        hadPrevious = extras.containsKey(EXTRA_KEY)
        previous = extras[EXTRA_KEY]
        return when {
            lutId == null -> extras - EXTRA_KEY
            else -> extras + (EXTRA_KEY to JsonPrimitive(lutId))
        }
    }

    override fun undo(project: EditorProject): EditorProject {
        val restore: (Map<String, JsonElement>) -> Map<String, JsonElement> = { extras ->
            if (hadPrevious) extras + (EXTRA_KEY to requireNotNull(previous))
            else extras - EXTRA_KEY
        }
        return project.copy(
            timeline =
                project.timeline.copy(
                    videoTracks =
                        project.timeline.videoTracks.map { t ->
                            t.copy(
                                clips =
                                    t.clips.map {
                                        if (it.id == clipId) it.copy(extras = restore(it.extras))
                                        else it
                                    }
                            )
                        },
                    overlayTracks =
                        project.timeline.overlayTracks.map { t ->
                            t.copy(
                                clips =
                                    t.clips.map {
                                        if (it.id == clipId) it.copy(extras = restore(it.extras))
                                        else it
                                    }
                            )
                        },
                    audioTracks =
                        project.timeline.audioTracks.map { t ->
                            t.copy(
                                clips =
                                    t.clips.map {
                                        if (it.id == clipId) it.copy(extras = restore(it.extras))
                                        else it
                                    }
                            )
                        },
                )
        )
    }
}
