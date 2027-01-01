package app.clipforge.media.preview.core

import app.clipforge.core.model.timeline.FrameTimeMath

/**
 * FramePacer — vsync-aligned frame selection (replaces `postDelayed` at a fixed 33 ms). The
 * render thread wakes at every display vsync (Choreographer).
 */
class FramePacer(
    private val fpsNum: Int,
    private val fpsDen: Int = 1,
) {
    init { require(fpsNum > 0 && fpsDen > 0) }

    enum class Action { RENDER, SKIP }

    data class Decision(
        val action: Action,
        val frameIndex: Long,
        val frameStartUs: Long,
        /** Frames that should have been shown between the previous render and this one. */
        val dropped: Int,
        /** Value for eglPresentationTimeANDROID. */
        val presentationNanos: Long,
    )

    private var lastRenderedIndex = Long.MIN_VALUE

    fun frameIndexAt(us: Long): Long = FrameTimeMath.frameIndexAt(us, fpsNum, fpsDen)

    /** First microsecond that belongs to [index] (ceil, so frameIndexAt(frameStartUs(i)) == i for NTSC rates). */
    fun frameStartUs(index: Long): Long = FrameTimeMath.frameStartUs(index, fpsNum, fpsDen)

    val frameDurationUs: Long get() = Math.round(fpsDen * 1_000_000.0 / fpsNum)

    fun reset() { lastRenderedIndex = Long.MIN_VALUE }

    /** Forget "already rendered" so the next call renders even if the index did not change (edit while paused). */
    fun invalidate() = reset()

    fun onVsync(
        vsyncNanos: Long,
        displayPeriodNanos: Long,
        clock: MasterClock,
    ): Decision {
        val present = vsyncNanos + displayPeriodNanos
        val posUs = clock.positionAtNanos(present).coerceAtLeast(0L)
        return decide(posUs, present, displayPeriodNanos)
    }

    /** Same as [onVsync] but with the exact expected presentation time reported by Choreographer (API 33+). */
    fun onPresent(presentNanos: Long, displayPeriodNanos: Long, clock: MasterClock): Decision =
        decide(clock.positionAtNanos(presentNanos).coerceAtLeast(0L), presentNanos, displayPeriodNanos)

    /** Pure core used by [onVsync] and directly by tests / paused rendering. */
    fun decide(positionUs: Long, presentationNanos: Long, displayPeriodNanos: Long): Decision {
        val idx = frameIndexAt(positionUs)
        val frameStart = frameStartUs(idx)
        if (idx == lastRenderedIndex) {
            return Decision(Action.SKIP, idx, frameStart, 0, presentationNanos)
        }
        val contentPeriodNanos = fpsDen * 1_000_000_000L / fpsNum
        // 2% tolerance: a 60.00 Hz panel (16.6667 ms) vs 60 fps content must count drops.
        val countDrops = displayPeriodNanos in 1..(contentPeriodNanos * 102 / 100)
        val gap = if (lastRenderedIndex == Long.MIN_VALUE || idx < lastRenderedIndex) 0
        else (idx - lastRenderedIndex - 1).toInt().coerceAtLeast(0)
        lastRenderedIndex = idx
        return Decision(Action.RENDER, idx, frameStart, if (countDrops) gap else 0, presentationNanos)
    }
}
