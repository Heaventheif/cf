package app.clipforge.media.audio.dsp

/**
 * Deterministic white-noise generator (xorshift32). Seeded on purpose: the DSP chain must be
 * reproducible for identical input, so the vinyl / radio noise never uses a random device source.
 */
class DspNoise(private val seed: Int = DEFAULT_SEED) {

    private var state = seed

    /** Uniform white noise in -1..1. */
    fun next(): Float {
        var x = state
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        state = x
        return (x ushr 8).toFloat() / (1 shl 24).toFloat() * 2f - 1f
    }

    /** Back to the very first value of the sequence. */
    fun reset() {
        state = seed
    }

    private companion object {
        /** Any non-zero seed; this one is fixed so every chain instance sounds the same. */
        const val DEFAULT_SEED = 0x2545F491
    }
}
