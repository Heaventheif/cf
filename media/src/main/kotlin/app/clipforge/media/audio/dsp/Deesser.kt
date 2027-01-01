package app.clipforge.media.audio.dsp

import kotlin.math.abs
import kotlin.math.max

/**
 * De-esser: a band-pass detector around the sibilance frequency drives a downward compressor on
 * the FULL signal. Reduction starts when the band level rises [ONSET_DB] above its own slow
 * average and is capped at [amountDb].
 */
class Deesser(frequencyHz: Double, amountDb: Double) : AudioDspProcessor {
    private val amountDb = DspGuard.magnitudeDb(amountDb)

    private val band = Biquad(Biquad.Type.BAND_PASS, frequencyHz, 1.4)
    private val average = LevelEnvelopeFollower(attackMs = 600.0, releaseMs = 600.0)
    private val reduction = LevelEnvelopeFollower(attackMs = 2.0, releaseMs = 80.0)
    private var primed = false

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val bandDb = DspMath.amplitudeDb(abs(band.processMono(max(abs(l), abs(r)))))
        if (!primed && bandDb > DspMath.MIN_DB) {
            primed = true
            average.prime(bandDb)
        }
        val avgDb = average.followSymmetric(bandDb)
        val excess = bandDb - avgDb - ONSET_DB
        val target = if (excess > 0f) -minOf(amountDb.toFloat(), excess * 0.8f) else 0f
        val gain = DspMath.dbToGain(reduction.followReduction(target))
        return l * gain to r * gain
    }

    override fun reset() {
        band.reset()
        average.reset()
        reduction.reset()
        primed = false
    }

    private companion object {
        const val ONSET_DB = 6f
    }
}
