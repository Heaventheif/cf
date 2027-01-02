package app.clipforge.media.api

import android.content.Context
import android.graphics.Bitmap
import app.clipforge.core.model.probe.DeviceCapabilities
import app.clipforge.core.model.probe.ProbeResult
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.TextClip
import java.io.File

/**
 * The MediaEngine PORTS (Phase 1 facade unification): thin, engine-agnostic interfaces for
 * every capability the app layers consume. :feature depends on these types (plus the pure
 * contracts in :core-model), never on the concrete engine classes — Media3, MediaCodec,
 * OpenGL and caching internals stay encapsulated inside :media implementations.
 *
 * [app.clipforge.media.preview.PreviewController] is the preview port (a.k.a. PreviewSession)
 * and stays where it is: it is already an interface owned by :media.
 */

/** The preview session port (plan name: PreviewSession) — see [app.clipforge.media.preview.PreviewController]. */
typealias PreviewSession = app.clipforge.media.preview.PreviewController

/** The freeze-frame clip window model (pure timeline mapping, shared with the preview core). */
typealias ClipSpec = app.clipforge.media.preview.core.ClipSpec

/** Media probing: per-URI capability probes and device codec capabilities. */
interface MediaProbing {
    suspend fun probe(uriString: String): ProbeResult
    fun deviceCapabilities(): DeviceCapabilities
}

/** The export service port: runs one routed export through the wired backends. */
interface ExportServicePort {
    suspend fun run(
        routing: ExportRoute,
        project: EditorProject,
        settings: app.clipforge.core.model.export.ExportSettings,
        output: File,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
        onFallback: (from: ExportBackendKind, to: ExportBackendKind, reason: String) -> Unit = { _, _, _ -> },
    ): ExportRun
}

/** Waveform peaks for a media window (one normalized 0..1 value per bucket). */
interface WaveformSource {
    fun peaks(
        context: Context,
        uri: String,
        durationUs: Long,
        buckets: Int = 200,
        startUs: Long = 0L,
        isActive: () -> Boolean = { true },
    ): FloatArray
}

/** Timeline video thumbnails (cached; disk cache owned by the implementation). */
interface ThumbnailSource {
    fun thumbnail(uriString: String, timeUs: Long, widthPx: Int = 256): Bitmap?
    fun thumbnails(
        uriString: String,
        timesUs: List<Long>,
        widthPx: Int = 256,
        isActive: () -> Boolean = { true },
        onFrame: (timeUs: Long, bitmap: Bitmap) -> Unit,
    )
}

/** Text layout measurement shared by the preview overlay and the editor's selection frame. */
interface TextMeasurement {
    /**
     * Tight content bounds as bitmap fractions (left, top, right, bottom in 0..1).
     * [isSubtitle] selects the SAME vertical anchor draw() uses (bottom-anchored subtitles
     * vs vertically centered regular text) so the frame hugs the glyphs where they render.
     */
    fun measureBounds(clip: TextClip, width: Int = 720, height: Int = 720, isSubtitle: Boolean = false): FloatArray?
}

/** Single-frame extraction from a video clip (e.g. freeze frames). */
interface FrameExtractor {
    suspend fun extractToJpeg(
        spec: ClipSpec,
        timelineUs: Long,
        rotationDegrees: Int,
        maxLongSidePx: Int,
        imageId: String,
        displayName: String,
        outFile: File,
    ): ImageSource?
}

/** Thermal/memory pressure snapshot for the editor's performance governor. */
data class ResourceSnapshot(
    val thermalStatus: Int,
    val thermalPressure: Boolean,
    val memoryPressure: Boolean,
    val availableRamMb: Long,
)

/** Thermal/memory pressure source for the editor's performance governor. */
interface ResourceWatching {
    fun refresh(): ResourceSnapshot
}
