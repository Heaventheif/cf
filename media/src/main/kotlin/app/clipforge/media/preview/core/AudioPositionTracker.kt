package app.clipforge.media.preview.core

import kotlin.math.abs

/**
 * AudioPositionTracker — turns raw AudioTrack readings into TRUSTWORTHY clock samples. a
 * timestamp taken BEFORE this play session started is stale → rejected; the audible position
 * can never exceed what was actually WRITTEN (clamped);
 */
class AudioPositionTracker(private val rate: Int) {
    data class Sample(val audibleTimelineUs: Long, val atNanos: Long)

    private var restartFrame = 0L
    private var baselineHead = 0L
    private var startNanos = 0L
    private var lastFramePos = -1L
    private var lastTsNanos = -1L
    private var lastAcceptedNanos = 0L
    private val offsets = LongArray(MAX_OFFSETS)
    private var offsetCount = 0
    private var nextOffset = 0
    private var lastHeadSampleNanos = 0L

    /** True once at least one valid, advancing timestamp has been accepted in this session. */
    var hasAdvancingTimestamp = false
        private set

    /** Call every time the AudioTrack is (re)started. */
    fun reset(restartTimelineFrame: Long, baselineHeadPosition: Long, nowNanos: Long) {
        restartFrame = restartTimelineFrame
        baselineHead = baselineHeadPosition
        startNanos = nowNanos
        lastFramePos = -1L; lastTsNanos = -1L
        lastAcceptedNanos = nowNanos
        offsetCount = 0; nextOffset = 0; lastHeadSampleNanos = 0L
        hasAdvancingTimestamp = false
    }

    fun onTimestamp(framePosition: Long, tsNanos: Long, nowNanos: Long, writtenSinceRestart: Long): Sample? {
        if (tsNanos < startNanos) return null                       // produced before this session
        if (abs(tsNanos - nowNanos) > MAX_TS_OFFSET_NANOS) return null
        var played = framePosition - baselineHead
        if (played <= 0) return null                                // nothing has been played yet
        if (framePosition == lastFramePos && tsNanos == lastTsNanos) return null   // duplicate
        lastFramePos = framePosition; lastTsNanos = tsNanos
        played = played.coerceAtMost(writtenSinceRestart.coerceAtLeast(0L))
        lastAcceptedNanos = nowNanos
        hasAdvancingTimestamp = true
        return Sample(AudioTime.framesToUs(restartFrame + played, rate), tsNanos)
    }

    fun needsFallback(nowNanos: Long, fallbackAfterNanos: Long = 500_000_000L): Boolean =
        nowNanos - lastAcceptedNanos > fallbackAfterNanos

    fun onHeadPosition(headPosition: Long, nowNanos: Long, writtenSinceRestart: Long): Sample? {
        val played = (headPosition - baselineHead).coerceAtLeast(0L)
        if (played == 0L) return null                               // nothing output yet
        if (nowNanos - lastHeadSampleNanos >= MIN_HEAD_INTERVAL_NANOS) {
            lastHeadSampleNanos = nowNanos
            offsets[nextOffset] = AudioTime.framesToUs(played, rate) - nowNanos / 1_000L
            nextOffset = (nextOffset + 1) % MAX_OFFSETS
            if (offsetCount < MAX_OFFSETS) offsetCount++
        }
        if (offsetCount == 0) return null
        var total = 0L
        for (i in 0 until offsetCount) total += offsets[i]
        // Sum first, divide once: dividing each term truncated up to (n-1) µs per sample.
        val playedUs = (nowNanos / 1_000L + total / offsetCount)
            .coerceIn(0L, AudioTime.framesToUs(writtenSinceRestart.coerceAtLeast(0L), rate))
        return Sample(AudioTime.framesToUs(restartFrame, rate) + playedUs, nowNanos)
    }

    private companion object {
        const val MAX_OFFSETS = 10
        const val MIN_HEAD_INTERVAL_NANOS = 30_000_000L
        const val MAX_TS_OFFSET_NANOS = 5_000_000_000L
    }
}
