package app.clipforge.core.model.command

import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Splitting and trimming a keyframed clip keeps the animation curve the original had. */
class SplitKeyframeParityTest {

    private val properties =
        listOf(
            Keyframe.KeyframeProperty.OPACITY,
            Keyframe.KeyframeProperty.SCALE,
            Keyframe.KeyframeProperty.POSITION_X,
            Keyframe.KeyframeProperty.ROTATION,
        )

    private fun clip(kfs: List<Keyframe>, start: Long = 0L) =
        VideoClip("c1", "v1", "src", 0L, 10_000_000L, start, keyframes = kfs)

    private fun project(clip: VideoClip) =
        EditorProject(
            metadata = ProjectMetadata("p", "p", 0L, 0L),
            timeline = Timeline(videoTracks = listOf(VideoTrack("v1", clips = listOf(clip)))),
        )

    private fun value(kfs: List<Keyframe>?, property: Keyframe.KeyframeProperty, t: Long): Double? {
        if (kfs.isNullOrEmpty() || kfs.none { it.property == property }) return null
        return KeyframeEvaluator.evaluate(kfs, property, t, 0.0)
    }

    /**
     * Exact parity holds for linear segments. An EASED segment that the cut splits in two is
     * re-eased over its shorter remainder (the boundary keyframe keeps the cut VALUE, not the
     * original easing's phase) — a known, accepted approximation asserted separately below.
     */
    @Test
    fun `both halves reproduce the original curve after a split`() {
        for (seed in 1L..40L) {
            val rnd = Random(seed)
            val kfs =
                (0 until rnd.nextInt(2, 14)).map {
                    Keyframe(
                        properties.random(rnd),
                        rnd.nextLong(0L, 10_000_000L),
                        rnd.nextDouble(-1.0, 1.0),
                        Keyframe.Interpolation.LINEAR,
                    )
                }
            val splitAt = (1L..9_999_999L).random(rnd)
            val original = clip(kfs, start = rnd.nextLong(0L, 5_000_000L))
            val after =
                SplitClipCommand("c1", original.timelineStartUs + splitAt, IdGenerator.counting())
                    .execute(project(original))
            val clips = after.timeline.videoTracks[0].clips
            assertEquals(2, clips.size)
            val (left, right) = clips
            for (property in properties) for (i in 0..40) {
                val local = splitAt * 2 * i / 40 // across the whole original clip
                val timeline = original.timelineStartUs + local
                val expected = value(original.keyframes, property, local)
                val half = if (timeline < right.timelineStartUs) left else right
                val actual = value(half.keyframes, property, timeline - half.timelineStartUs)
                if (expected == null) {
                    assertTrue("$seed $property $local: $actual should be absent", actual == null)
                } else {
                    assertEquals("$seed $property $local", expected, actual!!, 1e-9)
                }
            }
        }
    }

    @Test
    fun `trimming the start re-bases the curve to the cut value`() {
        // Opacity ramps 0 -> 1 over 0..10 s; trimming the first 4 s starts the clip at 0.4.
        val kfs =
            listOf(
                Keyframe(Keyframe.KeyframeProperty.OPACITY, 0L, 0.0),
                Keyframe(Keyframe.KeyframeProperty.OPACITY, 10_000_000L, 1.0),
            )
        val trimmed =
            TrimClipCommand("c1", 4_000_000L, 10_000_000L, IdGenerator.counting())
                .execute(project(clip(kfs)))
        val t = trimmed.timeline.videoTracks[0].clips.single()
        assertEquals(4_000_000L, t.sourceInUs)
        assertEquals(0.4, value(t.keyframes, Keyframe.KeyframeProperty.OPACITY, 0L)!!, 1e-9)
        assertEquals(0.7, value(t.keyframes, Keyframe.KeyframeProperty.OPACITY, 3_000_000L)!!, 1e-9)
    }

    @Test
    fun `an eased segment keeps its cut value and its keyframe values on both halves`() {
        for (seed in 1L..40L) {
            val rnd = Random(seed)
            val kfs =
                (0 until rnd.nextInt(2, 14)).map {
                    Keyframe(
                        properties.random(rnd),
                        rnd.nextLong(0L, 10_000_000L),
                        rnd.nextDouble(-1.0, 1.0),
                        Keyframe.Interpolation.entries.random(rnd),
                    )
                }
            val splitAt = (1L..9_999_999L).random(rnd)
            val original = clip(kfs, start = rnd.nextLong(0L, 5_000_000L))
            val after =
                SplitClipCommand("c1", original.timelineStartUs + splitAt, IdGenerator.counting())
                    .execute(project(original))
            val (left, right) = after.timeline.videoTracks[0].clips
            for (property in properties) {
                val cut = value(original.keyframes, property, splitAt)
                if (cut != null) {
                    // The right half STARTS at the curve's value on the cut instant; the left half
                    // ENDS on it (its last keyframe is the boundary).
                    assertEquals(
                        "$seed $property cut",
                        cut,
                        value(right.keyframes, property, 0L)!!,
                        1e-9,
                    )
                    assertEquals(
                        "$seed $property cut",
                        cut,
                        value(left.keyframes, property, splitAt)!!,
                        1e-9,
                    )
                }
                // Every original keyframe that falls inside a half is kept with its value.
                for (k in kfs.filter { it.property == property }) {
                    val half = if (k.timeUs <= splitAt) left else right
                    assertEquals(
                        "$seed $property ${k.timeUs}",
                        k.value,
                        value(
                            half.keyframes,
                            property,
                            k.timeUs - (splitAt.takeIf { half === right } ?: 0L),
                        )!!,
                        1e-9,
                    )
                }
            }
        }
    }
}
