package app.clipforge.feature.export

import app.clipforge.core.model.export.ExportExpectations
import app.clipforge.media.api.ExportValidationPort
import kotlin.math.abs

/**
 * Phase 3: validates a finished video export and decides, separately from execution,
 * whether the file may ship. A playable file whose ONLY problem is duration drift inside
 * the hard bound is accepted with a warning (codec/muxer rounding).
 */
internal class ExportOutputValidation(
    private val validator: ExportValidationPort,
) {
    sealed interface Verdict {
        data class Accepted(val warnings: List<String>) : Verdict
        data class Rejected(val reason: String) : Verdict
    }

    suspend fun validate(
        outputPath: String,
        expectedDurationUs: Long,
        frameRate: Int,
        requireAudio: Boolean,
    ): Verdict {
        val result = validator.validate(
            outputPath,
            ExportExpectations(
                expectedDurationUs = expectedDurationUs,
                frameRate = frameRate,
                requireVideo = true,
                requireAudio = requireAudio,
            ),
        )
        val driftUs = abs(result.durationUs - expectedDurationUs)
        val onlySmallDrift = !result.isValid &&
            result.fileExists && result.readable &&
            result.hasVideo && result.hasVideoSamples && result.videoDurationUs > 0L &&
            (!requireAudio || (result.hasAudio && result.hasAudioSamples)) &&
            result.problems.isNotEmpty() &&
            result.problems.all { it.startsWith("Output duration") } &&
            driftUs <= 1_000_000L
        if (!result.isValid && !onlySmallDrift) {
            return Verdict.Rejected(
                "Exported file failed validation: ${result.problems.firstOrNull()}",
            )
        }
        val driftWarnings = if (onlySmallDrift) {
            listOf("Duration differs from the timeline by ${driftUs / 1000} ms; the file was kept.")
        } else {
            emptyList()
        }
        return Verdict.Accepted(result.warnings + driftWarnings)
    }
}
