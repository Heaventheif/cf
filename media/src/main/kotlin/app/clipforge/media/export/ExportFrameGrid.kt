package app.clipforge.media.export

import app.clipforge.core.model.timeline.Fps
import app.clipforge.core.model.timeline.FrameTimeMath

/**
 * Contract (frame-accurate delivery) VFR→CFR: the SAMPLER (decoder side) must show the frame
 * with source PTS <= t_n < next source PTS; duplicates/drops are implied by the grid, not by
 * decoder timestamps — decoder PTS are NEVER passed to the encoder.
 */
object ExportFrameGrid {

    const val MICROS_PER_SECOND = 1_000_000L

    /** Exact frame period estimate (ceil) — display/diagnostic use only. */
    fun frameDurationUs(fps: Int): Long = FrameTimeMath.frameDurationUs(fps)

    /** Exact frame period estimate (ceil) — display/diagnostic use only. */
    fun frameDurationUs(fps: Fps): Long = FrameTimeMath.frameDurationUs(fps.num, fps.den)

    /** Total output frames on the half-open grid [0, durationUs). */
    fun totalFrames(durationUs: Long, fps: Int): Long = FrameTimeMath.totalFrames(durationUs, fps)

    /** Total output frames on the half-open grid [0, durationUs) at a rational rate. */
    fun totalFrames(durationUs: Long, fps: Fps): Long =
        FrameTimeMath.totalFrames(durationUs, fps.num, fps.den)

    /** Timeline instant to render for output frame [n], clamped to the duration. */
    fun frameTimeUs(n: Long, fps: Int, durationUs: Long): Long =
        FrameTimeMath.frameTimestampUs(n, fps).coerceAtMost(durationUs.coerceAtLeast(0L))

    /** Timeline instant to render for output frame [n], clamped to the duration. */
    fun frameTimeUs(n: Long, fps: Fps, durationUs: Long): Long =
        FrameTimeMath.frameTimestampUs(n, fps.num, fps.den).coerceAtMost(durationUs.coerceAtLeast(0L))

    /** Monotonic PTS (µs) of output frame [n] — the ONLY sanctioned video PTS source. */
    fun videoPtsUs(n: Long, fps: Int): Long = FrameTimeMath.videoPtsUs(n, fps)

    /** Monotonic PTS (µs) of output frame [n] — the ONLY sanctioned video PTS source. */
    fun videoPtsUs(n: Long, fps: Fps): Long = FrameTimeMath.videoPtsUs(n, fps.num, fps.den)

    /**
     * Audio PTS (µs) of PCM sample index [sample] at [sampleRate] — the ONLY sanctioned PTS source
     * for the audio track.
     */
    fun audioPtsUs(sample: Long, sampleRate: Int): Long =
        (sample * MICROS_PER_SECOND) / sampleRate.coerceIn(8_000, 192_000)

    /** Number of PCM samples that exactly cover [durationUs] at [sampleRate]. */
    fun audioSamplesFor(durationUs: Long, sampleRate: Int): Long {
        // ceil(durationUs * rate / 1e6): exact math; rounded UP so the audio stream is never SHORTER
        // than the timeline (the muxer would then truncate the file's duration to the audio track's
        // length).
        val product = durationUs.coerceAtLeast(0L) * sampleRate.coerceIn(8_000, 192_000).toLong()
        return (product + MICROS_PER_SECOND - 1) / MICROS_PER_SECOND
    }

    /**
     * EOS gate: true ONLY when the playhead has reached/passed the total duration AND all pending
     * encoder buffers have been flushed (drained to the codec's EOS flag).
     */
    fun maySignalEos(currentTimeUs: Long, totalDurationUs: Long, encoderDrained: Boolean): Boolean =
        currentTimeUs >= totalDurationUs && encoderDrained
}
