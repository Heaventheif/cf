package app.clipforge.media.audio

import app.clipforge.core.model.project.Keyframe
import org.junit.Assert.assertEquals
import org.junit.Test

/** A NaN / infinite volume from a hand-edited project must not poison the mix. */
class VolumeGainCurveNonFiniteTest {

    @Test
    fun `non-finite volume is treated as unity`() {
        assertEquals(1.0, VolumeGainCurve.gainAt(0.0, 1_000L, Double.NaN, 0L, 0L, null), 0.0)
        assertEquals(
            1.0,
            VolumeGainCurve.gainAt(0.0, 1_000L, Double.POSITIVE_INFINITY, 0L, 0L, null),
            0.0,
        )
        assertEquals(
            1.0,
            VolumeGainCurve.gainAt(0.0, 1_000L, Double.NEGATIVE_INFINITY, 0L, 0L, null),
            0.0,
        )
    }

    @Test
    fun `non-finite keyframe values fall back to unity`() {
        val kfs =
            listOf(
                Keyframe(Keyframe.KeyframeProperty.VOLUME, 0L, Double.NaN),
                Keyframe(Keyframe.KeyframeProperty.VOLUME, 1_000L, 0.5),
            )
        assertEquals(1.0, VolumeGainCurve.keyframeMultiplier(kfs, 500.0), 0.0)
    }

    @Test
    fun `the gain is never non-finite`() {
        val kfs = listOf(Keyframe(Keyframe.KeyframeProperty.VOLUME, 0L, Double.NaN))
        val g = VolumeGainCurve.gainAt(0.0, 1_000L, 1.0, 0L, 0L, kfs)
        assertEquals(true, g.isFinite())
    }
}
