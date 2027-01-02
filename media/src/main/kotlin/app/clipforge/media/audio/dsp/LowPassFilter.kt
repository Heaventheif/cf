package app.clipforge.media.audio.dsp

/** Low-pass filter: attenuates everything above the cutoff frequency. */
class LowPassFilter(frequencyHz: Double, q: Double) : AudioDspProcessor by BiquadCascade(
    Biquad(Biquad.Type.LOW_PASS, frequencyHz, q),
)
