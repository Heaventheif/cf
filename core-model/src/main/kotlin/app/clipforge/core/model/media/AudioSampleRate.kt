package app.clipforge.core.model.media

/**
 * THE one audio sample rate of the whole app: 48 kHz. A `const val` (not an enum): it is used
 * in integer sample math where the compiler must see a compile-time constant.
 */
object AudioSampleRate {
    /** The one output sample rate, in hertz. */
    const val HZ = 48_000
}
