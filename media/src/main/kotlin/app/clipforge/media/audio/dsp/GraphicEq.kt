package app.clipforge.media.audio.dsp

/**
 * Graphic EQ: one peaking biquad per band at its ISO centre frequency, in series. A band at
 * 0 dB is a true bypass for that band (peaking with unity gain).
 */
@Suppress("SpreadOperator")   // at most ten biquads, built once per clip
class GraphicEq(centreFrequenciesHz: List<Double>, gainsDb: List<Double>, q: Double) :
    AudioDspProcessor by BiquadCascade(
        *centreFrequenciesHz.mapIndexed { i, hz ->
            Biquad(Biquad.Type.PEAKING, hz, q, gainsDb.getOrElse(i) { 0.0 })
        }.toTypedArray(),
    )
