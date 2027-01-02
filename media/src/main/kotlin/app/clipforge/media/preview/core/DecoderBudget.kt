package app.clipforge.media.preview.core

/** DecoderBudget — how many simultaneous hardware video decoders the preview may use. */
object DecoderBudget {
    const val DEFAULT_HARD_CAP = 4

    fun compute(
        /** Smallest maxSupportedInstances over the hardware decoders of the codecs in use; null = unknown. */
        reportedMaxInstances: Int?,
        qualityCap: Int,
        hardCap: Int = DEFAULT_HARD_CAP,
    ): Int {
        val device = when {
            reportedMaxInstances == null || reportedMaxInstances <= 0 -> hardCap
            reportedMaxInstances <= 2 -> 1
            else -> (reportedMaxInstances - 1).coerceAtMost(hardCap)
        }
        return minOf(device, qualityCap).coerceAtLeast(1)
    }
}
