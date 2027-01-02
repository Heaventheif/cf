package app.clipforge.media.rendering.gl

import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.media.export.CodecCapabilityInspector
import app.clipforge.core.model.export.ExportRefusals

/**
 * Everything the GL export needs before it produces a single byte, decided once and without side
 * effects.
 */
internal class PreparedExport(
    val plan: TimelineRenderPlan,
    /** The output size the settings ask for. */
    val width: Int,
    val height: Int,
    /**
     * The output size after the encoder's alignment: what the canvas and the encoder input surface
     * use.
     */
    val alignedWidth: Int,
    val alignedHeight: Int,
    val durationUs: Long,
)

/**
 * The decision whether an export can start: [Ready] with everything the encode needs, or [Refused]
 * with the reason.
 */
internal sealed class ExportPreparation {
    data class Ready(val export: PreparedExport) : ExportPreparation()

    /** [reason] is shown to the user; it names what to fix, never a codec internals dump. */
    data class Refused(val reason: String) : ExportPreparation()

    companion object {
        /**
         * The configuration half of an export, separated from its execution: the render plan, the
         * duration and the codec-aligned size are computed here, and every "this cannot be
         * exported" answer is given here — before the audio mixdown renders a single sample.
         * [encodeVideo]-style re-checks of the size stay as defense in depth for direct callers.
         */
        fun prepare(
            project: EditorProject,
            settings: ExportSettings,
            codecCapabilities: CodecCapabilityInspector,
        ): ExportPreparation {
            val plan = TimelineRenderPlan.fromProject(project)
            ExportRefusals.refusalFor(plan)?.let {
                return Refused(it)
            }
            val durationUs = plan.durationUs
            val (width, height) = settings.outputSize(project.canvas.width, project.canvas.height)
            // The aligned size can exceed what pre-flight validated (a 1080-capped encoder whose
            // 16-alignment bumps 1080 to 1088), so the size gate runs on the aligned pair.
            val (alignedWidth, alignedHeight, sizeProblem) =
                alignedSizeOrProblem(settings, width, height, codecCapabilities)
            if (sizeProblem != null) return Refused(sizeProblem)
            return Ready(
                PreparedExport(plan, width, height, alignedWidth, alignedHeight, durationUs)
            )
        }
    }
}
