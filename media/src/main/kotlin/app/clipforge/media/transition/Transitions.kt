package app.clipforge.media.transition

import app.clipforge.core.model.feature.FeatureRegistry
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.transition.TransitionMotion
import kotlin.math.abs
import kotlin.math.min

/** Transition engine: progress computation + registry of the balanced transition library. */
object Transitions {

    /** Progress of a transition centered on a clip boundary, 0..1. */
    fun progressAt(
        transition: TransitionInstance,
        boundaryUs: Long,
        timeUs: Long,
    ): Double {
        val half = transition.durationUs / 2.0
        if (half <= 0) return if (timeUs >= boundaryUs) 1.0 else 0.0
        val t = (timeUs - (boundaryUs - half)) / (half * 2)
        return t.coerceIn(0.0, 1.0)
    }

    /** Progress for a transition constrained to the clip's active interval. */
    fun progressWithinClip(
        transition: TransitionInstance,
        clipStartUs: Long,
        clipEndUs: Long,
        timeUs: Long,
        incoming: Boolean,
    ): Double? {
        if (clipEndUs <= clipStartUs || transition.durationUs <= 0L) return null
        val spanUs = min(transition.durationUs, clipEndUs - clipStartUs)
        if (spanUs <= 0L) return null
        val windowStartUs = if (incoming) clipStartUs else clipEndUs - spanUs
        val windowEndUs = if (incoming) clipStartUs + spanUs else clipEndUs
        if (timeUs < windowStartUs || timeUs >= windowEndUs) return null
        return ((timeUs - windowStartUs).toDouble() / spanUs).coerceIn(0.0, 1.0)
    }

    /**
     * Interpolated blend factor [0..1] for the outgoing clip at [timeUs]: 1 = fully visible
     * (before the transition), 0 = fully gone (after).
     */
    fun outgoingVisibility(transition: TransitionInstance, boundaryUs: Long, timeUs: Long): Double =
        1.0 - progressAt(transition, boundaryUs, timeUs)

    /** 0 before the transition, 1 after — for the incoming clip. */
    fun incomingVisibility(transition: TransitionInstance, boundaryUs: Long, timeUs: Long): Double =
        progressAt(transition, boundaryUs, timeUs)

    // Transition type registry (internal plugins, FeatureRegistry ids): DERIVED from the catalog.

    fun registerDefaults() {
        FeatureRegistry.registerTransitionDefaults()
    }

    /** Every transition the catalog defines, in display order. */
    val typeIds: List<String> = app.clipforge.core.model.transition.TransitionCatalog.all.map { it.typeId }

    /** Motion (offset / scale / rotation) of a catalog transition's clip at [progress]. */
    fun motionFor(typeId: String, progress: Double, isIncoming: Boolean): TransitionMotion.Resolved {
        val motion = app.clipforge.core.model.transition.TransitionCatalog.specFor(typeId)?.motion
            ?: return TransitionMotion.Resolved()
        return TransitionMotion.resolve(motion, progress, isIncoming)
    }

    /**
     * Legacy spatial offset (Slide): −1..1 across the boundary. Catalog transitions use
     * [motionFor] instead; this stays for the original ids so their looks are unchanged.
     */
    fun spatialOffset(typeId: String, progress: Double): Double = when (typeId) {
        "transition.slide" -> 1.0 - progress          // slides in from the right
        else -> 0.0
    }

    /** Extra scale for Zoom transitions: >1 during the middle of the transition. */
    fun zoomScale(typeId: String, progress: Double): Double = when (typeId) {
        "transition.zoom" -> 1.0 + 0.2 * (1.0 - abs(2.0 * progress - 1.0))
        // Distinct now: Blur rides a soft S-curve with a BLOOM-zoom (scale up to ×1.15 mid-transition,
        // the classic defocus-in feel); Cinematic a half-lifted ease with a rising PUSH-IN (scale
        // climbing to ×1.06 and staying — the slow dolly feel), never identical to fade at any
        // progress except the endpoints.
        "transition.blur" -> 1.0 + 0.15 * (1.0 - abs(2.0 * progress - 1.0))
        "transition.cinematic" -> 1.0 + 0.06 * progress
        else -> 1.0
    }

    /**
     * The DISTINCT visibility curve of [typeId] at (incoming) [progress]: fade/dissolve stay
     * LINEAR (unchanged visuals for saved projects); blur is a soft S-curve (p²(3−2p)); cinematic
     * a half-lifted ease (½p + ½·smoothstep) that starts faster than fade but lands soft.
     */
    fun transitionVisibility(typeId: String, progress: Double): Double {
        val p = progress.coerceIn(0.0, 1.0)
        return when (typeId) {
            "transition.blur" -> p * p * (3.0 - 2.0 * p)
            "transition.cinematic" -> 0.5 * p + 0.5 * (p * p * (3.0 - 2.0 * p))
            // Catalog transitions: their alpha curve comes from the catalog (identical formula
            // to the legacy ones for SMOOTH / HALF_LIFTED, so a project saved with one of them
            // keeps its look).
            else -> {
                val visibility = app.clipforge.core.model.transition.TransitionCatalog.specFor(typeId)?.visibility
                    ?: return p
                app.clipforge.core.model.transition.TransitionVisibility.incoming(visibility, p)
            }
        }
    }
}
