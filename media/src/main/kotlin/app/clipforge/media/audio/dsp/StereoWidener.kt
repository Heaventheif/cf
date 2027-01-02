package app.clipforge.media.audio.dsp

/**
 * Stereo widener (mid/side): the side signal is scaled by [width] around the untouched mid.
 * width 1 = unchanged, 0 = mono, up to 2 = wider. The mono sum (l + r = 2 * mid) is preserved.
 */
class StereoWidener(width: Double) : AudioDspProcessor {

    private val side = width.coerceIn(0.0, 2.0).toFloat()

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val mid = (l + r) * 0.5f
        val diff = (l - r) * 0.5f * side
        return (mid + diff) to (mid - diff)
    }

    override fun reset() = Unit
}
