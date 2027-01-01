package app.clipforge.media.audio.dsp

/** High-shelf EQ: boosts or cuts everything above the corner frequency. */
class HighShelfEq(frequencyHz: Double, gainDb: Double) : AudioDspProcessor by BiquadCascade(
    Biquad(Biquad.Type.HIGH_SHELF, frequencyHz, 0.707, gainDb),
)
