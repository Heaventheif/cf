package app.clipforge.core.model.export

import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * The reasons no export path can start, with their wording in ONE place: the pre-flight, the GL
 * path, the Transformer path and the audio-only export all show these strings (DEBT-16).
 */
object ExportRefusals {
    const val NOTHING_TO_EXPORT = "Nothing on the timeline to export."
    const val ZERO_DURATION = "Timeline duration is zero."

    fun missingMedia(
        sourceIds: Collection<String>,
        action: String = "Relink them before exporting.",
    ): String = "Missing media source(s): ${sourceIds.joinToString()}. $action"

    /**
     * The refusal for a plan that cannot be exported at all — missing media first (the file is
     * named), then nothing to render, then a zero duration — or null when the plan can start.
     * [stillsCount] false treats a stills-only timeline as empty (the Transformer path renders
     * video only).
     */
    fun refusalFor(plan: TimelineRenderPlan, stillsCount: Boolean = true): String? =
        when {
            plan.missingSourceRefs.isNotEmpty() -> missingMedia(plan.missingSourceRefs)
            plan.segments.isEmpty() && (!stillsCount || plan.stills.isEmpty()) -> NOTHING_TO_EXPORT
            plan.durationUs <= 0L -> ZERO_DURATION
            else -> null
        }
}
