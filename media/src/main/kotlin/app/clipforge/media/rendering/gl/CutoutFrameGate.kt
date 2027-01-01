package app.clipforge.media.rendering.gl

/**
 * Per-clip bookkeeping of WHICH source frame the matte on screen belongs to. Pure state (no GL):
 * [CutoutMaskStage] owns one per clip and feeds it the frame key — the timeline instant of the
 * picture being drawn (0 for still images).
 *
 *  - ONE inference attempt per frame key and per readiness generation: a paused video renders
 *    again for many reasons (slider drags, the matte-ready callback itself) and must not run the
 *    model again on the same picture, whether the last attempt succeeded or failed.
 *  - A JUMP (backwards, or forwards by more than [jumpThresholdUs]: a seek, a scrub, a cut)
 *    bumps [jumpSerial]; the stage then hides the matte on screen (it belongs to another time)
 *    and forgets the smoothing history, so no matte is ever blended with one from before a jump.
 *  - Every inference carries the serial it started under; a result that finishes after a jump
 *    is dropped instead of being uploaded over the new frame.
 */
class CutoutFrameGate(private val jumpThresholdUs: Long = DEFAULT_JUMP_THRESHOLD_US) {

    /** Timeline instant of the last frame fed through [onFrame]; [NO_FRAME] before the first. */
    var lastFrameUs: Long = NO_FRAME
        private set

    /** True when the last [onFrame] was a jump. */
    var jumped: Boolean = false
        private set

    /** True when the last [onFrame] moved to another instant (playback or scrubbing). */
    var advancing: Boolean = false
        private set

    /** Bumped by every jump: an inference started under an older serial is stale. */
    var jumpSerial: Int = 0
        private set

    private var attemptFrameUs: Long = NO_FRAME
    private var attemptGeneration: Int = 0

    /** Feeds the frame being drawn; returns true when it is a jump. */
    fun onFrame(frameUs: Long): Boolean {
        val first = lastFrameUs == NO_FRAME
        advancing = !first && frameUs != lastFrameUs
        jumped = !first && (frameUs < lastFrameUs || frameUs - lastFrameUs > jumpThresholdUs)
        if (jumped) jumpSerial++
        lastFrameUs = frameUs
        return jumped
    }

    /** A preview inference may start for [frameUs]: a picture not attempted yet under [generation]. */
    fun attemptDue(frameUs: Long, generation: Int): Boolean =
        frameUs != attemptFrameUs || generation != attemptGeneration

    fun markAttempt(frameUs: Long, generation: Int) {
        attemptFrameUs = frameUs
        attemptGeneration = generation
    }

    /** True when an inference started under [serial] may still be shown for the current frame. */
    fun isCurrent(serial: Int): Boolean = serial == jumpSerial

    companion object {
        const val NO_FRAME = Long.MIN_VALUE

        /**
         * Forward distance that counts as a jump: far above one playback frame at any frame rate
         * or speed, far below the shortest seek or scrub step.
         */
        const val DEFAULT_JUMP_THRESHOLD_US = 250_000L
    }
}
