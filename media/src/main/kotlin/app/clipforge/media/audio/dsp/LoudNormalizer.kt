package app.clipforge.media.audio.dsp

/** Loudness normalization: a slow AGC toward the target level followed by a -1 dBFS peak cap. */
class LoudNormalizer(targetDb: Double, speed: Double) : AudioDspProcessor {

    private val agc = AutoGain(targetDb, speed)
    private val cap = Limiter(thresholdDb = -1.0, releaseMs = 60.0)

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val (gl, gr) = agc.process(l, r)
        return cap.process(gl, gr)
    }

    override fun reset() {
        agc.reset()
        cap.reset()
    }
}
