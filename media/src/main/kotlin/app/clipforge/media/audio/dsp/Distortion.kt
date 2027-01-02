package app.clipforge.media.audio.dsp

import kotlin.math.tanh

/** Distortion: hard-ish tanh saturation driven by [drive]; [mix] blends it with the dry input. */
class Distortion(drive: Double, mix: Double) : AudioDspProcessor {

    private val drive = drive.coerceIn(1.0, 20.0).toFloat()
    private val mixGain = mix.coerceIn(0.0, 1.0).toFloat()
    private val normalize = 1f / tanh(this.drive)

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val wl = tanh(drive * l) * normalize
        val wr = tanh(drive * r) * normalize
        return (l + mixGain * (wl - l)) to (r + mixGain * (wr - r))
    }

    override fun reset() = Unit
}
