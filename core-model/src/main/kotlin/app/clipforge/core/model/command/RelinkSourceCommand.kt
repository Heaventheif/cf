package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject

/**
 * Re-links a media source reference to a new URI (Media Relinking screen). Only the stored URI
 * changes — the source file is never modified.
 */
data class RelinkSourceCommand(
    val sourceRef: String,
    val newUri: String,
) : EditingCommand {

    override val description = "relink source $sourceRef"

    private var previousUri: String? = null

    override fun execute(project: EditorProject): EditorProject {
        previousUri = project.mediaSources.videos.firstOrNull { it.id == sourceRef }?.uri
            ?: project.mediaSources.images.firstOrNull { it.id == sourceRef }?.uri
            ?: project.mediaSources.audio.firstOrNull { it.id == sourceRef }?.uri
        return project.copy(
            mediaSources = project.mediaSources.copy(
                videos = project.mediaSources.videos.map { if (it.id == sourceRef) it.copy(uri = newUri) else it },
                images = project.mediaSources.images.map { if (it.id == sourceRef) it.copy(uri = newUri) else it },
                audio = project.mediaSources.audio.map { if (it.id == sourceRef) it.copy(uri = newUri) else it },
            )
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        val old = previousUri ?: return project
        return project.copy(
            mediaSources = project.mediaSources.copy(
                videos = project.mediaSources.videos.map { if (it.id == sourceRef) it.copy(uri = old) else it },
                images = project.mediaSources.images.map { if (it.id == sourceRef) it.copy(uri = old) else it },
                audio = project.mediaSources.audio.map { if (it.id == sourceRef) it.copy(uri = old) else it },
            )
        )
    }
}
