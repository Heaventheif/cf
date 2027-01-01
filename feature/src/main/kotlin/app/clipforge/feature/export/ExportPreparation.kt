package app.clipforge.feature.export

import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.export.AutoFPS
import app.clipforge.core.model.export.ExportErrorCodes
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.project.EditorProject
import app.clipforge.media.api.ExportPreflightPort
import app.clipforge.media.api.ExportPreflightResult
import app.clipforge.media.api.MediaProbing

/**
 * Phase 3: prepares one export request before any encoding runs — saves the project, loads
 * it (active session or disk), resolves AUTO frame rate, checks free space/pre-flight and
 * returns either the resolved inputs or the refusal reason.
 */
internal class ExportPreparation(
    private val projectRepository: ProjectRepository,
    private val preflight: ExportPreflightPort,
    private val prober: MediaProbing,
    private val freeBytes: () -> Long,
    private val projectFor: suspend (String) -> EditorProject?,
) {
    sealed interface Outcome {
        data class Ready(
            val project: EditorProject,
            val settings: ExportSettings,
            val preflightResult: ExportPreflightResult.Ready,
        ) : Outcome

        data class Failed(val reason: String, val code: String? = null) : Outcome
    }

    suspend fun prepare(
        projectId: String,
        requested: ExportSettings,
        onPreparing: () -> Unit,
    ): Outcome {
        projectRepository.saveNow()
        val project = projectFor(projectId)
            ?: return Outcome.Failed(
                "Project could not be opened for export.",
                ExportErrorCodes.PROJECT_OPEN_FAILED,
            )
        val settings = if (requested.fpsMode == ExportSettings.FpsMode.AUTO) {
            requested.copy(resolvedAutoFps = AutoFPS.resolve(project).fps)
        } else {
            requested
        }
        val check = preflight.check(
            project, emptyMap(), prober.deviceCapabilities(), settings, freeBytes(),
        )
        return when (check) {
            is ExportPreflightResult.Failed ->
                Outcome.Failed(check.reason, check.code.ifEmpty { null })
            is ExportPreflightResult.Ready -> {
                onPreparing()
                Outcome.Ready(project, settings, check)
            }
        }
    }
}
