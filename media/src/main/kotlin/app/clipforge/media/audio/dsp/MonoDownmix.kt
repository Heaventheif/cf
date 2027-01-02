package app.clipforge.media.audio.dsp

/** Mono downmix: both channels become the plain average. */
class MonoDownmix : AudioDspProcessor {
    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val m = (l + r) * 0.5f
        return m to m
    }

    override fun reset() = Unit
}
