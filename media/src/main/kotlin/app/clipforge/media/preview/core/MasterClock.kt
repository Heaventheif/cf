package app.clipforge.media.preview.core

import kotlin.math.abs

/** Monotonic nanosecond time source (System.nanoTime in production, manual in tests). */
fun interface TimeSource {
    fun nanos(): Long
}

object SystemTimeSource : TimeSource {
    override fun nanos(): Long = System.nanoTime()
}

/** Test double: time moves only when the test says so. */
class ManualTimeSource(private var now: Long = 0L) : TimeSource {
    override fun nanos(): Long = now
    fun advanceMs(ms: Long) { now += ms * 1_000_000L }
    fun advanceNanos(n: Long) { now += n }
}

/**
 * MasterClock — the ONE playback clock of the preview, in TIMELINE microseconds. [playAt] lets
 * video + audio start together at a known future instant after pre-roll, so "play" never shows
 * a half-ready first second.
 */
class MasterClock(
    private val time: TimeSource = SystemTimeSource,
    /** Above this error the clock re-anchors immediately instead of slewing. */
    private val snapThresholdUs: Long = 80_000L,
    /** Fraction of the measured error corrected per audio sample (0..1). */
    private val slewGain: Double = 0.12,
    /** Upper bound of one slew step (keeps correction inaudible/invisible). */
    private val maxSlewStepUs: Long = 2_000L,
) {
    private var anchorUs = 0L
    private var anchorNanos = 0L
    private var playing = false
    private var lastReturnedUs = 0L
    private var lastSampleNanos = 0L

    /** Count of hard re-anchors (diagnostics / tests). */
    @Volatile var hardSnaps: Int = 0
        private set

    val isPlaying: Boolean @Synchronized get() = playing

    @Synchronized
    fun seek(us: Long) {
        anchorUs = us
        anchorNanos = time.nanos()
        lastSampleNanos = anchorNanos
        lastReturnedUs = us
    }

    @Synchronized
    fun play() {
        if (playing) return
        anchorNanos = time.nanos()
        lastSampleNanos = anchorNanos
        playing = true
    }

    /** Starts running at the system instant [startNanos] (>= now): position holds until then. */
    @Synchronized
    fun playAt(startNanos: Long) {
        anchorNanos = startNanos
        lastSampleNanos = startNanos
        playing = true
    }

    @Synchronized
    fun pause() {
        if (!playing) return
        anchorUs = rawPositionUs()
        anchorNanos = time.nanos()
        lastReturnedUs = anchorUs
        playing = false
    }

    /** Current timeline position in microseconds. */
    @Synchronized
    fun positionUs(): Long {
        if (!playing) return anchorUs
        val p = rawPositionUs()
        if (p > lastReturnedUs) lastReturnedUs = p
        return lastReturnedUs
    }

    @Synchronized
    fun positionAtNanos(sysNanos: Long): Long {
        if (!playing) return anchorUs
        return anchorUs + ((sysNanos - anchorNanos).coerceAtLeast(0L)) / 1_000L
    }

    /**
     * Audio feedback. [audibleTimelineUs] is the timeline position whose sound was leaving the
     * speaker at system instant [atNanos] (AudioTrack.getTimestamp already includes output
     * latency).
     */
    @Synchronized
    fun onAudioSample(audibleTimelineUs: Long, atNanos: Long) {
        if (!playing) return
        val predicted = anchorUs + (atNanos - anchorNanos) / 1_000L
        val err = audibleTimelineUs - predicted
        if (abs(err) > snapThresholdUs) {
            // Re-anchor so that positionUs(now) is consistent with audio truth.
            anchorUs += err
            lastReturnedUs = anchorUs + (time.nanos() - anchorNanos).coerceAtLeast(0L) / 1_000L
            hardSnaps++
            return
        }
        // Rate-limited like Media3's position smoothing: the clock may speed up / slow down by at most
        // ~10% while converging (a fixed per-sample step would be 20% at our 10 ms sample rate).
        val elapsedUs = ((atNanos - lastSampleNanos) / 1_000L).coerceAtLeast(0L)
        lastSampleNanos = atNanos
        val cap = minOf(maxSlewStepUs, maxOf(100L, elapsedUs / 10))
        val step = (err * slewGain).toLong().coerceIn(-cap, cap)
        anchorUs += step
    }

    private fun rawPositionUs(): Long =
        anchorUs + (time.nanos() - anchorNanos).coerceAtLeast(0L) / 1_000L
}
