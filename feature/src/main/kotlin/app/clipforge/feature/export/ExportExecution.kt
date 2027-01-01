package app.clipforge.feature.export

import app.clipforge.core.model.export.BackendResult
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.project.EditorProject
import app.clipforge.media.api.ExportBackendKind
import app.clipforge.media.api.ExportRoute
import app.clipforge.media.api.ExportServicePort
import java.io.File

/**
 * Phase 3: runs one routed export through the engine port and owns progress throttling
 * (per-frame callbacks are reduced so the notification binder is not flooded).
 */
internal class ExportExecution(
    private val exportEngine: ExportServicePort,
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    data class Result(
        val outcome: BackendResult,
        val backendUsed: ExportBackendKind,
        val audioWarning: String?,
    )

    suspend fun run(
        routing: ExportRoute,
        project: EditorProject,
        settings: ExportSettings,
        output: File,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit,
        onFallback: (String) -> Unit,
    ): Result {
        var lastEmitFraction = -1f
        var lastEmitMs = 0L
        val reportProgress: (Float) -> Unit = { fraction ->
            val now = clock()
            val firstFrame = lastEmitFraction < 0f
            val crossedPercent =
                (fraction * 100).toInt() != (lastEmitFraction * 100).toInt()
            val timeElapsed = now - lastEmitMs >= 500L
            if (firstFrame || crossedPercent || timeElapsed) {
                lastEmitFraction = fraction
                lastEmitMs = now
                onProgress(fraction)
            }
        }
        val run = exportEngine.run(
            routing, project, settings, output, reportProgress,
            isCancelled = isCancelled,
            onFallback = { _, _, reason ->
                lastEmitFraction = -1f
                onFallback(reason)
            },
        )
        val outcome = run.result
        return Result(
            outcome = outcome,
            backendUsed = run.backendUsed,
            audioWarning = (outcome as? BackendResult.AudioWarning)?.reason,
        )
    }
}
