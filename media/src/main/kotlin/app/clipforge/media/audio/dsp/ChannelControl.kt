package app.clipforge.media.audio.dsp

/**
 * Channel control: 0 = both, 1 = left only, 2 = right only, 3 = swap. A "only" channel is
 * copied to both outputs so the clip stays audible on both speakers.
 */
class ChannelControl(private val mode: Int) : AudioDspProcessor {

    override fun process(l: Float, r: Float): Pair<Float, Float> = when (mode) {
        1 -> l to l
        2 -> r to r
        3 -> r to l
        else -> l to r
    }

    override fun reset() = Unit
}
