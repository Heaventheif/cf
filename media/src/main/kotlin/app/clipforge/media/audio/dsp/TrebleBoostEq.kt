package app.clipforge.media.audio.dsp

/** Treble boost: a high shelf above 6 kHz (air and sparkle). */
class TrebleBoostEq(gainDb: Double) : AudioDspProcessor by BiquadCascade(
    Biquad(Biquad.Type.HIGH_SHELF, 6000.0, 0.707, gainDb),
)
