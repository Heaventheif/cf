package app.clipforge.feature.export

import android.content.Context
import app.clipforge.core.model.export.ExportErrorCodes
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.feature.R
import app.clipforge.media.api.AudioMixdownPort
import app.clipforge.media.api.ExportPreflightPort
import java.io.File

/**
 * Phase 3: the audio-only (WAV) export workflow — the same mixdown the video path uses,
 * written as a standalone WAV and published to Music/ClipForge. No video pipeline runs.
 * The repository owns state and terminal transitions; this stage returns the outcome.
 */
internal class AudioOnlyExport(
    private val context: Context,
    private val audioMixdown: AudioMixdownPort,
    private val publisher: ExportPublisher,
    private val freeBytes: () -> Long,
    private val tempFile: (String) -> File = { extension ->
        File(context.cacheDir, "export_${System.currentTimeMillis()}.$extension")
    },
) {
    sealed interface Outcome {
        data class Success(val outputUri: String, val message: String) : Outcome
        data class Failed(val reason: String, val code: String? = null) : Outcome
    }

    suspend fun run(
        project: EditorProject,
        onProgress: (Float, String) -> Unit,
    ): Outcome {
        val renderPlan = TimelineRenderPlan.fromProject(project)
        if (renderPlan.missingSourceRefs.isNotEmpty()) {
            return Outcome.Failed(
                app.clipforge.core.model.export.ExportRefusals.missingMedia(renderPlan.missingSourceRefs, action = "Relink them first."),
                ExportErrorCodes.MISSING_MEDIA,
            )
        }
        if (!audioMixdown.expectsAudio(project, renderPlan)) {
            return Outcome.Failed(
                context.getString(R.string.export_no_audio),
                ExportErrorCodes.NO_AUDIO,
            )
        }
        // Temp WAV lives in cacheDir; its space counts together with the published volume.
        if (freeBytes() < ExportPreflightPort.MIN_FREE_BYTES) {
            return Outcome.Failed(
                "Not enough storage space to export.",
                ExportErrorCodes.STORAGE_SPACE,
            )
        }
        val tempWav = tempFile("wav")
        onProgress(0.05f, context.getString(R.string.export_stage_mixing))
        val wrote = audioMixdown.renderWav(project, renderPlan, tempWav)
        if (!wrote || tempWav.length() <= 44L) {
            tempWav.delete()
            return Outcome.Failed(
                context.getString(R.string.export_no_audio),
                ExportErrorCodes.NO_AUDIO,
            )
        }
        onProgress(0.85f, context.getString(R.string.export_stage_publishing))
        val finalUri = publisher.publishAudio(tempWav)
        if (finalUri == null) {
            tempWav.delete()
            return Outcome.Failed(
                publisher.failureMessage("audio", publisher.lastPublishFailure),
                ExportErrorCodes.PUBLISH_FAILED,
            )
        }
        tempWav.delete()
        // Progress before the terminal state is written by the repository.
        onProgress(1f, context.getString(R.string.export_complete))
        return Outcome.Success(finalUri, context.getString(R.string.export_complete))
    }
}
