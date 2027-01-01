package app.clipforge.media.audio.dsp

/** High-pass filter: attenuates everything below the cutoff frequency. */
class HighPassFilter(frequencyHz: Double, q: Double) : AudioDspProcessor by BiquadCascade(
    Biquad(Biquad.Type.HIGH_PASS, frequencyHz, q),
)
