package app.clipforge.media.export

/** SilenceGenerator: zeroed PCM buffers for the continuous-audio rule. */
object SilenceGenerator {

    /** A zeroed PCM buffer of [frames] stereo 16-bit samples (little-endian). */
    fun pcm(frames: Int): ByteArray = ByteArray(frames * 4)   // 2ch × 2 bytes

    /**
     * Frames of silence needed to pad [fromUs, toUs) at [sampleRate]: (toUs - fromUs) * rate /
     * 1e6, exact; negative/zero spans produce 0.
     */
    fun framesFor(fromUs: Long, toUs: Long, sampleRate: Int): Long {
        if (toUs <= fromUs) return 0L
        val rate = sampleRate.coerceIn(8_000, 192_000).toLong()
        return ((toUs - fromUs) * rate + 999_999) / 1_000_000   // ceil: never under-fill
    }

    /** Milliseconds of silence for the same span (reporting). */
    fun msFor(fromUs: Long, toUs: Long): Long =
        ((toUs.coerceAtLeast(fromUs) - fromUs) + 999) / 1_000
}
