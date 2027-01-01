package app.clipforge.media.preview

/**
 * PreviewStatsTracker — render-thread frame statistics window and publish throttle.
 * Pure bookkeeping: the controller feeds presented/playing frames and applies the returned
 * decisions. Owns total counters, the ~1 s performance window and the 250 ms state-publish cap.
 */
internal class PreviewStatsTracker(
    private val windowMs: Long = 1_000L,
    private val publishIntervalMs: Long = 250L,
) {

    data class WindowSummary(val frames: Int, val dropped: Int, val avgRenderMs: Double)

    var totalPresented: Long = 0L
        private set
    var totalDropped: Long = 0L
        private set
    private var winFrames = 0
    private var winDropped = 0
    private var winRenderNanos = 0L
    private var winStartMs = 0L
    private var lastPublishMs = 0L

    /** Records one presented frame; true when the throttled state publish is due. */
    fun onPresented(nowMs: Long): Boolean {
        totalPresented++
        // Throttled: the first frame is announced at once (UI/tests learn the picture is up), then ≤ 4×/s.
        if (totalPresented == 1L || nowMs - lastPublishMs > publishIntervalMs) {
            lastPublishMs = nowMs
            return true
        }
        return false
    }

    /** Records one playing frame; returns the completed window summary when the window elapses. */
    fun onPlayingFrame(dropped: Int, renderNanos: Long, nowMs: Long): WindowSummary? {
        winFrames++
        winDropped += dropped
        totalDropped += dropped
        winRenderNanos += renderNanos
        if (winStartMs == 0L) winStartMs = nowMs
        if (nowMs - winStartMs < windowMs) return null
        val avgMs = if (winFrames > 0) winRenderNanos / 1e6 / winFrames else 0.0
        val summary = WindowSummary(winFrames, winDropped, avgMs)
        winFrames = 0
        winDropped = 0
        winRenderNanos = 0L
        winStartMs = nowMs
        return summary
    }
}
