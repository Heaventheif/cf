package app.clipforge.media.audio.dsp

/**
 * Voice enhance: high-pass at 90 Hz (rumble), a +4 dB presence shelf at 3 kHz and a gentle
 * compressor. [amount] blends the processed signal with the dry input inside the effect.
 */
class VoiceEnhancer(private val amount: Double) : AudioDspProcessor {

    private val tone = BiquadCascade(
        Biquad(Biquad.Type.HIGH_PASS, 90.0, 0.707),
        Biquad(Biquad.Type.HIGH_SHELF, 3000.0, 0.707, 4.0),
    )
    private val compressor = FeedForwardCompressor(thresholdDb = -24.0, ratio = 2.5, attackMs = 10.0, releaseMs = 120.0)

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val mix = amount.coerceIn(0.0, 1.0).toFloat()
        val (tl, tr) = tone.process(l, r)
        val (wl, wr) = compressor.process(tl, tr)
        return l + mix * (wl - l) to r + mix * (wr - r)
    }

    override fun reset() {
        tone.reset()
        compressor.reset()
    }
}
