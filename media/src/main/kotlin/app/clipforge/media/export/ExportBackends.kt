package app.clipforge.media.export

import android.content.Context
import app.clipforge.core.model.project.EditorProject
import app.clipforge.media.rendering.gl.CompositionExportService
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.export.BackendResult
import app.clipforge.media.api.ExportBackendKind

/** Media3 Transformer adapter for the unified [ExportBackend] interface. */
class TransformerBackend(private val context: Context) : ExportBackend {
    override val id = ExportBackendKind.TRANSFORMER

    override suspend fun export(
        project: EditorProject, settings: ExportSettings, output: File,
        onProgress: (Float) -> Unit, isCancelled: () -> Boolean,
    ): BackendResult =
        when (val r = TransformerExportService(context).exportProject(project, settings, output, onProgress)) {
            is TransformerExportService.ExportOutcome.Success -> BackendResult.Success
            is TransformerExportService.ExportOutcome.Failure -> BackendResult.Failure(r.reason, r.cause)
        }
}

/** GL composition adapter. The GL service is blocking, so it runs on Dispatchers.Default here. */
class GlCompositionBackend(private val context: Context) : ExportBackend {
    override val id = ExportBackendKind.GL_COMPOSITION

    override suspend fun export(
        project: EditorProject, settings: ExportSettings, output: File,
        onProgress: (Float) -> Unit, isCancelled: () -> Boolean,
    ): BackendResult = withContext(Dispatchers.Default) {
        // Light on resources: encode at slightly lowered priority (not the starving background cgroup: decoder waits have timeouts) so the UI / other apps stay
        // responsive and the device does not heat up (the hardware encoder does the heavy work).
        val tid = android.os.Process.myTid()
        val oldPriority = runCatching { android.os.Process.getThreadPriority(tid) }.getOrDefault(0)
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE) }
        try {
        when (val r = CompositionExportService(context).exportProject(project, settings, output, onProgress, isCancelled)) {
            is CompositionExportService.ExportOutcome.Success -> BackendResult.Success
            is CompositionExportService.ExportOutcome.SuccessWithAudioWarning -> BackendResult.AudioWarning(
                "The video was saved WITHOUT sound: the audio track could not be attached" +
                    (if (r.reason.isNotBlank()) " (${r.reason})" else "") + ".",
            )
            is CompositionExportService.ExportOutcome.Failure -> BackendResult.Failure(r.reason, r.cause)
        }
        } finally {
            runCatching { android.os.Process.setThreadPriority(oldPriority) }
        }
    }
}

object ExportBackends {
    fun engine(context: Context) = ExportEngine(
        mapOf(
            ExportBackendKind.TRANSFORMER to TransformerBackend(context),
            ExportBackendKind.GL_COMPOSITION to GlCompositionBackend(context),
        ),
    )
}
