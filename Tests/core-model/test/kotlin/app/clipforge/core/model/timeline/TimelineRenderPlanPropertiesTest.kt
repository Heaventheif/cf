package app.clipforge.core.model.timeline

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TimelineRenderPlan over random timelines: ordering, bounds, source mapping and duration parity.
 */
class TimelineRenderPlanPropertiesTest {

    private val video = VideoSource("sv", "u://v", "v", 10_000_000L, 1920, 1080, 30.0)
    private val audio = AudioSource("sa", "u://a", "a", 10_000_000L)
    private val image = ImageSource("si", "u://i", "i", 10, 10)

    private fun randomProject(rnd: Random): EditorProject {
        fun videoTrack(id: String, clips: List<VideoClip>) =
            VideoTrack(id, clips = clips, hidden = rnd.nextInt(6) == 0)
        val tracks =
            (0 until rnd.nextInt(1, 4)).map { t ->
                videoTrack(
                    "v$t",
                    (0 until rnd.nextInt(0, 4)).map { c ->
                        val start = (0L..8_000_000L).random(rnd)
                        val inUs = (0L..4_000_000L).random(rnd)
                        val outUs = (inUs..10_000_000L).random(rnd)
                        VideoClip(
                            "v$t-$c",
                            "v$t",
                            if (rnd.nextInt(5) == 0) "si" else "sv",
                            inUs,
                            outUs,
                            start,
                            speed = listOf(0.25, 0.5, 1.0, 2.0, 4.0).random(rnd),
                            enabled = rnd.nextInt(8) != 0,
                        )
                    },
                )
            }
        val audios =
            (0 until rnd.nextInt(0, 3)).map { a ->
                AudioClip(
                    "a$a",
                    "a0",
                    "sa",
                    0L,
                    (1L..5_000_000L).random(rnd),
                    (0L..8_000_000L).random(rnd),
                    enabled = rnd.nextInt(8) != 0,
                )
            }
        val texts =
            (0 until rnd.nextInt(0, 3)).map { t ->
                TextClip(
                    "t$t",
                    "t0",
                    sourceOutUs = (1L..3_000_000L).random(rnd),
                    timelineStartUs = (0L..9_000_000L).random(rnd),
                    enabled = rnd.nextInt(8) != 0,
                )
            }
        val overlays =
            (0 until rnd.nextInt(0, 2)).map { o ->
                OverlayClip(
                    "o$o",
                    "o0",
                    "si",
                    sourceOutUs = (1L..3_000_000L).random(rnd),
                    timelineStartUs = (0L..9_000_000L).random(rnd),
                )
            }
        return EditorProject(
            metadata = ProjectMetadata("p", "p", 0L, 0L),
            mediaSources =
                app.clipforge.core.model.project.MediaSources(
                    videos = listOf(video),
                    audio = listOf(audio),
                    images = listOf(image),
                ),
            timeline =
                Timeline(
                    videoTracks = tracks,
                    audioTracks =
                        if (audios.isEmpty()) emptyList()
                        else listOf(AudioTrack("a0", clips = audios, hidden = rnd.nextInt(8) == 0)),
                    textTracks =
                        if (texts.isEmpty()) emptyList()
                        else listOf(TextTrack("t0", clips = texts)),
                    overlayTracks =
                        if (overlays.isEmpty()) emptyList()
                        else listOf(OverlayTrack("o0", clips = overlays)),
                ),
        )
    }

    @Test
    fun `plan invariants hold for random timelines`() {
        for (seed in 1L..200L) {
            val rnd = Random(seed)
            val project = randomProject(rnd)
            val plan = TimelineRenderPlan.fromProject(project)
            val where = "seed $seed"
            // Sorted by start, then track index, then id (the documented pick order).
            val sortedKey =
                plan.segments.sortedWith(
                    compareBy({ it.startUs }, { it.trackIndex }, { it.clipId })
                )
            assertEquals(where, sortedKey, plan.segments)
            for (s in plan.segments) {
                assertEquals(
                    where,
                    s.startUs + (s.sourceOutUs - s.sourceInUs) / s.speed,
                    s.endUs.toDouble(),
                    1.0,
                )
                assertTrue(where, s.endUs > s.startUs)
                // Source mapping: clamped to the window, monotone along the segment.
                var last = -1L
                for (i in 0..20) {
                    val t = s.startUs + (s.endUs - s.startUs) * i / 20
                    val src = s.sourceUsAt(t)
                    assertTrue(
                        "$where $src",
                        src in s.sourceInUs until s.sourceOutUs || src == s.sourceInUs,
                    )
                    assertTrue("$where not monotone at $t", src >= last)
                    last = src
                }
                assertEquals(where, s.sourceInUs, s.sourceUsAt(s.startUs - 1))
                assertEquals(where, s.sourceOutUs - 1, s.sourceUsAt(s.endUs + 1))
            }
            // Disabled clips and hidden tracks never reach the plan.
            val activeIds = plan.segments.map { it.clipId } + plan.stills.map { it.clipId }
            project.timeline.videoTracks
                .filter { it.hidden }
                .flatMap { it.clips }
                .forEach { assertFalse(where, it.id in activeIds) }
            project.timeline.videoTracks
                .flatMap { it.clips }
                .filter { !it.enabled }
                .forEach { assertFalse(where, it.id in activeIds) }
            // segmentAt / candidatesAt / inGap agree with each other at every millisecond.
            for (t in 0L..plan.durationUs step 1_000L) {
                val candidates = plan.candidatesAt(t)
                assertEquals(where, candidates.minByOrNull { it.startUs }, plan.segmentAt(t))
                assertEquals(where, candidates.isNotEmpty(), plan.segmentAt(t) != null)
                assertEquals(
                    where,
                    plan.segments.isNotEmpty() && plan.segmentAt(t) == null,
                    plan.inGap(t),
                )
            }
            assertEquals(where, null, plan.segmentAt(-1L))
            assertEquals(where, null, plan.segmentAt(plan.durationUs))
            // Duration parity with the model when nothing is missing.
            if (plan.missingSourceRefs.isEmpty()) {
                assertEquals(
                    "$where duration",
                    project.timeline.renderedDurationUs,
                    plan.durationUs,
                )
            }
        }
    }

    @Test
    fun `a missing video source is reported and never rendered`() {
        val clip = VideoClip("v", "v0", "gone", 0L, 1_000_000L, 0L)
        val plan =
            TimelineRenderPlan.fromProject(
                EditorProject(
                    metadata = ProjectMetadata("p", "p", 0L, 0L),
                    timeline =
                        Timeline(videoTracks = listOf(VideoTrack("v0", clips = listOf(clip)))),
                )
            )
        assertEquals(listOf("gone"), plan.missingSourceRefs)
        assertTrue(plan.segments.isEmpty())
        assertTrue(plan.stills.isEmpty())
    }
}
