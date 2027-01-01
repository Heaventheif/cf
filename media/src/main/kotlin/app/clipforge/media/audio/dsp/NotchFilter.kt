package app.clipforge.media.audio.dsp

/** Notch filter: removes a narrow band around the centre frequency. */
class NotchFilter(frequencyHz: Double, q: Double) : AudioDspProcessor by BiquadCascade(
    Biquad(Biquad.Type.NOTCH, frequencyHz, q),
)
