package app.clipforge.media.audio.dsp

/**
 * A circular delay buffer holding the last [capacity] samples of ONE channel. [write] must be
 * called exactly once per sample; taps address the stream by delay in samples and are read
 * BEFORE the write of the current sample (x[n] itself is never on tap).
 */
class DelayLine(private val capacity: Int) {

    private val buf = FloatArray(capacity.coerceAtLeast(2))
    private val size = buf.size
    private var pos = 0

    /** x[n - d], where x[n] is the sample about to be written; d in 1..capacity - 1. */
    fun tap(d: Int): Float = buf[(pos - d + size) % size]

    /** Linearly interpolated tap at a fractional delay (d < capacity - 1). */
    fun tapFractional(d: Float): Float {
        val i = d.toInt().coerceIn(1, size - 2)
        val f = d - i
        val a = tap(i)
        val b = tap(i + 1)
        return a + (b - a) * f
    }

    /** Appends one sample (overwrites the oldest slot). */
    fun write(x: Float) {
        buf[pos] = x
        pos = if (pos + 1 == size) 0 else pos + 1
    }

    /** Zeroes the buffer. */
    fun reset() {
        buf.fill(0f)
        pos = 0
    }
}
