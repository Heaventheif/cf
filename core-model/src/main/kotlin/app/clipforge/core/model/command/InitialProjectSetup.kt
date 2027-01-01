package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata

/** Undoable initial project setup. */
class InitialProjectSetup(
    /** Fresh project id generator (injectable for deterministic tests). */
    private val newProjectId: () -> String = { java.util.UUID.randomUUID().toString() },
    /** Creation timestamp (injectable for deterministic tests). */
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Builds a NEW project named [name] by applying the creation commands returned by [setup] on
     * the standalone session.
     */
    fun build(name: String, setup: (fresh: EditorProject) -> List<EditingCommand>): EditorProject {
        val now = clock()
        val fresh = EditorProject(
            metadata = ProjectMetadata(
                projectId = newProjectId(),
                name = name,
                createdAt = now,
                updatedAt = now,
            ),
        )
        // The standalone session: commands are applied (and recorded) exactly like any other edit, but
        // this history is discarded with the build — only [standalone.project] (the RESULT) escapes.
        val standalone = EditingSession(fresh)
        setup(fresh).forEach { standalone.apply(it) }
        return standalone.project
    }
}
