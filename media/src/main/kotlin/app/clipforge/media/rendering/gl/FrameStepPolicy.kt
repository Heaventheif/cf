package app.clipforge.media.rendering.gl

/**
 * FrameStepPolicy: decides what the frame-stepped decoder must do for the next requested
 * source time.
 */
internal object FrameStepPolicy {

    enum class Action {
        /** The frame already on the surface is the right one: do nothing, send no new frame. */
        REUSE,

        /** Keep decoding linearly until a frame with pts >= the target. */
        DECODE_FORWARD,

        /** A genuine backward request: seek to the previous sync sample, flush, decode forward. */
        SEEK_BACK,
    }

    fun decide(targetUs: Long, lastRequestedUs: Long, lastRenderedPtsUs: Long): Action = when {
        lastRenderedPtsUs < 0L -> Action.DECODE_FORWARD
        lastRequestedUs >= 0L && targetUs < lastRequestedUs -> Action.SEEK_BACK
        targetUs <= lastRenderedPtsUs -> Action.REUSE
        else -> Action.DECODE_FORWARD
    }
}
