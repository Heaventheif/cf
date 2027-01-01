package app.clipforge.media.export

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import app.clipforge.core.model.probe.VideoEncoderLimits
import app.clipforge.core.model.export.EncoderConfigPolicy

/**
 * Reads the video encoders' advertised capabilities: size alignment and limits (for the output
 * size) and profile/level (to stamp on the encoder format). It only reads what a component
 * advertises; the codec itself is still created by type, so the device's own component choice
 * does the actual encode. Every query is best-effort: an unusual codec list never breaks an
 * export — the fallback values apply.
 */
class CodecCapabilityInspector(
    private val codecInfos: () -> List<MediaCodecInfo> = {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.toList()
    },
) {
    /** The hardware encoder's alignment and size limits; alignment 16 and null limits when unknown. */
    data class EncoderConstraints(
        val widthAlignment: Int,
        val heightAlignment: Int,
        val limits: VideoEncoderLimits?,
    )

    private val fallback = EncoderConstraints(16, 16, null)

    /**
     * The hardware encoder's OWN alignment + size limits for [videoMime]: the first hardware
     * encoder advertising the mime, the same component [applyEncoderProfile] reads. Alignment 16
     * when the capabilities cannot be read (the legacy macroblock-safe value); limits null when
     * unknown, which keeps the size gate open.
     */
    fun encoderConstraintsFor(videoMime: String): EncoderConstraints = try {
        val component = hardwareEncoderFor(videoMime) ?: return fallback
        val video = component.getCapabilitiesForType(videoMime)?.videoCapabilities ?: return fallback
        // Width/height ranges: the upper bounds gate large outputs, the lower bounds let
        // pre-flight refuse outputs the encoder cannot take at all (BUG-13) by name. A bogus
        // codec advertising a minimum above its maximum gets no minimum (0 = not reported).
        val widths = video.supportedWidths
        val heights = video.supportedHeights
        EncoderConstraints(
            widthAlignment = video.widthAlignment,
            heightAlignment = video.heightAlignment,
            limits = VideoEncoderLimits(
                maxWidth = widths.upper,
                maxHeight = heights.upper,
                minWidth = widths.lower.takeIf { it in 1..widths.upper } ?: 0,
                minHeight = heights.lower.takeIf { it in 1..heights.upper } ?: 0,
            ),
        )
    } catch (_: Throwable) {
        fallback
    }

    /**
     * Stamps the CHOSEN profile/level onto [format]: AVC High > Main > Baseline (or HEVC Main)
     * and the smallest advertised AVC level that fits [width]x[height]@[fps]. When nothing
     * matches, the format stays untouched and the encoder's own defaults apply.
     */
    fun applyEncoderProfile(format: MediaFormat, videoMime: String, width: Int, height: Int, fps: Int) {
        try {
            val avc = videoMime == MediaFormat.MIMETYPE_VIDEO_AVC
            val caps = hardwareEncoderFor(videoMime)?.getCapabilitiesForType(videoMime) ?: return
            val advertised = caps.profileLevels
            if (advertised.isNullOrEmpty()) return

            val choices = advertised.mapNotNull { pl -> profileTokenOf(avc, pl.profile) }
            val profile = EncoderConfigPolicy.selectProfile(avc, choices) ?: return
            format.setInteger(MediaFormat.KEY_PROFILE, profileApiValue(avc, profile))

            // Level: the smallest advertised AVC level that fits the frame size and rate. HEVC
            // level selection uses the same H.264-style MB ceilings — the encoder advertises the
            // levels IT supports; the smallest advertised is always safe to request.
            if (avc) {
                val rows = advertised
                    .filter { pl -> profileTokenOf(true, pl.profile) == profile }
                    .mapNotNull { pl ->
                        avcLevelRowOf(pl.level)?.let { row ->
                            EncoderConfigPolicy.LevelRow(level = pl.level, maxFrameMBs = row.first, maxMBsPerSecond = row.second)
                        }
                    }
                    .distinctBy { it.level }
                    .sortedBy { it.level }
                EncoderConfigPolicy.selectLevel(width, height, fps, rows)?.let { level ->
                    format.setInteger(MediaFormat.KEY_LEVEL, level.level)
                }
            }
        } catch (_: Throwable) {
            // Capability probing is best-effort.
        }
    }

    /** First HARDWARE encoder advertising [videoMime] (isHardwareAccelerated — minSdk 36). */
    private fun hardwareEncoderFor(videoMime: String): MediaCodecInfo? =
        codecInfos()
            .filter { info -> info.isEncoder }
            // Hardware by the platform's own flag — the old name-prefix heuristic
            // (OMX.google / c2.android) misclassified OEM software codecs with unusual names.
            .filter { info -> info.isHardwareAccelerated }
            .firstOrNull { info -> info.supportedTypes.any { it.equals(videoMime, ignoreCase = true) } }

    /** Maps an AVC/HEVC API profile constant onto this policy's tokens (null = unsupported). */
    private fun profileTokenOf(avc: Boolean, apiProfile: Int): EncoderConfigPolicy.ProfileChoice? =
        if (avc) {
            when (apiProfile) {
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline -> EncoderConfigPolicy.ProfileChoice.AVC_BASELINE
                MediaCodecInfo.CodecProfileLevel.AVCProfileMain -> EncoderConfigPolicy.ProfileChoice.AVC_MAIN
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh -> EncoderConfigPolicy.ProfileChoice.AVC_HIGH
                else -> null
            }
        } else {
            when (apiProfile) {
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain -> EncoderConfigPolicy.ProfileChoice.HEVC_MAIN
                else -> null
            }
        }

    /** The API constant for a policy token (for KEY_PROFILE). */
    private fun profileApiValue(avc: Boolean, token: EncoderConfigPolicy.ProfileChoice): Int =
        if (avc) {
            when (token) {
                EncoderConfigPolicy.ProfileChoice.AVC_BASELINE -> MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
                EncoderConfigPolicy.ProfileChoice.AVC_MAIN -> MediaCodecInfo.CodecProfileLevel.AVCProfileMain
                else -> MediaCodecInfo.CodecProfileLevel.AVCProfileHigh
            }
        } else {
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
        }

    /**
     * AVC level token → its (maxFrameMBs, maxMBs/s) ceilings, from the ONE authoritative
     * [EncoderConfigPolicy.AVC_LEVEL_ROWS] table (H.264 Table A-1). The old per-module copy
     * disagreed with the spec (and with EncoderConfigPolicy) — 4K60 classified as 5.1.
     */
    private fun avcLevelRowOf(level: Int): Pair<Long, Long>? =
        EncoderConfigPolicy.AVC_LEVEL_ROWS
            .firstOrNull { row -> apiLevelMatches(row.level, level) }
            ?.let { row -> row.maxFrameMBs to row.maxMBsPerSecond }

    /** True when the policy token [token] denotes the same level as the API constant [apiLevel]. */
    private fun apiLevelMatches(token: Int, apiLevel: Int): Boolean = when (apiLevel) {
        MediaCodecInfo.CodecProfileLevel.AVCLevel1 -> token == EncoderConfigPolicy.LEVEL_1_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel1b -> token == EncoderConfigPolicy.LEVEL_1_B_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel12 -> token == EncoderConfigPolicy.LEVEL_1_2_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel13 -> token == EncoderConfigPolicy.LEVEL_1_3_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel2 -> token == EncoderConfigPolicy.LEVEL_2_0_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel21 -> token == EncoderConfigPolicy.LEVEL_2_1_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel22 -> token == EncoderConfigPolicy.LEVEL_2_2_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel3 -> token == EncoderConfigPolicy.LEVEL_3_0_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel31 -> token == EncoderConfigPolicy.LEVEL_3_1_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel32 -> token == EncoderConfigPolicy.LEVEL_3_2_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel4 -> token == EncoderConfigPolicy.LEVEL_4_0_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel41 -> token == EncoderConfigPolicy.LEVEL_4_1_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel42 -> token == EncoderConfigPolicy.LEVEL_4_2_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel5 -> token == EncoderConfigPolicy.LEVEL_5_0_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel51 -> token == EncoderConfigPolicy.LEVEL_5_1_TOKEN
        MediaCodecInfo.CodecProfileLevel.AVCLevel52 -> token == EncoderConfigPolicy.LEVEL_5_2_TOKEN
        else -> false
    }
}
