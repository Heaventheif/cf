package app.clipforge.media.audio.dsp

/** Low-shelf EQ: boosts or cuts everything below the corner frequency. */
class LowShelfEq(frequencyHz: Double, gainDb: Double) : AudioDspProcessor by BiquadCascade(
    Biquad(Biquad.Type.LOW_SHELF, frequencyHz, 0.707, gainDb),
)
