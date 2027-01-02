package app.clipforge.media.audio

import app.clipforge.core.model.project.Keyframe
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class VolumeGainCurveTest {

    private fun kf(timeUs: Long, value: Double, interpolation: Keyframe.Interpolation = Keyframe.Interpolation.LINEAR) =
        Keyframe(Keyframe.KeyframeProperty.VOLUME, timeUs, value, interpolation)

    /** The pre-3.7a formula, verbatim — the curve must reproduce it bit-for-bit. */
    private fun legacy(rel: Double, dur: Long, volume: Double, fi: Long, fo: Long): Double {
        val fadeIn = if (fi > 0) min(1.0, rel / fi) else 1.0
        val fadeOut = if (fo > 0) min(1.0, (dur - rel) / fo) else 1.0
        return volume.coerceAtLeast(0.0) * max(0.0, fadeIn) * max(0.0, fadeOut)
    }

    @Test
    fun withoutKeyframes_matchesTheLegacyFormulaExactly() {
        val cases = listOf(
            Triple(3_500_000.0, 0.8, Pair(2_000_000L, 3_000_000L)),
            Triple(0.0, 0.8, Pair(2_000_000L, 3_000_000L)),
            Triple(9_999_999.0, 1.5, Pair(2_000_000L, 3_000_000L)),
            Triple(1_000_000.0, 0.0, Pair(0L, 0L)),
        )
        for ((rel, vol, fades) in cases) {
            assertEquals(
                legacy(rel, 10_000_000L, vol, fades.first, fades.second),
                VolumeGainCurve.gainAt(rel, 10_000_000L, vol, fades.first, fades.second, null),
                0.0,
            )
            // null and empty are the same "no envelope" state.
            assertEquals(
                VolumeGainCurve.gainAt(rel, 10_000_000L, vol, fades.first, fades.second, null),
                VolumeGainCurve.gainAt(rel, 10_000_000L, vol, fades.first, fades.second, emptyList()),
                0.0,
            )
        }
    }

    @Test
    fun keyframes_areAMultiplierOverStaticVolume() {
        // Envelope 1.0 → 0.25 across 1s..4s.
        val kfs = listOf(kf(1_000_000, 1.0), kf(4_000_000, 0.25))
        // Before the first keyframe the envelope clamps to its value (1.0):
        assertEquals(0.8, VolumeGainCurve.gainAt(500_000.0, 10_000_000L, 0.8, 0L, 0L, kfs), 0.0)
        // Between them the shared evaluator interpolates: at 2.5s → 0.625.
        assertEquals(0.8 * 0.625, VolumeGainCurve.gainAt(2_500_000.0, 10_000_000L, 0.8, 0L, 0L, kfs), 1e-12)
        // A 1.5× static boost multiplies the envelope (0.25 envelope × 1.5):
        assertEquals(0.375, VolumeGainCurve.gainAt(5_000_000.0, 10_000_000L, 1.5, 0L, 0L, kfs), 1e-12)
    }

    @Test
    fun keyframes_clampOutsideTheirRangeToFirstLastValues() {
        val kfs = listOf(kf(1_000_000, 0.5), kf(4_000_000, 0.25))
        assertEquals(0.8 * 0.5, VolumeGainCurve.gainAt(500_000.0, 10_000_000L, 0.8, 0L, 0L, kfs), 1e-12)
        assertEquals(0.8 * 0.25, VolumeGainCurve.gainAt(9_000_000.0, 10_000_000L, 0.8, 0L, 0L, kfs), 1e-12)
    }

    @Test
    fun keyframes_composeWithFades_multiplicatively() {
        // fadeIn 2s, envelope 1→0.5 across 0..4s.
        val kfs = listOf(kf(0, 1.0), kf(4_000_000, 0.5))
        // 1s: fadeIn = 0.5, envelope = 1 − 0.5×(1/4) = 0.875.
        assertEquals(0.8 * 0.5 * 0.875, VolumeGainCurve.gainAt(1_000_000.0, 10_000_000L, 0.8, 2_000_000L, 0L, kfs), 1e-12)
        // 9s (inside fadeOut 2s): fadeOut = 0.5, envelope clamped to last = 0.5.
        assertEquals(0.8 * 0.5 * 0.5, VolumeGainCurve.gainAt(9_000_000.0, 10_000_000L, 0.8, 0L, 2_000_000L, kfs), 1e-12)
    }

    @Test
    fun keyframeValues_areClampedToZeroOne_theEnvelopeOnlyAttenuates() {
        assertEquals(0.8, VolumeGainCurve.gainAt(2_000_000.0, 10_000_000L, 0.8, 0L, 0L, listOf(kf(2_000_000, 2.0))), 0.0)
        assertEquals(0.0, VolumeGainCurve.gainAt(2_000_000.0, 10_000_000L, 0.8, 0L, 0L, listOf(kf(2_000_000, -0.5))), 0.0)
    }

    @Test
    fun nonVolumeKeyframes_areIgnoredByTheEnvelope() {
        val transformKfs = listOf(
            Keyframe(Keyframe.KeyframeProperty.OPACITY, 1_000_000, 0.1),
            Keyframe(Keyframe.KeyframeProperty.SCALE, 2_000_000, 3.0),
        )
        assertEquals(0.8, VolumeGainCurve.gainAt(2_000_000.0, 10_000_000L, 0.8, 0L, 0L, transformKfs), 0.0)
    }
}
