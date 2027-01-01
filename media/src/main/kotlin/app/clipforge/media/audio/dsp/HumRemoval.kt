package app.clipforge.media.audio.dsp

/** Hum removal: two narrow notches at the mains frequency and its first harmonic (2f). */
class HumRemoval(frequencyHz: Double, q: Double) : AudioDspProcessor by BiquadCascade(
    Biquad(Biquad.Type.NOTCH, frequencyHz, q),
    Biquad(Biquad.Type.NOTCH, frequencyHz * 2.0, q),
)
