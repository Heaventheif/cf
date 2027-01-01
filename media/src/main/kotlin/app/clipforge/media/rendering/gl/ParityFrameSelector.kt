package app.clipforge.media.rendering.gl

/**
 * WP4: the PURE frame-selection state machine for [VideoFrameDecoder]'s
 * PARITY_FRAME_SELECTION path. No MediaCodec — the decoder feeds it decoded frames (in
 * decode order) and gets back what to do with each one.
 *
 * INVARIANTS:
 * - One-frame lookahead: a HELD candidate (the newest frame with pts <= target + half) stays
 *   UNRELEASED until the next frame arrives; only when a frame is PAST the window is the held
 *   candidate rendered (the next frame proves it is the newest in-window frame).
 * - The past-window frame becomes PENDING for the NEXT call (never released, never lost) —
 *   the old loop released it, so same-rate content ran one frame ahead forever and every
 *   later request returned "nothing new" (frozen preview).
 * - Frames before target − half that are not the held candidate are DROPPED (release with
 *   render=false — no GPU work), including all pre-roll after a seek.
 * - At most 2 output buffers are held at once (MediaCodec's output pool is small): the held
 *   candidate + the pending past-window frame.
 * - EOS: render the held candidate, if any.
 * - SEEK_BACK/flush clears the held and pending state.
 */
internal class ParityFrameSelector(private val halfWindowUs: Long) {

    /** What the decoder must do with one decoded frame. */
    enum class FrameAction { RENDER, HOLD, DROP, PENDING_NEXT }

    /** The decision for one decoded frame (pts [ptsUs], EOS flag [isEos]) at target [targetUs]. */
    data class Decision(
        val action: FrameAction,
        /** The pts to mark rendered (the frame sent to the surface); null = none. */
        val renderedPtsUs: Long?,
        /** True when the target's frame is proven final (past-window frame or EOS seen). */
        val windowClosed: Boolean,
    )

    /** Held candidate: the newest in-window frame, unreleased. Null = none. */
    private var heldPtsUs: Long? = null

    /** A frame already decoded in a PREVIOUS call that is past THAT call's window. */
    private var pendingPtsUs: Long? = null

    /** The pts of the last frame actually RENDERED to the surface. */
    private var lastRenderedPtsUs: Long? = null

    /**
     * The first decision of a [renderFrameAt] call: whether the frame carried over from the
     * previous call (past ITS window) is in THIS call's window.
     */
    fun takePending(targetUs: Long): Decision {
        val pending = pendingPtsUs
        pendingPtsUs = null
        if (pending == null) return Decision(FrameAction.DROP, null, false)
        return decideFor(pending, targetUs, isEos = false)
    }

    /** The decision for a freshly decoded frame. */
    fun onFrame(ptsUs: Long, targetUs: Long, isEos: Boolean): Decision =
        decideFor(ptsUs, targetUs, isEos)

    private fun decideFor(ptsUs: Long, targetUs: Long, isEos: Boolean): Decision {
        val half = halfWindowUs
        return when {
            // Pre-roll: older than the window's start ([target − half]) — never the
            // candidate (all frames a seek rewound over arrive here; no GPU work).
            ptsUs < targetUs - half -> when {
                isEos && heldPtsUs != null -> renderFinal(heldPtsUs!!)
                isEos -> Decision(FrameAction.DROP, null, true)
                else -> Decision(FrameAction.DROP, null, false)
            }
            // Past the window: the held candidate is proven final.
            ptsUs > targetUs + half -> {
                val held = heldPtsUs
                if (held != null) {
                    if (!isEos) pendingPtsUs = ptsUs
                    renderFinal(held)
                } else if (lastRenderedPtsUs != null &&
                    kotlin.math.abs(lastRenderedPtsUs!! - targetUs) <= half
                ) {
                    // The frame already on the surface is still the nearest one — keep this
                    // frame for the NEXT call (nothing new to render).
                    if (!isEos) pendingPtsUs = ptsUs
                    Decision(if (isEos) FrameAction.DROP else FrameAction.PENDING_NEXT, null, true)
                } else {
                    // Nothing held and the surface frame is stale (e.g. the seek landed past
                    // the target): this is the nearest available frame — render it now.
                    renderFinal(ptsUs)
                }
            }
            // In-window EOS: hold this frame if it is the newest, then render the candidate.
            isEos -> {
                if (heldPtsUs == null || ptsUs >= heldPtsUs!!) heldPtsUs = ptsUs
                renderFinal(heldPtsUs!!)
            }
            // In window but older than the candidate: obsolete (defensive; decode order is
            // ascending).
            heldPtsUs != null && ptsUs < heldPtsUs!! -> Decision(FrameAction.DROP, null, false)
            // In window, newest so far: the new held candidate (the decoder releases the
            // previous candidate with render=false).
            else -> {
                heldPtsUs = ptsUs
                Decision(FrameAction.HOLD, null, false)
            }
        }
    }

    private fun renderFinal(ptsUs: Long): Decision {
        heldPtsUs = null
        lastRenderedPtsUs = ptsUs
        return Decision(FrameAction.RENDER, ptsUs, true)
    }

    /**
     * EOS arrived on an EMPTY output buffer while a candidate is still held: the held
     * frame is final. Clears the candidate state and returns its pts (null when none).
     */
    fun finishHeld(): Long? {
        val held = heldPtsUs ?: return null
        heldPtsUs = null
        pendingPtsUs = null
        lastRenderedPtsUs = held
        return held
    }

    /**
     * Stops tracking the held candidate WITHOUT rendering it (decoder stall give-up): the
     * codec buffer is released by the caller, so a later call must not see a phantom hold.
     * Pending state and lastRenderedPtsUs are preserved.
     */
    fun abandonHeld() {
        heldPtsUs = null
    }

    /** The pts of the newest held candidate (diagnostics/tests). */
    fun heldCandidate(): Long? = heldPtsUs

    /** Clear all state (SEEK_BACK / flush). */
    fun reset() {
        heldPtsUs = null
        pendingPtsUs = null
        lastRenderedPtsUs = null
    }
}
