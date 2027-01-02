package app.clipforge.core.model.animation

import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ClipForge 3.2 "PiP animation": [ClipKeyframes] is the one place that knows which clip types carry
 * transform keyframes. Written during the 3.2 roadmap; execution is deferred to the verification
 * phase.
 */
class ClipKeyframesTest {

    private val scaleKeys = listOf(Keyframe(Keyframe.KeyframeProperty.SCALE, 1_000_000L, 2.0))

    private val video = TestProjects.sampleProject().timeline.videoTracks[0].clips[0]

    private val pip = OverlayClip(id = "pip", trackId = "ov", sourceRef = "logo")

    private val text = TextClip(id = "t", trackId = "tt", text = "hi")

    @Test
    fun `video clips and PiP images carry keyframes, other clips do not`() {
        assertTrue(ClipKeyframes.supports(video))
        assertTrue(ClipKeyframes.supports(pip))
        assertFalse(ClipKeyframes.supports(text))
        assertFalse(ClipKeyframes.supports(null))

        assertEquals(scaleKeys, ClipKeyframes.of(video.copy(keyframes = scaleKeys)))
        assertEquals(scaleKeys, ClipKeyframes.of(pip.copy(keyframes = scaleKeys)))
        assertNull(ClipKeyframes.raw(pip))
        assertNull(ClipKeyframes.raw(text))
        assertTrue(ClipKeyframes.of(text).isEmpty())
        assertTrue(ClipKeyframes.of(null).isEmpty())
    }

    @Test
    fun `with returns the same clip type carrying the new list`() {
        assertEquals(scaleKeys, (ClipKeyframes.with(video, scaleKeys) as VideoClip).keyframes)
        assertEquals(scaleKeys, (ClipKeyframes.with(pip, scaleKeys) as OverlayClip).keyframes)
        assertNull((ClipKeyframes.with(video, null) as VideoClip).keyframes)
        assertSame(text, ClipKeyframes.with(text, scaleKeys))
    }

    @Test
    fun `of hands out the stored list itself so the evaluator cache keeps hitting`() {
        assertSame(scaleKeys, ClipKeyframes.of(pip.copy(keyframes = scaleKeys)))
    }

    @Test
    fun `animatesTransform is true for motion keyframes only`() {
        assertTrue(ClipKeyframes.animatesTransform(pip.copy(keyframes = scaleKeys)))
        assertFalse(ClipKeyframes.animatesTransform(pip))
        assertFalse(ClipKeyframes.animatesTransform(null))
        val volumeOnly = listOf(Keyframe(Keyframe.KeyframeProperty.VOLUME, 0L, 1.0))
        assertFalse(ClipKeyframes.animatesTransform(pip.copy(keyframes = volumeOnly)))
    }
}
