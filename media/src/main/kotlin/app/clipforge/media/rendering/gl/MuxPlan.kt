package app.clipforge.media.rendering.gl

import app.clipforge.core.model.media.AudioSampleRate
import app.clipforge.media.export.SilenceGenerator

/**
 * Pure planning math for [CompositionExportService]'s audio-mux stage (P1.3):
 *
 * 1. The SILENCE CHUNK PLAN — how the mixdown's padding tail is fed to the AAC encoder in
 *    small fixed chunks instead of one contiguous `ByteArray` for the whole tail (10 min of
 *    48 kHz stereo PCM ≈ 115 MB — OOM; tails beyond ~6 h overflow Int frames outright).
 * 2. The VIDEO COPY BUFFER growth decision — sized from `MediaExtractor.sampleSize` BEFORE
 *    `readSampleData` (the platform does NOT signal "buffer too small" with a 0 return on
 *    every build; a >2 MB 4K keyframe crashed the mux and audio was silently dropped).
 */
internal object MuxPlan {

    /** Fixed frames per silence chunk (16 KB stereo 16-bit PCM) — reused, never grown. */
    const val SILENCE_CHUNK_FRAMES = 4096

    /**
     * Frames fed per AAC encoder input buffer: exactly ONE AAC frame (1024 PCM frames,
     * 4096 bytes stereo 16-bit). Larger feeds hand the encoder several AAC frames' worth
     * of PCM under a single pts; encoders that stamp every output frame with that same pts
     * then emit duplicate-timestamp samples, which OEM MediaMuxer implementations reject
     * with a message-less IllegalArgumentException (the "saved WITHOUT sound" failure).
     */
    const val AAC_INPUT_FEED_FRAMES = 1024

    /** Bytes of one [AAC_INPUT_FEED_FRAMES] stereo 16-bit PCM feed. */
    const val AAC_INPUT_FEED_BYTES = AAC_INPUT_FEED_FRAMES * 4

    /** Initial video copy buffer (matches the historical 2 MB default). */
    const val VIDEO_COPY_INITIAL_BYTES = 2 * 1024 * 1024

    /**
     * The number of whole [chunkFrames]-sized feeds (and the final partial) that stream the
     * silence tail [fromUs, toUs) at [sampleRate]. Total frames is the ceil math from
     * [SilenceGenerator.framesFor] (Long — no Int overflow for multi-hour tails); the final
     * chunk is partial, and the byte counts stay bounded by the chunk size for every chunk
     * except that last one.
     */
    fun silenceChunks(
        fromUs: Long,
        toUs: Long,
        sampleRate: Int = AudioSampleRate.HZ,
        chunkFrames: Int = SILENCE_CHUNK_FRAMES,
    ): List<Long> {
        val frames = SilenceGenerator.framesFor(fromUs, toUs, sampleRate)
        if (frames <= 0L) return emptyList()
        val chunk = chunkFrames.toLong().coerceAtLeast(1L)
        return generateSequence(0L) { it + chunk }
            .takeWhile { it < frames }
            .map { minOf(chunk, frames - it) }
            .toList()
    }

    /**
     * The frame counts to feed through ONE codec input buffer of [bufferFrames] capacity: a
     * single silence chunk larger than the buffer SPLITS into buffer-sized pieces (never a
     * truncation — the old `minOf(remaining, chunkBytes)` dropped the rest of the chunk and
     * silently shortened the audio tail). Zero/negative capacities yield no feeds.
     */
    fun silenceChunkSplits(
        chunkFrames: Long,
        bufferFrames: Int,
    ): List<Long> {
        if (chunkFrames <= 0L) return emptyList()
        val cap = bufferFrames.toLong()
        if (cap <= 0L) return emptyList()
        return generateSequence(0L) { it + cap }
            .takeWhile { it < chunkFrames }
            .map { minOf(cap, chunkFrames - it) }
            .toList()
    }

    /**
     * The video copy buffer size needed for a sample of [sampleSize]: the buffer only ever
     * GROWS, and grows to the EXACT sample size (never a doubling guess — the pre-read check
     * already knows the size). A Long sampleSize guards the API's Long type; anything beyond
     * [VIDEO_COPY_MAX_BYTES] is CLAMPED — and a sample that exceeds the clamp is refused by
     * the caller (a real access unit is never that large), so the buffer allocation stays
     * bounded (the old 1 GB ceiling could OOM the export process on a corrupt stream).
     */
    fun videoCopyBufferBytes(
        currentCapacity: Int,
        sampleSize: Long,
        initial: Int = VIDEO_COPY_INITIAL_BYTES,
    ): Int {
        val need = when {
            sampleSize <= 0L -> initial
            sampleSize > VIDEO_COPY_MAX_BYTES -> VIDEO_COPY_MAX_BYTES
            else -> sampleSize.toInt()
        }
        return if (need > currentCapacity) need else currentCapacity
    }

    /**
     * True when a sample of [sampleSize] can NEVER be copied by a buffer bounded to
     * [VIDEO_COPY_MAX_BYTES] — the caller must fail the mux by name instead of truncating
     * the sample or growing the buffer without limit. Non-positive sizes are never a bound
     * violation (they mean "no sample"/EOS in the caller's read loop).
     */
    fun sampleExceedsCopyBound(sampleSize: Long): Boolean =
        sampleSize > VIDEO_COPY_MAX_BYTES

    /**
     * Hard ceiling for a single sample buffer (16 MB — ~4× a "Maximum"-quality 4K keyframe;
     * anything larger is a corrupt/hostile stream, never a real access unit). The old 1 GB
     * ceiling (1 shl 30) could OOM the export process: a single corrupt sampleSize then
     * allocated a quarter of the JVM heap).
     */
    const val VIDEO_COPY_MAX_BYTES = 16 * 1024 * 1024

    /**
     * P2.9 — the OES conversion scratch FBO size for a layer rect on a width×height canvas.
     * The scratch must share the PIXEL aspect of the drawn quad — the quad's pixel size is
     * (rectW·width) × (rectH·height) — so the aspect is (rectW·width)/(rectH·height) (the
     * width/height factor is what the old normalized rectW/rectH ratio was missing, which
     * allocated a 1920×1920 scratch for a 16:9 clip at a square-ish rect). The larger
     * dimension is scaled to the canvas's larger side (full resolution), the other follows
     * the aspect; degenerate inputs return the canvas itself.
     */
    fun oesScratchSize(
        rectW: Float,
        rectH: Float,
        width: Int,
        height: Int,
    ): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 1 to 1
        val wPx = (rectW.toDouble() * width).coerceAtLeast(1e-6)
        val hPx = (rectH.toDouble() * height).coerceAtLeast(1e-6)
        val aspect = wPx / hPx
        val long = maxOf(width, height)
        return if (aspect >= 1.0) {
            long to (long / aspect).toInt().coerceAtLeast(1)
        } else {
            (long * aspect).toInt().coerceAtLeast(1) to long
        }
    }
}
