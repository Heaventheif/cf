package app.clipforge.media.audio.dsp

/**
 * Defense in depth for DSP constructor parameters. The effect schema validates every persisted
 * value once (ARCH-17); these guards keep a hand-built or future processor from dividing by a zero
 * ratio or integrating a non-finite threshold.
 */
internal object DspGuard {
    /** A dB threshold or target inside [-120, 24]; anything non-finite is 0 dB. */
    fun db(value: Double): Double = if (value.isFinite()) value.coerceIn(-120.0, 24.0) else 0.0

    /** A positive dB magnitude (reduction range, amount) inside [0, 96]; non-finite is 0. */
    fun magnitudeDb(value: Double): Double =
        if (value.isFinite()) value.coerceIn(0.0, 96.0) else 0.0

    /**
     * A compressor / expander ratio inside [1, 100]; non-finite or below 1 is 1 (no compression).
     */
    fun ratio(value: Double): Double = if (value.isFinite()) value.coerceIn(1.0, 100.0) else 1.0

    /** A rate or speed in [min, max]; non-finite is [fallback]. */
    fun positive(value: Double, min: Double, max: Double, fallback: Double): Double =
        if (value.isFinite()) value.coerceIn(min, max) else fallback
}
