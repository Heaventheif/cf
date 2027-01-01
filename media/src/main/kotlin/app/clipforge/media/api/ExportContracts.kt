package app.clipforge.media.api

import app.clipforge.core.model.export.BackendResult
import app.clipforge.core.model.export.ExportErrorCodes
import app.clipforge.core.model.export.ExportExpectations
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.probe.DeviceCapabilities
import app.clipforge.core.model.probe.ProbeResult
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.timeline.TimelineRenderPlan
import java.io.File

/**
 * Stable export contracts consumed by :feature (Phase 1). The router, the pre-flight stage,
 * the output validator and the audio mixdown implementation stay inside :media; only these
 * engine-agnostic types and ports cross the module boundary.
 */

/** The export backend that ran (or will run) the export. Selection stays inside :media. */
enum class ExportBackendKind { TRANSFORMER, GL_COMPOSITION }

/** The routing decision made before any encoding starts. */
data class ExportRoute(
    val backend: ExportBackendKind,
    val reason: String,
    /** Features the Transformer backend cannot render (empty when routed to Transformer). */
    val forcedBy: List<String> = emptyList(),
    /** Non-fatal advisories surfaced before the export starts. */
    val warnings: List<String> = emptyList(),
)

/** Result of running the routed export engine. */
data class ExportRun(
    val result: BackendResult,
    val backendUsed: ExportBackendKind,
    /** Human-readable trail; empty when the first attempt worked. */
    val attempts: List<String>,
)

/** Verdict of the export pre-flight stage. */
sealed class ExportPreflightResult {
    /** All checks passed; the export may start. */
    data class Ready(
        val routing: ExportRoute,
        val renderPlan: TimelineRenderPlan,
        val expectedDurationUs: Long,
        val expectsAudio: Boolean,
    ) : ExportPreflightResult()

    /**
     * A check refused the export; [reason] is the English message and [code] the stable
     * localization key (empty when no code applies).
     */
    data class Failed(val reason: String, val code: String = "") : ExportPreflightResult()
}

/** The export pre-flight port (implemented by :media). */
interface ExportPreflightPort {
    fun check(
        project: EditorProject,
        probes: Map<String, ProbeResult>,
        caps: DeviceCapabilities?,
        settings: ExportSettings = ExportSettings(),
        freeBytes: Long = Long.MAX_VALUE,
    ): ExportPreflightResult

    companion object {
        const val MIN_FREE_BYTES = 200L * 1024 * 1024
    }
}

/** Result of validating a finished export file. */
data class ExportValidationResult(
    val fileExists: Boolean,
    val readable: Boolean,
    /** Longest reported track duration, retained for existing UI/reporting callers. */
    val durationUs: Long,
    val expectedDurationUs: Long,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val videoDurationUs: Long,
    val audioDurationUs: Long,
    val hasVideoSamples: Boolean,
    val hasAudioSamples: Boolean,
    val withinTolerance: Boolean,
    /** True when duration drift is within the hard limit and the file may ship. */
    val withinHardLimit: Boolean,
    val requireVideo: Boolean,
    val requireAudio: Boolean,
    val problems: List<String>,
    val warnings: List<String> = emptyList(),
) {
    val isValid: Boolean
        get() = fileExists && readable && problems.isEmpty() &&
            (!requireVideo || (hasVideo && hasVideoSamples && videoDurationUs > 0L)) &&
            (!requireAudio || (hasAudio && hasAudioSamples && audioDurationUs > 0L)) &&
            (expectedDurationUs <= 0L || withinHardLimit)
}

/** The output-validation port (implemented by :media). */
interface ExportValidationPort {
    suspend fun validate(
        outputUri: String,
        expectations: ExportExpectations,
    ): ExportValidationResult
}

/** The audio-mixdown port used by the audio-only (WAV) export path. */
interface AudioMixdownPort {
    fun expectsAudio(project: EditorProject, plan: TimelineRenderPlan): Boolean

    /** Mixes the project audio into [output] (WAV). Returns false when nothing was written. */
    suspend fun renderWav(
        project: EditorProject,
        plan: TimelineRenderPlan,
        output: File,
    ): Boolean
}

/** A required audio source could not be decoded / has no audio track. */
/** [code] is the stable localization key; [message] stays for logs. */
class AudioSourceException(
    message: String,
    cause: Throwable? = null,
    val code: String = ExportErrorCodes.AUDIO_SOURCE_DECODE,
) : Exception(message, cause)
