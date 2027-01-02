package app.clipforge.media.audio

import app.clipforge.core.model.project.Keyframe
import app.clipforge.media.export.AudioMixdown
import app.clipforge.media.preview.core.AudioSourceSpec
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * PARITY: the PREVIEW gain seam ([AudioSourceSpec.gainAt], what
 * [app.clipforge.media.preview.core.AudioBlockMixer] evaluates per source) and the EXPORT gain
 * seam ([AudioMixdown.gainAt], what [AudioMixdown.resampleSpan] evaluates per output frame)
 * must produce the SAME number at the SAME clip-local time — both now delegate to the ONE
 * shared curve ([VolumeGainCurve]), so this is exact equality, not a tolerance band.
 */
class VolumeGainParityTest {

    private val durationUs = 10_000_000L
    private val volume = 0.9
    private val fadeInUs = 1_500_000L
    private val fadeOutUs = 2_500_000L

    /** A curve exercising ramps, eased segments and held values. */
    private val keyframes = listOf(
        Keyframe(Keyframe.KeyframeProperty.VOLUME, 1_000_000L, 0.6, Keyframe.Interpolation.LINEAR),
        Keyframe(Keyframe.KeyframeProperty.VOLUME, 5_000_000L, 0.2, Keyframe.Interpolation.EASE_IN_OUT),
        Keyframe(Keyframe.KeyframeProperty.VOLUME, 8_000_000L, 0.9, Keyframe.Interpolation.LINEAR),
    )

    private val previewSpec = AudioSourceSpec(
        id = "x", startUs = 0, durationUs = durationUs, sourceInUs = 0,
        speed = 1.0, volume = volume, fadeInUs = fadeInUs, fadeOutUs = fadeOutUs,
        volumeKeyframes = keyframes,
    )

    private val exportContribution = AudioMixdown.Contribution(
        uri = "x", sourceInUs = 0, sourceOutUs = 10_000_000L, startUs = 0,
        durationUs = durationUs, speed = 1.0, volume = volume,
        fadeInUs = fadeInUs, fadeOutUs = fadeOutUs, volumeKeyframes = keyframes,
    )

    /** 20 timestamps across the whole clip (fade regions + all keyframe segments). */
    private val timestamps: List<Double> = (0 until 20).map { it * 500_000.0 }

    @Test
    fun previewAndExportGain_areIdenticalAtTwentyTimestamps() {
        assertEquals(20, timestamps.size)
        timestamps.forEach { t ->
            val preview = previewSpec.gainAt(t)                       // AudioMixCore seam
            val export = AudioMixdown.gainAt(t, exportContribution)   // AudioMixdown seam
            assertEquals("preview vs export at ${t}us", preview, export, 0f)
            assertEquals("shared curve vs preview at ${t}us",
                VolumeGainCurve.gainAt(t, durationUs, volume, fadeInUs, fadeOutUs, keyframes).toFloat(),
                preview, 0f)
        }
    }

    @Test
    fun previewAndExportGain_areIdenticalWithoutKeyframes_legacyCase() {
        val spec = previewSpec.copy(volumeKeyframes = null)
        val contribution = exportContribution.copy(volumeKeyframes = null)
        timestamps.forEach { t ->
            assertEquals(
                "legacy preview vs export at ${t}us",
                spec.gainAt(t),
                AudioMixdown.gainAt(t, contribution),
                0f,
            )
        }
    }

    @Test
    fun legacyFormula_isReproducedByBothSeams() {
        timestamps.forEach { t ->
            val fadeIn = if (fadeInUs > 0) minOf(1.0, t / fadeInUs) else 1.0
            val fadeOut = if (fadeOutUs > 0) minOf(1.0, (durationUs - t) / fadeOutUs) else 1.0
            val expected = (volume * maxOf(0.0, fadeIn) * maxOf(0.0, fadeOut)).toFloat()
            assertEquals(expected, previewSpec.copy(volumeKeyframes = null).gainAt(t), 0f)
            assertEquals(expected, AudioMixdown.gainAt(t, exportContribution.copy(volumeKeyframes = null)), 0f)
        }
    }
}
