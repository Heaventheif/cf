package app.clipforge.media.export

import app.clipforge.core.model.export.BackendResult
import app.clipforge.media.api.ExportBackendKind
import app.clipforge.media.api.ExportRoute
import app.clipforge.media.api.ExportRun
import app.clipforge.media.api.ExportServicePort
import app.clipforge.core.model.project.EditorProject
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import app.clipforge.core.model.export.ExportSettings

/** ONE interface for every export backend (Media3 Transformer, GL composition). */
interface ExportBackend {
    val id: ExportBackendKind

    suspend fun export(
        project: EditorProject,
        settings: ExportSettings,
        output: File,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): BackendResult
}

/**
 * Unified export engine. The GL → Transformer direction is never used: GL is chosen precisely
 * because the project needs layers the Transformer would silently drop.
 */
class ExportEngine(private val backends: Map<ExportBackendKind, ExportBackend>) :
    ExportServicePort {

    override suspend fun run(
        routing: ExportRoute,
        project: EditorProject,
        settings: ExportSettings,
        output: File,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
        /** Called before the retry so the caller can reset progress / message. */
        onFallback: (from: ExportBackendKind, to: ExportBackendKind, reason: String) -> Unit,
    ): ExportRun {
        val primary = routing.backend
        val first = attempt(primary, project, settings, output, onProgress, isCancelled)
        val canFallBack = first is BackendResult.Failure &&
            primary == ExportBackendKind.TRANSFORMER &&
            backends.containsKey(ExportBackendKind.GL_COMPOSITION) &&
            !isCancelled()
        if (!canFallBack) return ExportRun(first, primary, emptyList())

        val firstReason = (first as BackendResult.Failure).reason
        val trail = mutableListOf("${label(primary)} failed: $firstReason")
        output.delete()                                   // never reuse a half-written file
        val fallback = ExportBackendKind.GL_COMPOSITION
        onFallback(primary, fallback, firstReason)
        val second = attempt(fallback, project, settings, output, onProgress, isCancelled)
        return when (second) {
            is BackendResult.Failure -> ExportRun(
                BackendResult.Failure(
                    "${trail.first()}; then ${label(fallback)} failed: ${second.reason}",
                    second.cause ?: first.cause,
                ),
                fallback, trail,
            )
            else -> ExportRun(second, fallback, trail)
        }
    }

    private suspend fun attempt(
        id: ExportBackendKind,
        project: EditorProject,
        settings: ExportSettings,
        output: File,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): BackendResult {
        val backend = backends[id] ?: return BackendResult.Failure("No export backend registered for $id")
        return try {
            backend.export(project, settings, output, onProgress, isCancelled)
        } catch (e: CancellationException) {
            // Cancellation is the caller's structured-concurrency state — it must
            // propagate untouched, NEVER be reported as an ordinary export failure
            // (the caller re-checks its coroutine's own state anyway).
            throw e
        } catch (e: Error) {
            // Fatal JVM states (OutOfMemoryError, LinkageError, …) are NOT ordinary export
            // failures: the retry below could not meaningfully continue on a broken JVM, and
            // swallowing an Error hides a crash the process should surface. Only Exception
            // (backend bugs, codec errors, IO) is a retryable/fall-back-able failure.
            throw e
        } catch (e: Exception) {
            // A backend must never take the app (or the retry) down with an uncaught throw.
            BackendResult.Failure(e.message ?: e.javaClass.simpleName, e)
        }
    }

    private fun label(b: ExportBackendKind) = when (b) {
        ExportBackendKind.TRANSFORMER -> "Media3 Transformer"
        ExportBackendKind.GL_COMPOSITION -> "GL composition"
    }
}
