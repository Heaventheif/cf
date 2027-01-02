package app.clipforge.core.model.audio

import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.core.model.project.Keyframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Auto-duck envelope invariants: finite output for any parameters, ramps that never cross. */
class AutoDuckRobustnessTest {

    private fun valueAt(kfs: List<Keyframe>, t: Long) =
        KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.VOLUME, t, 1.0)

    @Test
    fun `non-finite or boosting dip parameters produce no ducking`() {
        assertEquals(1.0, AutoDuck.dipMultiplier(Double.NaN), 0.0)
        assertEquals(1.0, AutoDuck.dipMultiplier(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.0, AutoDuck.dipMultiplier(Double.NEGATIVE_INFINITY), 0.0)
        assertEquals(1.0, AutoDuck.dipMultiplier(6.0), 0.0)
        val voice = listOf(AutoDuck.VoiceSpan(1_000_000L, 2_000_000L))
        assertTrue(
            AutoDuck.volumeKeyframes(0L, 5_000_000L, voice, AutoDuck.Params(dipDb = Double.NaN))
                .isEmpty()
        )
        assertTrue(
            AutoDuck.volumeKeyframes(
                    0L,
                    5_000_000L,
                    voice,
                    AutoDuck.Params(dipDb = Double.POSITIVE_INFINITY),
                )
                .isEmpty()
        )
    }

    @Test
    fun `every generated keyframe value is finite and within the unit range`() {
        val voices =
            listOf(
                AutoDuck.VoiceSpan(-3_000_000L, 400_000L), // starts before the music
                AutoDuck.VoiceSpan(2_000_000L, 2_000_001L), // one microsecond
                AutoDuck.VoiceSpan(2_000_001L, 2_500_000L), // adjacent: merges with the previous
                AutoDuck.VoiceSpan(9_000_000L, 12_000_000L), // ends after the music
            )
        for (attack in listOf(0L, 100L, 5_000_000L)) for (release in listOf(0L, 100L, 5_000_000L)) {
            val kfs =
                AutoDuck.volumeKeyframes(
                    1_000_000L,
                    8_000_000L,
                    voices,
                    AutoDuck.Params(attackUs = attack, releaseUs = release, dipDb = -18.0),
                )
            assertTrue(kfs.isNotEmpty())
            assertTrue(kfs.all { it.timeUs in 0L..8_000_000L })
            assertTrue(kfs.all { it.value.isFinite() && it.value in 0.0..1.0 })
            // Times are strictly increasing (a player sorts by time; equal times are ambiguous).
            assertEquals(kfs.size, kfs.map { it.timeUs }.distinct().size)
            assertEquals(kfs.map { it.timeUs }.sorted(), kfs.map { it.timeUs })
            // Between keyframes the piecewise-linear envelope stays inside the keyframe range.
            for (i in 0 until kfs.lastIndex) {
                val mid = (kfs[i].timeUs + kfs[i + 1].timeUs) / 2
                val v = valueAt(kfs, mid)
                assertTrue("$v at $mid", v.isFinite() && v in 0.0..1.0)
            }
        }
    }

    @Test
    fun `ramps are capped at half the window so they never cross`() {
        val voice = listOf(AutoDuck.VoiceSpan(2_000_000L, 2_400_000L)) // 400 µs window
        val kfs =
            AutoDuck.volumeKeyframes(
                0L,
                5_000_000L,
                voice,
                AutoDuck.Params(attackUs = 1_000_000L, releaseUs = 1_000_000L),
            )
        // The deepest sample is the dip itself, reached at the middle of the window.
        val deepest = kfs.minOf { it.value }
        assertEquals(AutoDuck.dipMultiplier(-12.0), deepest, 1e-9)
        assertTrue(kfs.any { it.timeUs == 2_200_000L })
    }

    @Test
    fun `zero-length music or no voice yields no keyframes`() {
        assertTrue(AutoDuck.volumeKeyframes(0L, 0L, listOf(AutoDuck.VoiceSpan(0L, 1L))).isEmpty())
        assertTrue(AutoDuck.volumeKeyframes(0L, 5_000_000L, emptyList()).isEmpty())
        // Reversed / empty spans are ignored.
        assertTrue(
            AutoDuck.volumeKeyframes(
                    0L,
                    5_000_000L,
                    listOf(AutoDuck.VoiceSpan(3L, 1L), AutoDuck.VoiceSpan(2L, 2L)),
                )
                .isEmpty()
        )
    }
}
