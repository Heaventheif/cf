package app.clipforge.media.audio.dsp

/** Bass boost: a low shelf below 100 Hz (the kick / bass region). */
class BassBoostEq(gainDb: Double) : AudioDspProcessor by BiquadCascade(
    Biquad(Biquad.Type.LOW_SHELF, 100.0, 0.707, gainDb),
)
