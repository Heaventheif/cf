package app.clipforge.media.audio.dsp

/**
 * One-pole ballistics shared by the dynamics processors (values in dB). The follower keeps its
 * own state; callers pick the semantics per call.
 */
class LevelEnvelopeFollower(private val attackMs: Double, private val releaseMs: Double) {

    private val attackCoef = DspMath.coef(attackMs)
    private val releaseCoef = DspMath.coef(releaseMs)

    /** Current smoothed value. */
    var value: Float = 0f
        private set

    /**
     * LEVEL semantics: the attack coefficient applies while the value rises toward [target],
     * the release coefficient while it falls.
     */
    fun followLevel(target: Float): Float {
        value = DspMath.smooth(value, target, if (target > value) attackCoef else releaseCoef)
        return value
    }

    /**
     * GAIN-REDUCTION semantics (values <= 0 dB): the attack coefficient applies while the
     * reduction deepens (the value falls toward [target]), the release while it recovers.
     */
    fun followReduction(target: Float): Float {
        value = DspMath.smooth(value, target, if (target < value) attackCoef else releaseCoef)
        return value
    }

    /** Symmetric smoothing (both directions use the attack coefficient). */
    fun followSymmetric(target: Float): Float {
        value = DspMath.smooth(value, target, attackCoef)
        return value
    }

    /** Sets the smoothed value directly (used to prime a detector with its first reading). */
    fun prime(v: Float) {
        value = v
    }

    /** Back to 0 dB. */
    fun reset() {
        value = 0f
    }
}
