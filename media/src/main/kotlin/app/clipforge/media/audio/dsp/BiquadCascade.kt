package app.clipforge.media.audio.dsp

/**
 * A serial cascade of [Biquad] stages — the body of every EQ and filter effect. The stages run
 * left to right on both channels.
 */
class BiquadCascade(private val stages: List<Biquad>) : AudioDspProcessor {

    constructor(vararg stage: Biquad) : this(stage.toList())

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        var cl = l
        var cr = r
        for (s in stages) {
            val (yl, yr) = s.process(cl, cr)
            cl = yl
            cr = yr
        }
        return cl to cr
    }

    /** Every stage writes into the shared frame: the EQ / filter family allocates nothing per sample. */
    override fun processInto(l: Float, r: Float, out: AudioDspProcessor.StereoFrame) {
        var cl = l
        var cr = r
        for (s in stages) {
            s.processInto(cl, cr, out)
            cl = out.l
            cr = out.r
        }
        out.l = cl
        out.r = cr
    }

    override fun reset() {
        stages.forEach { it.reset() }
    }
}
