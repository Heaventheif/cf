package app.clipforge.media.export

/**
 * AacEncoderPlan: the ORDERED list of encoder configurations the audio mux tries before it
 * gives up (pure data, JVM-testable).
 */
object AacEncoderPlan {

    /** One configure() attempt. [maxInputSize]/[profileLc] null/false = key omitted. */
    data class Attempt(
        val bitRate: Int,
        val maxInputSize: Int?,
        val profileLc: Boolean,
    ) {
        val label: String
            get() = "${bitRate / 1000}k" +
                (maxInputSize?.let { "+maxIn$it" } ?: "") +
                (if (profileLc) "+LC" else "")
    }

    /** Variants in preference order (the first is the historical configuration). */
    val attempts: List<Attempt> = listOf(
        Attempt(bitRate = 128_000, maxInputSize = 16 * 1024, profileLc = false),
        Attempt(bitRate = 128_000, maxInputSize = null, profileLc = false),
        Attempt(bitRate = 128_000, maxInputSize = null, profileLc = true),
        Attempt(bitRate = 96_000, maxInputSize = null, profileLc = false),
    )

    /** Stock (AOSP) software AAC encoders — the dependable fallback when a vendor codec refuses. */
    private val STOCK_NAMES = listOf("c2.android.aac.encoder", "OMX.google.aac.encoder")

    /** Candidate encoder names, most promising first. */
    fun candidateOrder(deviceEncoders: List<String>): List<String?> {
        val out = LinkedHashSet<String?>()
        out += null
        STOCK_NAMES.filter { it in deviceEncoders }.forEach { out += it }
        deviceEncoders.forEach { out += it }
        return out.toList()
    }

    /** Short, bounded human summary of what failed (for the user-facing warning). */
    fun summarize(failures: List<String>, max: Int = 3): String {
        if (failures.isEmpty()) return "no AAC encoder available"
        val shown = failures.take(max).joinToString("; ")
        val more = failures.size - max
        return if (more > 0) "$shown; +$more more" else shown
    }
}
