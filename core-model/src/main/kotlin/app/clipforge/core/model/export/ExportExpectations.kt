package app.clipforge.core.model.export

/**
 * Requirements for validating one exported media file (moved from :media's OutputValidator
 * with its pure tolerance math — the validator itself stays in :media next to the codecs).
 */
data class ExportExpectations(
    val expectedDurationUs: Long,
    val frameRate: Int = 30,
    val requireVideo: Boolean = true,
    val requireAudio: Boolean = false,
    val durationToleranceUs: Long = ExportExpectations.toleranceForFps(frameRate),
) {
    init {
        require(frameRate in 1..120) { "frameRate must be between 1 and 120" }
        require(expectedDurationUs >= 0L) { "expectedDurationUs must be non-negative" }
        require(durationToleranceUs >= 0L) { "durationToleranceUs must be non-negative" }
        require(requireVideo || requireAudio) { "At least one output stream must be required" }
    }

    companion object {
        /** Three frame durations, bounded to avoid an unbounded tolerance at low FPS. */
        fun toleranceForFps(fps: Int): Long =
            (3_000_000L / fps.coerceIn(1, 120)).coerceIn(41_666L, 500_000L)

        /** Ten-frame hard acceptance limit for codec/muxer duration drift. */
        fun hardLimitForFps(frameToleranceUs: Long): Long =
            (frameToleranceUs.coerceIn(0L, 300_000L) * 10L / 3L)
                .coerceIn(333_333L, 1_000_000L)
    }
}
