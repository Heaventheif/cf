package app.clipforge.core.model.probe

import kotlinx.serialization.Serializable

/**
 * Result of probing a media file. Pure data — produced by MediaProber, consumed by the media
 * library, export planner and UI.
 */
@Serializable
data class ProbeResult(
    val uri: String,
    val durationUs: Long,
    val width: Int,
    val height: Int,
    val fps: Double,
    val videoMimeType: String?,
    val audioMimeType: String?,
    val rotationDegrees: Int,
    val bitrate: Long,
    val hasAudio: Boolean,
    val fileBytes: Long,
    /** Decoder capabilities discovered on this device for the track's mime type. */
    val decoderHardwareAccelerated: Boolean? = null,
    /** Non-null when the file cannot be handled; must be user-presentable. */
    val unsupportedReason: String? = null,
) {
    val isSupported: Boolean get() = unsupportedReason == null
}

/**
 * Per-MIME hardware encoder size bounds (from VideoCapabilities supported width/height ranges).
 * The minimums are optional (0 = not reported / no lower bound): they matter for very small
 * outputs — an encoder advertising a 128-pixel minimum refuses a 120-pixel frame at configure
 * time (BUG-13), which pre-flight can now say in words instead of failing mid-encode.
 */
data class VideoEncoderLimits(
    val maxWidth: Int,
    val maxHeight: Int,
    val minWidth: Int = 0,
    val minHeight: Int = 0,
) {
    /**
     * Orientation-agnostic size acceptance: `(w <= maxWidth && h <= maxHeight)` OR the rotated
     * pair — encoders generally accept either orientation of a supported size — AND both sides
     * at or above the reported minimums (when any). Comparing `maxOf(w, h)` against
     * `minOf(maxWidth, maxHeight)` (the old scalar gate) wrongly rejected e.g. 1920×1080 output
     * on a 1920×1080-capped encoder.
     */
    fun supportsSize(w: Int, h: Int): Boolean =
        withinMaximum(w, h) && withinMinimum(w, h)

    private fun withinMaximum(w: Int, h: Int): Boolean =
        (w in 1..maxWidth && h in 1..maxHeight) || (w in 1..maxHeight && h in 1..maxWidth)

    private fun withinMinimum(w: Int, h: Int): Boolean {
        if (minWidth <= 0 && minHeight <= 0) return true
        val minSide = minOf(minWidth, minHeight).coerceAtLeast(1)
        val maxSide = maxOf(minWidth, minHeight).coerceAtLeast(1)
        return (w >= minSide && h >= maxSide) || (w >= maxSide && h >= minSide)
    }

    /** True when [w]×[h] fits the maximums but is below a reported minimum. */
    fun belowMinimum(w: Int, h: Int): Boolean = withinMaximum(w, h) && !withinMinimum(w, h)

    /** User-presentable maximum for messages ("1920×1080"). */
    val describe: String get() = "${maxWidth}×${maxHeight}"

    /** User-presentable minimum for messages ("128×128"), or null when none is reported. */
    val describeMinimum: String?
        get() = if (minWidth <= 0 && minHeight <= 0) null else "${minOf(minWidth, minHeight)}×${maxOf(minWidth, minHeight)}"
}

/** Capability snapshot of the device (from MediaCodecList), used by the export pre-flight. */
data class DeviceCapabilities(
    val hardwareDecoderMimeTypes: Set<String>,
    val hardwareEncoderMimeTypes: Set<String>,
    val maxHardwareEncodeWidth: Int,
    val maxHardwareEncodeHeight: Int,
    /**
     * Software-decodable mime types (c2.android.* decoder families) — every mainstream codec the
     * platform ships a software decoder for. Kept SEPARATE from [hardwareDecoderMimeTypes]: the
     * import gate unions both (playback stays viable without hardware), while
     * [decoderHardwareAccelerated] reports only the hardware set.
     */
    val softwareDecoderMimeTypes: Set<String> = DEFAULT_SOFTWARE_DECODERS,
    /** Software encoder mime types (c2.android.avc.encoder etc.) — the slow-but-works fallback. */
    val softwareEncoderMimeTypes: Set<String> = emptySet(),
    /**
     * Hardware encoder size bounds PER video MIME type — a VP9/HEVC encoder's ceiling must never
     * loosen the gate applied to an H.264 export. Empty on snapshots built by old call sites;
     * the scalar [maxHardwareEncodeWidth]/[maxHardwareEncodeHeight] pair remains the aggregate
     * (largest over all hardware encoders) for backwards compatibility.
     */
    val perMimeEncoderLimits: Map<String, VideoEncoderLimits> = emptyMap(),
) {
    /**
     * The size bounds that gate a [mime] export: the per-MIME entry when the device reported one,
     * otherwise the aggregate scalar pair. Both orientations are accepted (see
     * [VideoEncoderLimits.supportsSize]).
     */
    fun encoderLimitsFor(mime: String): VideoEncoderLimits? =
        perMimeEncoderLimits[mime]
            ?: if (mime in hardwareEncoderMimeTypes) {
                VideoEncoderLimits(maxHardwareEncodeWidth, maxHardwareEncodeHeight)
            } else {
                null
            }

    /** True when the hardware encoder for [mime] accepts [w]×[h] (either orientation). */
    fun canHardwareEncodeSize(mime: String, w: Int, h: Int): Boolean =
        encoderLimitsFor(mime)?.supportsSize(w, h) ?: false

    fun canHardwareDecode(mime: String): Boolean = mime in hardwareDecoderMimeTypes
    fun canHardwareEncode(mime: String): Boolean = mime in hardwareEncoderMimeTypes
    fun hasSoftwareEncoder(mime: String): Boolean = mime in softwareEncoderMimeTypes

    /**
     * Import-side gate: hardware OR software decode both count — playback viability never depends
     * on the fast path existing. Encoder capabilities and encoder resolution caps are
     * deliberately NOT consulted here (they belong to the export pre-flight).
     */
    fun canDecode(mime: String): Boolean =
        canHardwareDecode(mime) || mime in softwareDecoderMimeTypes

    companion object {
        /**
         * The software decoder families the platform ships for every mainstream codec (from the
         * mandatory-codec list: c2.android.avc.decoder, .hevc.decoder, .vp9.decoder, …). A
         * device with NO decoder at all for such a mime is practically nonexistent; the fixed
         * list keeps the snapshot free of a second MediaCodecList scan.
         */
        val DEFAULT_SOFTWARE_DECODERS: Set<String> = setOf(
            "video/avc", "video/hevc", "video/x-vnd.on2.vp8", "video/x-vnd.on2.vp9", "video/av01",
            "video/mp4v-es", "video/3gpp", "video/divx",
            "audio/mp4a-latm", "audio/mpeg", "audio/vorbis", "audio/opus", "audio/flac",
            "audio/amr-wb", "audio/3gpp", "audio/raw", "audio/g711-alaw", "audio/g711-mlaw",
        )
    }
}
