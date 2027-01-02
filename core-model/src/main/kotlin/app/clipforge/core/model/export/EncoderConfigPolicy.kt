package app.clipforge.core.model.export

import kotlin.math.roundToLong

/**
 * EncoderConfigPolicy: the hardware-codec alignment + bitrate-safety rules, pure Kotlin
 * (unit-tested).
 */
object EncoderConfigPolicy {

    const val MIN_VIDEO_BITRATE = 400_000
    const val MAX_VIDEO_BITRATE = 80_000_000
    const val AUDIO_BITRATE = 128_000
    const val MAX_DIMENSION = 8192

    /**
     * The AVC profile/level to REQUEST from the encoder: High profile encodes
     * the same picture measurably better than Baseline at the same bitrate (CABAC + 8x8
     * transform); HEVC's Main profile is its only sensible phone profile. The decision is PURE:
     * given the set of profiles the chosen encoder ADVERTISES (from MediaCodecList capabilities),
     * pick the best this code supports, fall back to the encoder default (null = do not set) when
     * nothing matches. Profile/level are always set TOGETHER (an advertised profile carries its
     * levels).
     *
     * @param avc true for video/avc, false for video/hevc
     * @param advertisedProfiles the encoder's declared [android.media.MediaCodecInfo.CodecProfileLevel]
     *   profiles; the caller maps them to this code's plain [ProfileChoice] tokens.
     */
    fun selectProfile(avc: Boolean, advertisedProfiles: List<ProfileChoice>): ProfileChoice? {
        if (advertisedProfiles.isEmpty()) return null
        if (avc) {
            // Preference order: High > High10 is NOT requested on phones (8-bit only) > Main >
            // Baseline — the first the encoder advertises wins.
            val preference = listOf(
                ProfileChoice.AVC_HIGH,
                ProfileChoice.AVC_MAIN,
                ProfileChoice.AVC_BASELINE,
            )
            return preference.firstOrNull { it in advertisedProfiles }
        }
        return when (ProfileChoice.HEVC_MAIN) {
            in advertisedProfiles -> ProfileChoice.HEVC_MAIN
            else -> null
        }
    }

    /** Encoder profile tokens this policy knows how to request (mapped to API constants by the caller). */
    enum class ProfileChoice { AVC_BASELINE, AVC_MAIN, AVC_HIGH, HEVC_MAIN }

    /**
     * The LOWEST advertised level that supports [width]x[height] at [fps] — requesting a level
     * above what the stream needs inflates the decoder assumption for no benefit; requesting one
     * below it makes encoders clamp or fail. Pure: the caller supplies the encoder's advertised
     * (level, max MB/s @level, max macroblocks-per-frame) rows from MediaCodecList; rows are in
     * ascending level order.
     *
     * AVC level math (ITU-T H.264 Table A-1, the MBPS/Margin columns are the standard's):
     * - max frame MBs = (w+15)/16 * (h+15)/16
     * - max MB/s = frameMBs * fps
     *
     * @return the winning level token, or null when no advertised level fits (caller leaves the
     *   format untouched — the encoder's own default applies).
     */
    fun selectLevel(
        width: Int,
        height: Int,
        fps: Int,
        advertisedLevels: List<LevelRow>,
    ): LevelRow? {
        if (advertisedLevels.isEmpty()) return null
        val frameMBs = ((width + 15) / 16).toLong() * ((height + 15) / 16)
        val mbPerSecond = frameMBs * fps.coerceAtLeast(1)
        return advertisedLevels.firstOrNull { row ->
            frameMBs <= row.maxFrameMBs && mbPerSecond <= row.maxMBsPerSecond
        }
    }

    /** One advertised (encoder) level: its capability ceilings, pure data. */
    data class LevelRow(val level: Int, val maxFrameMBs: Long, val maxMBsPerSecond: Long)

    /**
     * THE ONE authoritative H.264 level table (ITU-T H.264 Table A-1, MaxMBPS and
     * MaxFS columns) — [CodecCapabilityInspector]s in :media read from HERE; per-module
     * copies previously disagreed with each other AND with the spec (4K60 was classified
     * Level 5.1 when it needs 5.2). Values below are the standard's exact ceilings:
     *
     *  Level | MaxFS (frame MBs) | MaxMBPS (MB/s)
     *  1/1b  |        99        |     1_485
     *  1.2   |       396        |     2_970
     *  1.3   |       396        |     6_912
     *  2.0   |       396        |    14_976
     *  2.1   |       792        |    18_720
     *  2.2   |     1_620        |    31_104
     *  3.0   |     1_620        |    40_500
     *  3.1   |     3_600        |   108_000
     *  3.2   |     5_120        |   216_000
     *  4.0   |     8_192        |   245_760
     *  4.1   |     8_192        |   245_760
     *  4.2   |     8_704        |   522_240
     *  5.0   |    22_080        |   589_824
     *  5.1   |    36_864        |   983_040
     *  5.2   |    36_864        | 2_073_600
     */
    val AVC_LEVEL_ROWS: List<LevelRow> = listOf(
        LevelRow(LEVEL_1_TOKEN, 99, 1_485),
        LevelRow(LEVEL_1_B_TOKEN, 99, 1_485),
        LevelRow(LEVEL_1_2_TOKEN, 396, 2_970),
        LevelRow(LEVEL_1_3_TOKEN, 396, 6_912),
        LevelRow(LEVEL_2_0_TOKEN, 396, 14_976),
        LevelRow(LEVEL_2_1_TOKEN, 792, 18_720),
        LevelRow(LEVEL_2_2_TOKEN, 1_620, 31_104),
        LevelRow(LEVEL_3_0_TOKEN, 1_620, 40_500),
        LevelRow(LEVEL_3_1_TOKEN, 3_600, 108_000),
        LevelRow(LEVEL_3_2_TOKEN, 5_120, 216_000),
        LevelRow(LEVEL_4_0_TOKEN, 8_192, 245_760),
        LevelRow(LEVEL_4_1_TOKEN, 8_192, 245_760),
        LevelRow(LEVEL_4_2_TOKEN, 8_704, 522_240),
        LevelRow(LEVEL_5_0_TOKEN, 22_080, 589_824),
        LevelRow(LEVEL_5_1_TOKEN, 36_864, 983_040),
        LevelRow(LEVEL_5_2_TOKEN, 36_864, 2_073_600),
    )

    /** AVC level tokens (H.264 level_idc mappings; the caller maps to MediaCodecInfo constants). */
    const val LEVEL_1_TOKEN = 0x0000
    const val LEVEL_1_B_TOKEN = 0x0001
    const val LEVEL_1_2_TOKEN = 0x0002
    const val LEVEL_1_3_TOKEN = 0x0003
    const val LEVEL_2_0_TOKEN = 0x0010
    const val LEVEL_2_1_TOKEN = 0x0010 + 0x10
    const val LEVEL_2_2_TOKEN = 0x0010 + 0x20
    const val LEVEL_3_0_TOKEN = 0x0100
    const val LEVEL_3_1_TOKEN = 0x0100 + 0x10
    const val LEVEL_3_2_TOKEN = 0x0100 + 0x20
    const val LEVEL_4_0_TOKEN = 0x0200
    const val LEVEL_4_1_TOKEN = 0x0200 + 0x10
    const val LEVEL_4_2_TOKEN = 0x0200 + 0x20
    const val LEVEL_5_0_TOKEN = 0x0300
    const val LEVEL_5_1_TOKEN = 0x0300 + 0x10
    const val LEVEL_5_2_TOKEN = 0x0300 + 0x20

    /**
     * Dimensions rounded UP to the codec's OWN alignment requirement, each dimension capped
     * at [MAX_DIMENSION] and floored at [align]. A dimension already divisible by
     * [widthAlignment]/[heightAlignment] passes through UNCHANGED — 1920×1080 on a
     * 2-aligned encoder (the norm on modern ARM64 codecs) stays 1920×1080; only a genuinely
     * misaligned edge (e.g. 367 px on a 2-aligned codec) is nudged up to the next legal
     * multiple. Alignment comes from MediaCodecInfo.VideoCapabilities.width/heightAlignment
     * on the caller's side, so this policy stays pure Kotlin.
     */
    fun alignToCodec(
        width: Int,
        height: Int,
        widthAlignment: Int,
        heightAlignment: Int,
    ): Pair<Int, Int> {
        val wa = if (widthAlignment >= 1) widthAlignment else 1
        val ha = if (heightAlignment >= 1) heightAlignment else 1
        return alignDimension(width, wa) to alignDimension(height, ha)
    }

    private fun alignDimension(dim: Int, alignment: Int): Int {
        val d = dim.coerceIn(1, MAX_DIMENSION)
        // Round UP to the next multiple of `alignment` (0 is not a valid dimension).
        val aligned = ((d + alignment - 1) / alignment) * alignment
        return aligned.coerceAtLeast(alignment).coerceAtMost(MAX_DIMENSION)
    }

    private fun alignDimensionDown(dim: Int, alignment: Int): Int {
        val d = dim.coerceIn(1, MAX_DIMENSION)
        return ((d / alignment) * alignment).coerceAtLeast(alignment)
    }

    /**
     * The codec-aligned output size that ALSO fits the encoder's [limits] (BUG-11). Alignment is
     * a hard requirement of the codec and so are the size bounds, and rounding UP can push a
     * legal size over the encoder's ceiling (1080 → 1088 on a 16-aligned encoder capped at
     * 1080, which the export then refused). The round-up pair — the historical behavior — is
     * kept when the encoder accepts it; otherwise the misaligned dimension(s) are rounded DOWN
     * instead (1080 → 1072, a 1920×1072 export instead of a refusal). When nothing aligned
     * fits, the round-up pair is returned and the caller's size gate reports it. Null limits keep
     * the round-up pair.
     */
    fun alignWithinLimits(
        width: Int,
        height: Int,
        widthAlignment: Int,
        heightAlignment: Int,
        limits: app.clipforge.core.model.probe.VideoEncoderLimits?,
    ): Pair<Int, Int> {
        val up = alignToCodec(width, height, widthAlignment, heightAlignment)
        if (limits == null || limits.supportsSize(up.first, up.second)) return up
        val wa = if (widthAlignment >= 1) widthAlignment else 1
        val ha = if (heightAlignment >= 1) heightAlignment else 1
        val downW = alignDimensionDown(width, wa)
        val downH = alignDimensionDown(height, ha)
        return listOf(downW to downH, up.first to downH, downW to up.second)
            .firstOrNull { limits.supportsSize(it.first, it.second) } ?: up
    }

    /**
     * Safe bitrate for the requested frame: the preset's bits-per-pixel estimate CLAMPED to
     * [MIN_VIDEO_BITRATE, MAX_VIDEO_BITRATE] — a LOW quality 240p export computes ~300 kbps which
     * the encoder clamps anyway or rejects; 400 kbps is the practical floor.
     */
    fun safeBitrate(bitsPerPixel: Double, width: Int, height: Int, fps: Int): Int {
        val w = width.coerceAtLeast(16)
        val h = height.coerceAtLeast(16)
        val raw = w.toLong() * h * fps.coerceAtLeast(1) * bitsPerPixel
        return raw.toLong().coerceIn(MIN_VIDEO_BITRATE.toLong(), MAX_VIDEO_BITRATE.toLong()).toInt()
    }

    /**
     * Honest pre-export size estimate in bytes: ((videoBitrate + audioBitrate) * durationSec) / 8,
     * with audio counted only when the export will mux an audio track.
     */
    fun estimatedSizeBytes(videoBitrate: Int, durationUs: Long, includeAudio: Boolean): Long {
        val seconds = durationUs.coerceAtLeast(0L) / 1_000_000.0
        val totalBps = videoBitrate + if (includeAudio) AUDIO_BITRATE else 0
        return ((totalBps * seconds) / 8.0).roundToLong()
    }
}
