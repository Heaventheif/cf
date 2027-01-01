package app.clipforge.core.model.export

import app.clipforge.core.model.media.AudioSampleRate
import app.clipforge.core.model.timeline.Fps

/** What the user picked on the Export screen. */
data class ExportSettings(
    val shortSidePx: Int = DEFAULT_SHORT_SIDE,
    val fps: Int = 30,
    val quality: Quality = DEFAULT_QUALITY,
    val codec: VideoCodec = VideoCodec.H264,
    /** Audio-only export: the mixdown written as a standalone WAV file. */
    val audioOnly: Boolean = false,
    /** AUTO = derive fps from the project (see [AutoFPS]); MANUAL = use [fps]. */
    val fpsMode: FpsMode = FpsMode.AUTO,
    /** Resolved AUTO fps, rational (set when fpsMode == AUTO and the project is known). */
    val resolvedAutoFps: Fps? = null,
    /** Explicit output width (custom size); null = derive from shortSidePx. */
    val customWidth: Int? = null,
    /** Explicit output height (custom size); null = derive from shortSidePx. */
    val customHeight: Int? = null,
) {
    enum class FpsMode { AUTO, MANUAL }

    /** The rational FPS actually used for the encode grid (Auto resolution or manual). */
    val effectiveFps: Fps
        get() = if (fpsMode == FpsMode.AUTO) (resolvedAutoFps ?: Fps.of(fps)) else Fps.of(fps)

    /** Nominal integer FPS for rate-control hints and estimates (29.97 → 30). */
    val effectiveNominalFps: Int
        get() = effectiveFps.nominal
    enum class Quality(val label: String, val bitsPerPixel: Double) {
        LOW("Low", 0.04),
        MEDIUM("Medium", 0.07),
        HIGH("High", 0.10),
        MAXIMUM("Maximum", 0.16),
    }

    /** Video codec choice. */
    enum class VideoCodec(val label: String, val mimeType: String, val fileExtension: String = "mp4") {
        H264("H.264", "video/avc"),
        H265("H.265", "video/hevc"),
        ;

        /**
         * The Media3 Transformer mime string for this codec (the Transformer builder now
         * consumes the USER'S choice instead of a hardcoded AVC).
         */
        val media3Mime: String get() = mimeType
    }

    /**
     * Output (width, height) for a canvas of [canvasWidth] x [canvasHeight], both even. A custom
     * size wins over the short-side derivation.
     */
    fun outputSize(canvasWidth: Int, canvasHeight: Int): Pair<Int, Int> {
        val cw = customWidth
        val ch = customHeight
        if (cw != null && ch != null) {
            if (cw > 0 && ch > 0) return even(cw.toDouble()) to even(ch.toDouble())
        }
        val ratio = if (canvasHeight > 0) canvasWidth.toDouble() / canvasHeight else 16.0 / 9.0
        val w: Double
        val h: Double
        if (ratio >= 1.0) {
            h = shortSidePx.toDouble()
            w = h * ratio
        } else {
            w = shortSidePx.toDouble()
            h = w / ratio
        }
        return even(w) to even(h)
    }

    /**
     * Validates the output size against real encoder bounds.
     *
     * [maxSupported] semantics: an orientation-agnostic LONG-SIDE bound (the largest of the
     * encoder's max width/height) — a portrait `1080×1920` and landscape `1920×1080` output are
     * equally valid against a `1920×1080`-capped encoder. Comparing each side against
     * `minOf(maxW, maxH)` (the old scalar gate) rejected 720p/1080p landscape exports outright.
     *
     * [encoderLimits] (preferred when known): the codec's OWN per-MIME bounds, validated with
     * [VideoEncoderLimits.supportsSize] — an actual width/height check in BOTH orientations.
     * Unlike the long-side bound, it rejects SQUARE outputs that fit the long side but blow
     * the short side: `1920×1920` is refused by a `1920×1080`-capped encoder, while
     * `1920×1080` and `1080×1920` both pass.
     */
    fun sizeProblem(
        canvasWidth: Int,
        canvasHeight: Int,
        maxSupported: Int?,
        minSupported: Int? = null,
        encoderLimits: app.clipforge.core.model.probe.VideoEncoderLimits? = null,
    ): String? {
        val (w, h) = outputSize(canvasWidth, canvasHeight)
        if (w < 16 || h < 16) return "Output ${w}×$h is below the 16-pixel codec minimum."
        if (w % 2 != 0 || h % 2 != 0) return "Output ${w}×$h is not even (encoders require even dimensions)."
        if (encoderLimits != null && !encoderLimits.supportsSize(w, h)) {
            return "Output ${w}×$h exceeds this device's encoder limit (${encoderLimits.describe})."
        }
        if (maxSupported != null && encoderLimits == null && maxOf(w, h) > maxSupported) {
            return "Output ${w}×$h exceeds this device's encoder limit ($maxSupported px)."
        }
        if (minSupported != null && minOf(w, h) < minSupported) {
            return "Output ${w}×$h is below this encoder's minimum ($minSupported px)."
        }
        return null
    }

    /**
     * The SAME gates as [sizeProblem], applied to an ALREADY-COMPUTED output size (the
     * codec-aligned dimensions after [EncoderConfigPolicy.alignToCodec], which may exceed the
     * canvas-derived size pre-flight validated — e.g. a 1920×1080-capped encoder whose
     * alignment bumps 1080 → 1088). Callers that only have the raw output size (the GL
     * export service re-checking post-alignment) use this instead of re-deriving from the
     * canvas. Returns the user-visible refusal reason, or null when the size is legal.
     */
    fun sizeProblemForOutputSize(
        width: Int,
        height: Int,
        encoderLimits: app.clipforge.core.model.probe.VideoEncoderLimits? = null,
    ): String? {
        if (width < 16 || height < 16) {
            return "Output ${width}×$height is below the 16-pixel codec minimum."
        }
        if (width % 2 != 0 || height % 2 != 0) {
            return "Output ${width}×$height is not even (encoders require even dimensions)."
        }
        if (encoderLimits != null && !encoderLimits.supportsSize(width, height)) {
            return if (encoderLimits.belowMinimum(width, height)) {
                "Output ${width}×${height} is below this encoder's minimum " +
                    "(${encoderLimits.describeMinimum}). Choose a higher resolution."
            } else {
                "Output ${width}×${height} exceeds this device's encoder limit (${encoderLimits.describe})."
            }
        }
        return null
    }

    /** Target video bitrate in bits per second for the given output size. */
    fun videoBitrate(width: Int, height: Int): Int {
        // EncoderConfigPolicy owns the clamp: MIN 400 kbps (LOW presets on small frames computed ~300
        // kbps which encoders clamp or reject), MAX 80 Mbps.
        return EncoderConfigPolicy.safeBitrate(
            quality.bitsPerPixel, width, height, effectiveNominalFps,
        )
    }

    /**
     * Honest size estimate (spec §7 "expected file size"): video bitrate × duration + AAC audio
     * (128 kbps), computed by [EncoderConfigPolicy. estimatedSizeBytes] — ((video_bitrate +
     * audio_bitrate) × duration_s) / 8.
     */
    fun estimatedSizeBytes(canvasWidth: Int, canvasHeight: Int, durationUs: Long): Long {
        val seconds = durationUs.coerceAtLeast(0L) / 1_000_000.0
        return if (audioOnly) {
            (seconds * AudioSampleRate.HZ * 2 * 2).toLong()   // 16-bit stereo WAV
        } else {
            val (w, h) = outputSize(canvasWidth, canvasHeight)
            EncoderConfigPolicy.estimatedSizeBytes(
                videoBitrate(w, h), durationUs, includeAudio = true,
            )
        }
    }

    private fun even(v: Double): Int {
        val n = Math.round(v).toInt().coerceAtLeast(2)
        return if (n % 2 == 0) n else n + 1
    }

    companion object {
        /** Single source of truth for export defaults (screen, settings and service). */
        const val DEFAULT_SHORT_SIDE = 720
        private const val CUSTOM_MIN = 16
        private const val CUSTOM_MAX = 8192
        val DEFAULT_QUALITY = Quality.MEDIUM

        /** Resolutions the Export screen may offer (device-gated in the UI). */
        val SUPPORTED_SHORT_SIDES = listOf(480, 720, 1080, 1440, 2160)

        /**
         * Parses the Export screen labels ("720p", "Auto", "30", "High", "H.265", "WAV",
         * "custom:640x360"); unknown values fall back to defaults.
         */
        fun parse(
            resolution: String?,
            fps: String?,
            quality: String?,
            codec: String? = null,
            audioFormat: String? = null,
            customWidth: Int? = null,
            customHeight: Int? = null,
        ): ExportSettings {
            val custom = parseCustomSize(resolution)
            val short = (custom?.first ?: resolution?.trim()?.removeSuffix("p")?.toIntOrNull())
                ?.takeIf { it in 60..4320 } ?: DEFAULT_SHORT_SIDE
            val isAuto = fps?.trim()?.equals("Auto", ignoreCase = true) ?: true
            val rate = if (isAuto) 30
            else fps?.trim()?.toIntOrNull()?.takeIf { it in 1..120 } ?: 30
            val q = Quality.entries.firstOrNull { it.label.equals(quality?.trim(), ignoreCase = true) }
                ?: DEFAULT_QUALITY
            val c = VideoCodec.entries.firstOrNull { it.label.equals(codec?.trim(), ignoreCase = true) }
                ?: VideoCodec.H264
            val audioOnly = audioFormat?.trim()?.equals("WAV", ignoreCase = true) ?: false
            return ExportSettings(
                shortSidePx = short,
                fps = rate,
                quality = q,
                codec = c,
                audioOnly = audioOnly,
                fpsMode = if (isAuto) FpsMode.AUTO else FpsMode.MANUAL,
                // Intent extras get the SAME bounds as the "custom:WxH" label (a stray extra
                // must not bypass the 16..8192 gate the label path enforces).
                customWidth = customWidth?.takeIf { it in CUSTOM_MIN..CUSTOM_MAX } ?: custom?.second,
                customHeight = customHeight?.takeIf { it in CUSTOM_MIN..CUSTOM_MAX } ?: custom?.third,
            )
        }

        /** "custom:640x360" → (shortSide, w, h); null when not a custom label. */
        internal fun parseCustomSize(resolution: String?): Triple<Int, Int, Int>? {
            val r = resolution?.trim() ?: return null
            if (!r.startsWith("custom:", ignoreCase = true)) return null
            // Drop by length: the prefix test above is case-insensitive, removePrefix is not.
        val parts = r.drop("custom:".length).lowercase().split("x")
            if (parts.size != 2) return null
            val w = parts[0].trim().toIntOrNull() ?: return null
            val h = parts[1].trim().toIntOrNull() ?: return null
            if (w !in CUSTOM_MIN..CUSTOM_MAX || h !in CUSTOM_MIN..CUSTOM_MAX) return null
            return Triple(minOf(w, h), w, h)
        }
    }
}
