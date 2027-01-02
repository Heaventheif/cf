package app.clipforge.media.preview

import app.clipforge.media.preview.core.PreviewTuning
import app.clipforge.media.preview.core.QualityGovernor
import app.clipforge.media.preview.core.TransportMachine

/**
 * Plain-text preview diagnostics for bug reports. Pure formatting: the controller builds
 * the snapshot on the render thread and publishes the text through the volatile
 * diagnostics field.
 */
internal data class PreviewDiagnosticsSnapshot(
    val state: TransportMachine.State,
    val positionUs: Long,
    val durationUs: Long,
    val clockPlaying: Boolean,
    val hardSnaps: Int,
    val quality: QualityGovernor.Quality,
    val ceiling: QualityGovernor.Quality,
    val deviceMaxInstances: Int?,
    val displayPeriodNanos: Long,
    val tuning: PreviewTuning,
    val editTimeMaxFps: Int,
    val decoderHardCap: Int,
    val totalPresented: Long,
    val totalDropped: Long,
    val audioUnderrunFrames: Long,
    val audioCappedCount: Int,
    val decoderCount: Int,
    val decoderEntries: List<String>,
    val blocked: Set<String>,
    val failures: Map<String, Int>,
    val refused: Set<String>,
)

internal fun formatPreviewDiagnostics(s: PreviewDiagnosticsSnapshot): String = buildString {
    appendLine(
        "state=${s.state} pos=${s.positionUs}us dur=${s.durationUs}us " +
            "clockPlaying=${s.clockPlaying} hardSnaps=${s.hardSnaps}"
    )
    appendLine(
        "quality=${s.quality} ceiling=${s.ceiling} deviceMaxInstances=${s.deviceMaxInstances} " +
            "displayPeriod=${s.displayPeriodNanos / 1000}us"
    )
    appendLine(
        "tuning=${s.tuning.baseQuality.name} base editCap=${s.editTimeMaxFps}fps " +
            "hardCap=${s.decoderHardCap} longSide<=${s.tuning.longSideMax}"
    )
    appendLine(
        "presented=${s.totalPresented} dropped=${s.totalDropped} " +
            "audioUnderrunFrames=${s.audioUnderrunFrames} audioCapped=${s.audioCappedCount}"
    )
    appendLine("decoders=${s.decoderCount}: " + s.decoderEntries.joinToString())
    appendLine("blocked=${s.blocked} failures=${s.failures} refused=${s.refused}")
}
