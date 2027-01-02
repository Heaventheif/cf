package app.clipforge.core.model.export

/** Resolution presets & custom-size validation. */
object ResolutionPresets {

    /** One resolution preset: short-side label + example 16:9 dimensions. */
    data class Preset(val shortSide: Int, val exampleWidth: Int, val exampleHeight: Int) {
        val label: String get() = "${shortSide}p"
    }

    /** Presets offered FIRST on the Export screen (small → medium). */
    val SMALL_AND_MEDIUM: List<Preset> = listOf(
        Preset(120, 160, 120),
        Preset(200, 266, 200),
        Preset(240, 426, 240),
        Preset(360, 640, 360),
        Preset(480, 854, 480),
        Preset(540, 960, 540),
        Preset(576, 1024, 576),
        Preset(720, 1280, 720),
    )

    /** Larger presets (kept but secondary; device-gated by the UI). */
    val LARGE: List<Preset> = listOf(
        Preset(1080, 1920, 1080),
        Preset(1440, 2560, 1440),
        Preset(2160, 3840, 2160),
    )

    val ALL: List<Preset> = SMALL_AND_MEDIUM + LARGE

    fun byLabel(label: String): Preset? = ALL.firstOrNull { it.label == label }

    /**
     * Initial H.264 bitrate guidance (kbps) for a resolution, derived from the short side (content
     * complexity and codec move the right value, but these are sane editable starting points).
     */
    fun suggestedBitrateKbps(shortSide: Int): IntRange? = when {
        shortSide <= 120 -> 100..250
        shortSide <= 200 -> 200..400
        shortSide <= 240 -> 250..500
        shortSide <= 360 -> 400..800
        shortSide <= 480 -> 700..1200
        shortSide <= 540 -> 900..1600
        shortSide <= 576 -> 1000..1800
        shortSide <= 720 -> 1500..3000
        shortSide <= 1080 -> 3000..6000
        shortSide <= 1440 -> 6000..12000
        else -> 12000..40000
    }

    /** Common aspect ratios offered with the custom size entry. */
    data class AspectRatio(val label: String, val width: Int, val height: Int)

    val ASPECT_RATIOS: List<AspectRatio> = listOf(
        AspectRatio("1:1", 1, 1),
        AspectRatio("4:3", 4, 3),
        AspectRatio("16:9", 16, 9),
        AspectRatio("9:16", 9, 16),
        AspectRatio("3:4", 3, 4),
        AspectRatio("21:9", 21, 9),
    )
}
