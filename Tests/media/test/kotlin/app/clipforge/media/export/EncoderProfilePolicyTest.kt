package app.clipforge.media.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import app.clipforge.core.model.export.EncoderConfigPolicy

/**
 * The encoder profile/level selection policy (pure, JVM-testable — the device codec list
 * is injected as data, no Android types).
 */
class EncoderProfilePolicyTest {

    private val allAvc = listOf(
        EncoderConfigPolicy.ProfileChoice.AVC_BASELINE,
        EncoderConfigPolicy.ProfileChoice.AVC_MAIN,
        EncoderConfigPolicy.ProfileChoice.AVC_HIGH,
    )

    // --- selectProfile: AVC ---

    @Test
    fun `avc prefers High over Main over Baseline`() {
        assertEquals(
            EncoderConfigPolicy.ProfileChoice.AVC_HIGH,
            EncoderConfigPolicy.selectProfile(avc = true, advertisedProfiles = allAvc),
        )
        assertEquals(
            EncoderConfigPolicy.ProfileChoice.AVC_MAIN,
            EncoderConfigPolicy.selectProfile(
                avc = true,
                advertisedProfiles = listOf(
                    EncoderConfigPolicy.ProfileChoice.AVC_BASELINE,
                    EncoderConfigPolicy.ProfileChoice.AVC_MAIN,
                ),
            ),
        )
        assertEquals(
            EncoderConfigPolicy.ProfileChoice.AVC_BASELINE,
            EncoderConfigPolicy.selectProfile(
                avc = true,
                advertisedProfiles = listOf(EncoderConfigPolicy.ProfileChoice.AVC_BASELINE),
            ),
        )
    }

    @Test
    fun `avc with no known profile leaves the encoder default (null)`() {
        // e.g. an encoder advertising only High10/High422 — this policy must not guess.
        assertNull(EncoderConfigPolicy.selectProfile(avc = true, advertisedProfiles = emptyList()))
    }

    // --- selectProfile: HEVC ---

    @Test
    fun `hevc picks Main when advertised`() {
        assertEquals(
            EncoderConfigPolicy.ProfileChoice.HEVC_MAIN,
            EncoderConfigPolicy.selectProfile(
                avc = false,
                advertisedProfiles = listOf(EncoderConfigPolicy.ProfileChoice.HEVC_MAIN),
            ),
        )
    }

    @Test
    fun `hevc with only other profiles (Main10 etc) stays null`() {
        assertNull(EncoderConfigPolicy.selectProfile(avc = false, advertisedProfiles = emptyList()))
    }

    // --- selectLevel: the smallest advertised level that fits the frame size and rate ---

    private fun rows(vararg levels: Int): List<EncoderConfigPolicy.LevelRow> =
        EncoderConfigPolicy.AVC_LEVEL_ROWS.filter { it.level in levels }

    @Test
    fun `1080p30 fits level 4_0 - the smallest advertised that covers it`() {
        // 1080p30: 8160 frame MBs, 244800 MB/s → level 4.0 (8192 MBs, 245760 MB/s) exactly.
        val r = EncoderConfigPolicy.selectLevel(1920, 1080, 30, rows(0x0200, 0x0210, 0x0230))
        assertEquals(EncoderConfigPolicy.LEVEL_4_0_TOKEN, r!!.level)
    }

    @Test
    fun `720p30 fits level 3_1`() {
        // 720p30: 3600 frame MBs, 108000 MB/s → 3.1 exactly.
        val r = EncoderConfigPolicy.selectLevel(1280, 720, 30, rows(0x0100, 0x0110, 0x0130))
        assertEquals(EncoderConfigPolicy.LEVEL_3_1_TOKEN, r!!.level)
    }

    @Test
    fun `4k60 needs level 5_2`() {
        // 4K60: 32,400 frame MBs, 1_944_000 MB/s → 5.1 only carries 983,040 MB/s (spec
        // Table A-1); 5.2 (36,864 MBs, 2_073_600 MB/s) is required. The old table's inflated
        // 5.1 ceilings misclassified this as 5.1.
        val r = EncoderConfigPolicy.selectLevel(
            3840, 2160, 60,
            rows(0x0200, 0x0230, 0x0300, 0x0310, 0x0320),
        )
        assertEquals(EncoderConfigPolicy.LEVEL_5_2_TOKEN, r!!.level)
    }

    @Test
    fun `nothing advertised means null - encoder default applies`() {
        assertNull(EncoderConfigPolicy.selectLevel(1920, 1080, 30, emptyList()))
    }

    @Test
    fun `an undersized level row is skipped for the next one up`() {
        // Only 3.1 advertised (3600 MBs) for 1080p (8160 MBs): no row fits → null (do not clamp).
        assertNull(EncoderConfigPolicy.selectLevel(1920, 1080, 30, rows(0x0110)))
    }

    @Test
    fun `the level table itself is ascending and complete`() {
        val levels = EncoderConfigPolicy.AVC_LEVEL_ROWS.map { it.level }
        assertEquals("ascending", levels, levels.sorted())
        assertEquals("16 rows (1..5.2)", 16, EncoderConfigPolicy.AVC_LEVEL_ROWS.size)
        // Monotone ceilings: both limits never decrease as the level rises.
        EncoderConfigPolicy.AVC_LEVEL_ROWS.zipWithNext().forEach { (a, b) ->
            assert(a.maxFrameMBs <= b.maxFrameMBs)
            assert(a.maxMBsPerSecond <= b.maxMBsPerSecond)
        }
    }

    @Test
    fun `the table matches ITU-T H_264 Table A-1 exactly`() {
        // The exact spec ceilings (MaxFS / MaxMBPS) — one row per level this policy knows.
        val expected = mapOf(
            EncoderConfigPolicy.LEVEL_1_TOKEN to (99L to 1_485L),
            EncoderConfigPolicy.LEVEL_1_B_TOKEN to (99L to 1_485L),
            EncoderConfigPolicy.LEVEL_1_2_TOKEN to (396L to 2_970L),
            EncoderConfigPolicy.LEVEL_1_3_TOKEN to (396L to 6_912L),
            EncoderConfigPolicy.LEVEL_2_0_TOKEN to (396L to 14_976L),
            EncoderConfigPolicy.LEVEL_2_1_TOKEN to (792L to 18_720L),
            EncoderConfigPolicy.LEVEL_2_2_TOKEN to (1_620L to 31_104L),
            EncoderConfigPolicy.LEVEL_3_0_TOKEN to (1_620L to 40_500L),
            EncoderConfigPolicy.LEVEL_3_1_TOKEN to (3_600L to 108_000L),
            EncoderConfigPolicy.LEVEL_3_2_TOKEN to (5_120L to 216_000L),
            EncoderConfigPolicy.LEVEL_4_0_TOKEN to (8_192L to 245_760L),
            EncoderConfigPolicy.LEVEL_4_1_TOKEN to (8_192L to 245_760L),
            EncoderConfigPolicy.LEVEL_4_2_TOKEN to (8_704L to 522_240L),
            EncoderConfigPolicy.LEVEL_5_0_TOKEN to (22_080L to 589_824L),
            EncoderConfigPolicy.LEVEL_5_1_TOKEN to (36_864L to 983_040L),
            EncoderConfigPolicy.LEVEL_5_2_TOKEN to (36_864L to 2_073_600L),
        )
        assertEquals(expected.size, EncoderConfigPolicy.AVC_LEVEL_ROWS.size)
        EncoderConfigPolicy.AVC_LEVEL_ROWS.forEach { row ->
            val (fs, mbps) = expected[row.level] ?: error("unexpected level token ${row.level}")
            assertEquals("MaxFS level ${row.level}", fs, row.maxFrameMBs)
            assertEquals("MaxMBPS level ${row.level}", mbps, row.maxMBsPerSecond)
        }
    }
}
