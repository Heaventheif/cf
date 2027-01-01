package app.clipforge.media.export

import app.clipforge.core.model.export.ExportRefusals
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.probe.DeviceCapabilities
import app.clipforge.core.model.probe.ProbeResult
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.core.model.probe.VideoEncoderLimits
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.media.api.ExportPreflightPort
import app.clipforge.media.api.ExportPreflightResult

/** The ONE pre-flight stage. */
object ExportPreFlight : ExportPreflightPort {

    const val MIN_FREE_BYTES = ExportPreflightPort.MIN_FREE_BYTES   // 200 MB floor

    /**
     * Runs the ordered checks for [project]. [probes] maps sourceRef → probe (production passes an
     * empty map — probed unsupported sources are caught by the relink flow before this stage; the
     * capability is kept and tested).
     */
    override fun check(
        project: EditorProject,
        probes: Map<String, ProbeResult>,
        caps: DeviceCapabilities?,
        settings: ExportSettings,
        freeBytes: Long,
    ): ExportPreflightResult {

        // 1. Unsupported sources: named and loud — never a silent skip.
        val unsupported = probes.values.filter { !it.isSupported }
        if (unsupported.isNotEmpty()) {
            return ExportPreflightResult.Failed(
                "Export cannot start until unsupported media is removed or re-linked.",
                app.clipforge.core.model.export.ExportErrorCodes.UNSUPPORTED_MEDIA,
            )
        }

        // 2. A truly empty project. Any OTHER content (text/subtitle/overlay/ audio clips, effects)
        // keeps the export alive — it fails later, at the render-plan check, with the exact old
        // message.
        val hasContent =
            project.timeline.videoTracks.any { it.clips.isNotEmpty() } ||
                project.timeline.overlayTracks.any { it.clips.isNotEmpty() } ||
                project.timeline.textTracks.any { it.clips.isNotEmpty() } ||
                project.timeline.subtitleTracks.any { it.clips.isNotEmpty() } ||
                project.timeline.audioTracks.any { it.clips.isNotEmpty() } ||
                project.effects.isNotEmpty()
        if (!hasContent) {
            return ExportPreflightResult.Failed(
                "Project has no clips on the timeline.",
                app.clipforge.core.model.export.ExportErrorCodes.EMPTY_PROJECT,
            )
        }

        // 3. Audio-only export: no video pipeline runs — the render-plan and
        //    storage gates below were never applied to it.
        if (settings.audioOnly) {
            return ready(project, caps, settings)
        }

        // 4. Storage floor BEFORE any encoding starts.
        if (freeBytes < MIN_FREE_BYTES) {
            return ExportPreflightResult.Failed(
                "Not enough storage space to export.",
                app.clipforge.core.model.export.ExportErrorCodes.STORAGE_SPACE,
            )
        }

        // 4b. Encoder size gate — the codec's OWN bounds, never another codec's. The gate
        // is strict per-MIME (P1.1): only [DeviceCapabilities.encoderLimitsFor] decides —
        // a per-MIME entry for THIS codec, else the aggregate pair only when THIS codec has a
        // hardware encoder, else the limits are UNKNOWN and the gate stays open. The old
        // `?: VideoEncoderLimits(aggregate)` fallback fabricated a bound for codecs the device
        // never reported one for (a VP9/HEVC ceiling could then refuse an H.264 export, and a
        // software-encoder MIME was gated by hardware limits it never has to obey).
        val sizeProblem = settings.sizeProblem(
            project.canvas.width, project.canvas.height,
            maxSupported = null,
            encoderLimits = caps?.encoderLimitsFor(settings.codec.mimeType),
        )
        if (sizeProblem != null) {
            return ExportPreflightResult.Failed(sizeProblem, app.clipforge.core.model.export.ExportErrorCodes.OUTPUT_SIZE)
        }

        // 5/6. The shared render plan: gaps and missing refs are the preview's own truth — a missing
        // source is refused with the file named, never dropped silently.
        val renderPlan = TimelineRenderPlan.fromProject(project)
        if (renderPlan.missingSourceRefs.isNotEmpty()) {
            return ExportPreflightResult.Failed(
                ExportRefusals.missingMedia(renderPlan.missingSourceRefs, action = "Relink them first."),
                app.clipforge.core.model.export.ExportErrorCodes.MISSING_MEDIA,
            )
        }
        if (renderPlan.segments.isEmpty() && renderPlan.stills.isEmpty()) {
            return ExportPreflightResult.Failed(
                ExportRefusals.NOTHING_TO_EXPORT,
                app.clipforge.core.model.export.ExportErrorCodes.NOTHING_TO_EXPORT,
            )
        }

        return ExportPreflightResult.Ready(
            routing = ExportBackendRouter.route(project, caps, settings),
            renderPlan = renderPlan,
            expectedDurationUs = renderPlan.durationUs,
            expectsAudio = AudioMixdown.expectsAudio(project, renderPlan),
        )
    }

    private fun ready(
        project: EditorProject,
        caps: DeviceCapabilities?,
        settings: ExportSettings,
    ): ExportPreflightResult.Ready {
        val renderPlan = TimelineRenderPlan.fromProject(project)
        return ExportPreflightResult.Ready(
            routing = ExportBackendRouter.route(project, caps, settings),
            renderPlan = renderPlan,
            expectedDurationUs = renderPlan.durationUs,
            expectsAudio = AudioMixdown.expectsAudio(project, renderPlan),
        )
    }
}
