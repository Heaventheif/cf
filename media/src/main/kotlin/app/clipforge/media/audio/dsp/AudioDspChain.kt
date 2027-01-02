package app.clipforge.media.audio.dsp

import app.clipforge.core.model.audio.AudioEffectSchema
import app.clipforge.core.model.project.EffectInstance

/**
 * The ONE audio effect chain of the app: preview and export both run every stereo frame of a
 * clip through an [AudioDspChain] built from the clip's effects, so they cannot diverge.
 *
 * Stages run in clip order. Each stage is an [AudioDspProcessor] behind the effect's
 * "intensity" dry/wet crossfade (intensity 0 = the dry input, bit-exact; the processor is not
 * even run). Disabled effects and unknown type ids are skipped — never a crash.
 *
 * Safety: every stage output is sanitised (NaN / Infinity -> 0, clamped to +/- 8) so a poisoned
 * filter state cannot spread, and a NON-EMPTY chain ends with a hard clamp to [-1, 1] (the mix
 * limiter stage sees a bounded signal). An empty chain returns its input untouched.
 */
class AudioDspChain private constructor(private val stages: List<Stage>) : AudioDspProcessor {

    private class Stage(val processor: AudioDspProcessor, val intensity: Float)

    /** True when nothing is rendered (the identity chain). */
    val isEmpty: Boolean get() = stages.isEmpty()

    private val frame = AudioDspProcessor.StereoFrame()

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        if (stages.isEmpty()) return l to r
        var cl = DspMath.sanitize(l)
        var cr = DspMath.sanitize(r)
        for (s in stages) {
            // Intensity 0 is the dry input bit-exact: the stage is not even run, so its state
            // (an envelope, a delay line) stays untouched until the effect is heard.
            if (s.intensity <= 0f) continue
            s.processor.processInto(cl, cr, frame)
            val sl = DspMath.sanitize(frame.l)
            val sr = DspMath.sanitize(frame.r)
            if (s.intensity >= 1f) {
                cl = sl
                cr = sr
            } else {
                cl += s.intensity * (sl - cl)
                cr += s.intensity * (sr - cr)
            }
        }
        return cl.coerceIn(-1f, 1f) to cr.coerceIn(-1f, 1f)
    }

    /** The chain answers into a caller-owned frame too: the export resampler reuses one per span. */
    override fun processInto(l: Float, r: Float, out: AudioDspProcessor.StereoFrame) {
        val (pl, pr) = process(l, r)
        out.l = pl
        out.r = pr
    }

    override fun reset() {
        stages.forEach { it.processor.reset() }
    }

    companion object {

        private val EMPTY = AudioDspChain(emptyList())

        /** The chain rendering [effects] in order; enabled audio effects only. */
        fun forEffects(effects: List<EffectInstance>): AudioDspChain {
            val stages = effects.filter { it.enabled }.mapNotNull { effect ->
                val processor = AudioDspFactory.processorFor(effect) ?: return@mapNotNull null
                val intensity = AudioEffectSchema.valueOf(effect, AudioEffectSchema.INTENSITY_KEY)
                    .toFloat()
                    .coerceIn(0f, 1f)
                Stage(processor, intensity)
            }
            return if (stages.isEmpty()) EMPTY else AudioDspChain(stages)
        }
    }
}
