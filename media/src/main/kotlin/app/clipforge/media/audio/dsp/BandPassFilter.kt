package app.clipforge.media.audio.dsp

/** Band-pass filter: keeps the band around the centre frequency (0 dB peak gain). */
class BandPassFilter(frequencyHz: Double, q: Double) : AudioDspProcessor by BiquadCascade(
    Biquad(Biquad.Type.BAND_PASS, frequencyHz, q),
)
