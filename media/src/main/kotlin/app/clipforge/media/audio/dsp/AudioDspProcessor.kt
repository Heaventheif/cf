package app.clipforge.media.audio.dsp

/**
 * One stereo audio effect stage. Implementations are STATEFUL (filters, delay lines, envelopes)
 * and belong to exactly one clip stream; the chain owns them. Every implementation is free of
 * android.* imports so the DSP is unit-testable on the JVM.
 */
interface AudioDspProcessor {

    /** A stereo frame the chain reuses, so a stage can answer without allocating a `Pair` per sample. */
    class StereoFrame {
        var l: Float = 0f
        var r: Float = 0f
    }

    /** Transforms one stereo frame (left, right). */
    fun process(l: Float, r: Float): Pair<Float, Float>

    /**
     * Transforms one stereo frame into [out]. The default delegates to [process]; a processor
     * that runs per sample should override it and write [out] directly (no allocation).
     */
    fun processInto(l: Float, r: Float, out: StereoFrame) {
        val (pl, pr) = process(l, r)
        out.l = pl
        out.r = pr
    }

    /** Clears all internal state (delay lines, envelopes, oscillator phases). */
    fun reset()
}
