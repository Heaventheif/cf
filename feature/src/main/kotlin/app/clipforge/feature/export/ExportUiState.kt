package app.clipforge.feature.export

import app.clipforge.core.model.export.AutoFPS
import app.clipforge.core.model.export.ExportErrorCodes
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.probe.DeviceCapabilities
import app.clipforge.core.model.project.EditorProject
import app.clipforge.feature.R
import app.clipforge.media.api.ExportBackendKind

/**
 * ExportUiState: the presentation snapshot of ONE project's export screen (Phase 2).
 * Built from [ExportRepository.ExportState] by a pure mapper; the Composables only render it.
 */
data class ExportUiState(
    val phase: ExportRepository.State = ExportRepository.State.IDLE,
    val progress: Float = 0f,
    val message: String = "",
    val outputFileUri: String? = null,
    val errorReason: String? = null,
    val errorCode: String? = null,
    val startedAtMs: Long = 0L,
    val backend: ExportBackendKind? = null,
    val warnings: List<String> = emptyList(),
    val audioMissing: Boolean = false,
    val isAudioOnly: Boolean = false,
    /** True when ANOTHER project's export is RUNNING (this screen shows a fresh form). */
    val otherProjectRunning: Boolean = false,
) {
    val running: Boolean get() = phase == ExportRepository.State.RUNNING
}

/**
 * Maps the process-wide repository state to the state of [projectId]. A terminal outcome (or
 * RUNNING job) that belongs to a DIFFERENT project is masked to IDLE for this screen;
 * [ExportUiState.otherProjectRunning] still reports that foreign RUNNING job.
 */
fun ExportRepository.ExportState.toUiState(projectId: String): ExportUiState {
    val foreignProject = this.projectId != null && this.projectId != projectId
    if (foreignProject) {
        return ExportUiState(
            phase = ExportRepository.State.IDLE,
            otherProjectRunning = state == ExportRepository.State.RUNNING,
        )
    }
    return ExportUiState(
        phase = state,
        progress = progress,
        message = message,
        outputFileUri = outputFileUri,
        errorReason = errorReason,
        errorCode = errorCode,
        startedAtMs = startedAtMs,
        backend = backend,
        warnings = warnings,
        audioMissing = audioMissing,
        isAudioOnly = isAudioOnly,
    )
}

/** Project facts + auto-FPS label loaded for the export screen. */
data class ExportProjectInfo(
    val facts: ExportProjectFacts,
    val autoFpsLabel: String,
)

/** Canvas + rendered duration of the project being exported (for estimates). */
data class ExportProjectFacts(
    val canvasWidth: Int,
    val canvasHeight: Int,
    val durationUs: Long,
)

fun projectFactsOf(project: EditorProject): ExportProjectFacts =
    ExportProjectFacts(
        canvasWidth = project.canvas.width,
        canvasHeight = project.canvas.height,
        durationUs = project.timeline.renderedDurationUs,
    )

/** The device encoder gate derived from the probed capabilities (one decision, outside Compose). */
fun deviceGateOf(caps: DeviceCapabilities): ExportDeviceGate {
    val avcLimits = caps.encoderLimitsFor("video/avc")
    val hevcLimits = caps.encoderLimitsFor("video/hevc")
    return ExportDeviceGate(
        maxEncodePx = avcLimits?.let { maxOf(it.maxWidth, it.maxHeight) },
        hevcMaxEncodePx = hevcLimits?.let { maxOf(it.maxWidth, it.maxHeight) },
        hevcSupported = caps.canHardwareEncode("video/hevc"),
        avcLimits = avcLimits,
        hevcLimits = hevcLimits,
    )
}

/** Auto-FPS display label for [project] (dominant source frame rate). */
fun autoFpsLabelOf(project: EditorProject): String = AutoFPS.resolve(project).fps.display

/** Everything the export form renders for the current selection and project facts. */
data class ExportFormProjection(
    val estimateBytes: Long?,
    val advisories: List<ExportAdvisory>,
    val canStart: Boolean,
    val startProblem: String?,
    val customBad: Boolean,
)

/** Pure form decisions — the Composable never calls projection logic inline. */
fun ExportOptionsState.project(facts: ExportProjectFacts?): ExportFormProjection {
    val width = facts?.canvasWidth
    val height = facts?.canvasHeight
    return ExportFormProjection(
        estimateBytes = facts?.let { estimatedSizeBytes(it.canvasWidth, it.canvasHeight, it.durationUs) },
        advisories = facts?.let { advisories(it.canvasWidth, it.canvasHeight, it.durationUs) } ?: emptyList(),
        canStart = canStart(width, height),
        startProblem = startProblem(width, height),
        customBad = resolution == ExportOptionsState.CUSTOM && !customValid(),
    )
}

/** Backend label resource, or null when no backend ran. */
fun exportBackendLabelRes(backend: ExportBackendKind?): Int? = when (backend) {
    ExportBackendKind.GL_COMPOSITION -> R.string.backend_gl
    ExportBackendKind.TRANSFORMER -> R.string.backend_transformer
    null -> null
}

/**
 * Localized error resource for a stable error [code]. Null means the raw [ExportUiState.errorReason]
 * (or the generic unknown-error string) is shown, exactly as before.
 */
fun exportErrorRes(code: String?): Int? = when (code) {
    ExportErrorCodes.UNSUPPORTED_MEDIA ->
        R.string.export_error_unsupported_media
    ExportErrorCodes.EMPTY_PROJECT,
    ExportErrorCodes.NOTHING_TO_EXPORT,
    -> R.string.export_error_empty_project
    ExportErrorCodes.STORAGE_SPACE ->
        R.string.export_error_storage_space
    ExportErrorCodes.OUTPUT_SIZE ->
        R.string.export_error_output_size
    ExportErrorCodes.MISSING_MEDIA ->
        R.string.export_error_missing_media
    ExportErrorCodes.PROJECT_OPEN_FAILED ->
        R.string.export_error_project_open_failed
    ExportErrorCodes.AUDIO_MIXDOWN_FAILED,
    ExportErrorCodes.AUDIO_SOURCE_DECODE,
    ExportErrorCodes.AUDIO_SOURCE_NO_TRACK,
    ExportErrorCodes.AUDIO_OPEN_FAILED,
    -> R.string.export_error_audio_failed
    ExportErrorCodes.NO_AUDIO ->
        R.string.export_no_audio
    ExportErrorCodes.PUBLISH_FAILED ->
        R.string.export_error_publish_failed
    ExportErrorCodes.OUTPUT_VALIDATION ->
        R.string.export_error_validation
    else -> null
}

/** Quality label ("Medium") → localized resource. */
fun qualityResOf(label: String): Int = when (label) {
    "Low" -> R.string.quality_low
    "Medium" -> R.string.quality_medium
    "High" -> R.string.quality_high
    else -> R.string.quality_maximum
}

/** Codec label → resource (the technical names are not translated). */
fun codecResOf(label: String): Int =
    if (label == ExportSettings.VideoCodec.H265.label) R.string.export_codec_h265
    else R.string.export_codec_h264

/** Format label → resource (MP4 / WAV are technical names). */
fun formatResOf(label: String): Int =
    if (label == "WAV") R.string.export_format_wav
    else R.string.export_format_mp4

/** Low #7: a dimension must parse AND sit in the codec-safe 16..8192 range. */
fun invalidCustomDimension(text: String): Boolean {
    val v = text.toIntOrNull()
    return v == null || v !in 16..8192
}

/** 1.2 MB / 340 MB — human-readable byte size. */
internal fun formatSize(bytes: Long): String {
    // Sub-megabyte estimates showed as "0 MB" (integer floor). Show KB until
    // 1 MB, one decimal of MB below 10 MB, then integers.
    val kb = bytes / 1_000.0
    val mb = bytes / 1_000_000.0
    return when {
        kb < 1.0 -> "0 KB"
        mb < 1.0 -> "%.0f KB".format(kb)
        mb < 10.0 -> "%.1f MB".format(mb)
        mb >= 1000.0 -> "%.1f GB".format(mb / 1000.0)
        else -> "%.0f MB".format(mb)
    }
}
