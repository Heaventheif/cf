package app.clipforge.media.export

import app.clipforge.media.audio.dsp.AudioDspProcessor

import app.clipforge.core.model.media.AudioSampleRate
import app.clipforge.media.audio.VolumeGainCurve
import app.clipforge.media.audio.dsp.AudioDspChain
import kotlin.math.ceil

/**
 * Pure source-rate conversion math for the audio mixdown: gain curve, linear interpolation
 * between decoded frames and the anti-alias pre-filter window.
 */
internal object AudioMixResampler {

    /**
     * Phase 2.3: the box-filter window for the anti-alias pre-filter — the number of source
     * samples one output sample skips (source samples per output sample), bounded so extreme
     * speeds cost at most 64 adds per sample. 1 = bypass (no downsampling, old behavior).
     */
    fun antiAliasWindow(srcStepPerOut: Double): Int =
        if (srcStepPerOut <= 1.0) 1 else minOf(64, ceil(srcStepPerOut).toInt())

    /**
     * Linear gain at [relUs] microseconds into the clip — DELEGATES to the shared
     * [VolumeGainCurve] (the SAME curve the preview mixer uses, gain = volume × fadeIn × fadeOut ×
     * VOLUME-keyframe envelope).
     */
    fun gainAt(relUs: Double, c: AudioMixdown.Contribution): Float =
        gainAt(relUs, c, app.clipforge.core.model.audio.FadeShape.decode(c.fadeShape))

    /** Same gain with the fade shape decoded once per span instead of once per sample. */
    fun gainAt(relUs: Double, c: AudioMixdown.Contribution, fadeShape: app.clipforge.core.model.audio.FadeShape): Float =
        VolumeGainCurve.gainAt(
            relUs = relUs,
            durationUs = c.durationUs,
            volume = c.volume,
            fadeInUs = c.fadeInUs,
            fadeOutUs = c.fadeOutUs,
            fadeShape = fadeShape,
            volumeKeyframes = c.volumeKeyframes,
        ).toFloat()

    /** The two source frames a span interpolates between: the previous one (t, l, r) and the new one. */
    data class SpanInput(
        val prevT: Double,
        val prevL: Float,
        val prevR: Float,
        val ts: Double,
        val l: Float,
        val r: Float,
    )

    /**
     * ONE resampling span of the contribution decoder, extracted verbatim so the source-rate
     * conversion is pure and JVM-testable.
     *
     * Order per output sample: interpolate -> audio effects ([dsp], bypassed when null or
     * empty: that path is bit-identical to the pre-effects code) -> clip gain. The preview
     * feeder applies the same effects-before-gain order, so fades stay true fades under a
     * compressor and both engines agree.
     */
    fun resampleSpan(
        c: AudioMixdown.Contribution,
        outIndex: Long,
        endOutIndex: Long,
        speed: Double,
        input: SpanInput,
        dsp: AudioDspChain? = null,
        emit: (index: Long, l: Float, r: Float) -> Unit,
    ): Long {
        val prevT = input.prevT
        val prevL = input.prevL
        val prevR = input.prevR
        val ts = input.ts
        val l = input.l
        val r = input.r
        val chain = dsp?.takeIf { !it.isEmpty }
        val fadeShape = app.clipforge.core.model.audio.FadeShape.decode(c.fadeShape)
        val frame = AudioDspProcessor.StereoFrame()
        var i = outIndex
        while (i < endOutIndex) {
            val tlUs = i * 1_000_000.0 / AudioSampleRate.HZ
            val srcT = c.sourceInUs + (tlUs - c.startUs) * speed
            if (srcT > ts) return i
            if (srcT >= prevT) {
                val frac = if (ts > prevT) ((srcT - prevT) / (ts - prevT)).toFloat() else 0f
                val g = gainAt(tlUs - c.startUs, c, fadeShape)
                if (chain != null) {
                    chain.processInto(prevL + (l - prevL) * frac, prevR + (r - prevR) * frac, frame)
                    emit(i, frame.l * g, frame.r * g)
                } else {
                    emit(i, (prevL + (l - prevL) * frac) * g, (prevR + (r - prevR) * frac) * g)
                }
            }
            i++
        }
        return i
    }
}

/**
 * Moving-average anti-alias pre-filter over the skipped source window. At step ≤ 1 it is a
 * bit-exact bypass. A window change (decoder output format change) resets the ring; an
 * unchanged window keeps its running average.
 */
internal class AntiAliasFilter(stepPerOut: Double) {

    var window: Int = AudioMixResampler.antiAliasWindow(stepPerOut)
        private set

    private var ringL = FloatArray(window)
    private var ringR = FloatArray(window)
    private var count = 0
    private var idx = 0
    private var sumL = 0f
    private var sumR = 0f

    /** Left sample after filtering the last pushed pair. */
    var outL = 0f
        private set

    /** Right sample after filtering the last pushed pair. */
    var outR = 0f
        private set

    fun configure(stepPerOut: Double) {
        val newWindow = AudioMixResampler.antiAliasWindow(stepPerOut)
        if (newWindow != window) {
            window = newWindow
            ringL = FloatArray(window)
            ringR = FloatArray(window)
            count = 0
            idx = 0
            sumL = 0f
            sumR = 0f
        }
    }

    fun push(lRaw: Float, rRaw: Float) {
        if (window <= 1) {
            outL = lRaw
            outR = rRaw
            return
        }
        if (count == window) {
            sumL -= ringL[idx]
            sumR -= ringR[idx]
        } else {
            count++
        }
        ringL[idx] = lRaw
        ringR[idx] = rRaw
        sumL += lRaw
        sumR += rRaw
        idx = (idx + 1) % window
        outL = sumL / count
        outR = sumR / count
    }
}
