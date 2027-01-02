package app.clipforge.core.model

import app.clipforge.core.model.project.EditorProject
import java.io.InputStream
import java.io.OutputStream

/** ProjectArchivePort: the archiving seam :feature depends on. */
interface ProjectArchivePort {

    /** Result of writing a project + its media to an archive stream. */
    data class ArchiveResult(val mediaCount: Int, val skipped: List<String>)

    /** Result of importing an archive as a new project. */
    data class ImportResult(val project: EditorProject, val missingMediaIds: List<String>)

    /** Serializes [project] + copies every referenced media file into [output]. */
    suspend fun archive(project: EditorProject, output: OutputStream): ArchiveResult

    /**
     * Imports an archive as a NEW project (fresh id, media extracted to app storage, source URIs
     * re-linked); the repository persists it.
     */
    suspend fun import(input: InputStream, repository: ProjectRepository): ImportResult
}
