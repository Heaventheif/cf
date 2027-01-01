package app.clipforge.media.rendering.gl

/**
 * FREEZE FRAME — the ONE-SHOT application of the preview's frame-selection rule. At a paused
 * playhead the picture therefore settles on exactly that frame — so the frame a freeze must
 * extract is the newest decoded frame with pts ≤ target + half.
 */
object FreezeFrameRule {

    sealed interface Action {
        /** pts is inside the window: keep this frame as the CURRENT candidate
         *  (release the previous candidate unrendered). */
        data object Hold : Action
        /** pts is past the window: the candidate is final — render it, stop
         *  decoding (this frame itself is not the freeze frame). */
        data object Stop : Action
    }

    /**
     * Source frame duration for [fps] — IDENTICAL to the preview decoder's computation
     * (PreviewVideoDecoder.open: 1e6 / fps clamped to 1..240).
     */
    fun frameDurationUs(fps: Int): Long = 1_000_000L / fps.coerceIn(1, 240)

    /**
     * Half-frame tolerance of the nearest-frame rule — identical to FrameSelector's `half =
     * (frameDur / 2).coerceAtLeast(1)`.
     */
    fun halfWindowUs(frameDurationUs: Long): Long =
        (frameDurationUs / 2).coerceAtLeast(1L)

    /**
     * One-shot decision for a decoded frame at [ptsUs] against the wanted [targetUs] (source time,
     * already mapped through the preview's timeline→source math): [Action.Hold] while the pts
     * stays inside the nearest-frame window, [Action.Stop] on the first frame past it.
     */
    fun decide(ptsUs: Long, targetUs: Long, halfWindowUs: Long): Action =
        if (ptsUs <= targetUs + halfWindowUs) Action.Hold else Action.Stop
}
