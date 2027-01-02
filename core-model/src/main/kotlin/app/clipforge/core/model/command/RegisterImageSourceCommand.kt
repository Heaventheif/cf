package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource

/**
 * Adds a still image to the project's media sources WITHOUT a clip: the background image of a
 * cutout. Undo removes the source again unless a clip still uses it.
 */
data class RegisterImageSourceCommand(val source: ImageSource) : EditingCommand {

    override val description = "add image source ${source.displayName}"

    override fun execute(project: EditorProject): EditorProject =
        if (project.mediaSources.images.any { it.id == source.id }) {
            project
        } else {
            project.copy(
                mediaSources = project.mediaSources.copy(images = project.mediaSources.images + source),
            )
        }

    override fun undo(project: EditorProject): EditorProject {
        if (project.isImageSourceReferenced(source.id)) return project
        return project.copy(
            mediaSources = project.mediaSources.copy(images = project.mediaSources.images.filter { it.id != source.id }),
        )
    }
}

/**
 * True when any clip on ANY track kind uses the image source: as its `sourceRef` (an overlay
 * logo / watermark) or as the cutout backdrop stored in its `backgroundRemoval` extras.
 */
fun EditorProject.isImageSourceReferenced(sourceId: String): Boolean =
    sequenceOf(timeline.videoTracks, timeline.audioTracks, timeline.textTracks, timeline.subtitleTracks, timeline.overlayTracks)
        .flatten()
        .any { track -> track.clips.any { it.referencesImageSource(sourceId) } }

private fun app.clipforge.core.model.project.Clip.referencesImageSource(sourceId: String): Boolean {
    if (sourceRef == sourceId) return true
    val backdrop = extras["backgroundRemoval"]
        as? kotlinx.serialization.json.JsonObject ?: return false
    val id = (backdrop["backgroundSourceId"] as? kotlinx.serialization.json.JsonPrimitive)?.content
    return id == sourceId
}
