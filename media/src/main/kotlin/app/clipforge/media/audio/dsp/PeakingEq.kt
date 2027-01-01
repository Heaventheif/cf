package app.clipforge.media.audio.dsp

/** Peaking EQ: boosts or cuts a band around the centre frequency, width set by Q. */
class PeakingEq(frequencyHz: Double, q: Double, gainDb: Double) : AudioDspProcessor by BiquadCascade(
    Biquad(Biquad.Type.PEAKING, frequencyHz, q, gainDb),
)
