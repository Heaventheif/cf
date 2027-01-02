package app.clipforge.core.model.timeline

/**
 * Plan R2/2.3 — ONE rational frame-rate value. Deliberately a data class (not @JvmInline): a
 * value class allows exactly one field, and Fps needs num AND den; one small allocation per
 * frame-rate *decision* (never per frame) is irrelevant.
 */
data class Fps(val num: Int, val den: Int = 1) {

    init {
        require(num > 0 && den > 0) { "fps must be positive: $num/$den" }
    }

    /** The rate as a double (display / estimation only — never for grid math). */
    val fpsDouble: Double get() = num.toDouble() / den

    val isInteger: Boolean get() = den == 1

    /** Display form: "30", "29.97", "23.976". */
    val display: String
        get() = if (isInteger) "$num" else {
            val v = fpsDouble
            when {
                v == Math.floor(v) -> v.toLong().toString()
                // NTSC family: keep the canonical 23.976 / 29.97 / 59.94 forms. The numerators
                // are 24_000 / 30_000 / 60_000 over 1001 — multiples of 1000, NOT of 1001
                // (30_000 % 1001 == 971), so the old guard never matched and 29.97 rendered
                // as "29.970"; the mapping quotient is likewise num / 1000.
                num % 1000 == 0 && den == 1001 -> {
                    when (num / 1000) {
                        24 -> "23.976"
                        30 -> "29.97"
                        60 -> "59.94"
                        else -> String.format(java.util.Locale.US, "%.3f", v)
                    }
                }
                else -> String.format(java.util.Locale.US, "%.3f", v)
            }
        }

    /** Nominal integer rate for rate-control hints (KEY_FRAME_RATE, bitrate). */
    val nominal: Int get() = Math.round(fpsDouble).toInt().coerceIn(1, 240)

    override fun toString(): String = "$num/$den"

    companion object {
        val NTSC_23_976 = Fps(24_000, 1001)
        val NTSC_29_97 = Fps(30_000, 1001)
        val NTSC_59_94 = Fps(60_000, 1001)

        fun of(fps: Int): Fps = Fps(fps, 1)

        /** Rational for a probed double FPS (NTSC-aware) — [FrameTimeMath.rational]. */
        fun fromProbed(fps: Double): Fps {
            val (num, den) = FrameTimeMath.rational(fps)
            return Fps(num, den)
        }
    }
}
