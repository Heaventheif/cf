package app.clipforge.media.audio.dsp

import kotlin.math.exp

/**
 * Overdrive: an asymmetric soft clip (the negative half is compressed harder), which adds the
 * even harmonics of a pushed tube stage. Drives the whole signal; no mix parameter.
 */
class Overdrive(drive: Double) : AudioDspProcessor {

    private val drive = drive.coerceIn(1.0, 10.0).toFloat()

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        return shape(l) to shape(r)
    }

    private fun shape(x: Float): Float {
        val magnitude = kotlin.math.abs(x)
        val shaped = 1f - exp(-drive * magnitude)
        return if (x >= 0f) shaped else -shaped * NEGATIVE_SCALE
    }

    override fun reset() = Unit

    private companion object {
        const val NEGATIVE_SCALE = 0.8f
    }
}
