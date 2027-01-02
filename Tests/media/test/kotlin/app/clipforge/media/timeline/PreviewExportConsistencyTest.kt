package app.clipforge.media.timeline

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.media.rendering.RenderScene
import app.clipforge.media.export.ExportFrameGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.timeline.TimelineRenderPlan

/** tests: PREVIEW == EXPORT. */
class PreviewExportConsistencyTest {

    /** clip-1 [0,5s] … GAP 2s … clip-2 [7s,10s] on the same track. */
    private fun projectWithGap(): EditorProject {
        val base = TestProjects.sampleProject()
        val first = base.timeline.videoTracks[0].clips[0].copy(sourceOutUs = 5_000_000L)
        val second = VideoClip(
            id = "clip-2", trackId = "track-1", sourceRef = "src-1",
            sourceInUs = 1_000_000L, sourceOutUs = 4_000_000L, timelineStartUs = 7_000_000L,
        )
        return base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(first, second))),
            ),
        )
    }

    /** clip-1 [0,10s] on track 0 + PiP [2s,7s] on track 1 (overlapping). */
    private fun pipProject(): EditorProject {
        val base = TestProjects.sampleProject()
        val pip = VideoClip(
            id = "clip-pip", trackId = "track-2", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 2_000_000L,
        )
        return base.copy(
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks +
                    VideoTrack(id = "track-2", clips = listOf(pip)),
            ),
        )
    }

    @Test
    fun `plan duration includes the gap - preview and export agree`() {
        val plan = TimelineRenderPlan.fromProject(projectWithGap())
        // 7s start of clip-2 + (4s - 1s) trimmed source at 1.0 speed = 10s.
        assertEquals(10_000_000L, plan.durationUs)
        // The GAP is real: nothing is active at 6s and the plan says so.
        assertTrue(plan.inGap(6_000_000L))
        assertTrue(plan.candidatesAt(6_000_000L).isEmpty())
        assertEquals(1, plan.candidatesAt(8_000_000L).size)
    }

    @Test
    fun `export frame grid covers the plan duration exactly - gaps preserved`() {
        val plan = TimelineRenderPlan.fromProject(projectWithGap())
        val fps = 30
        val total = ExportFrameGrid.totalFrames(plan.durationUs, fps)
        // 10s at 30fps = 300 frames; rounding must not add or drop a frame.
        assertEquals(300, total)
        // First frame samples t=0, last frame samples t < duration (the last
        // instant is exclusive — half-open interval semantics).
        assertEquals(0L, ExportFrameGrid.frameTimeUs(0.toLong(), fps, plan.durationUs))
        assertTrue(ExportFrameGrid.frameTimeUs((total - 1).toLong(), fps, plan.durationUs) < plan.durationUs)
        // No frame beyond the end, whatever the rounding.
        for (f in 0 until total) {
            assertTrue(ExportFrameGrid.frameTimeUs(f.toLong(), fps, plan.durationUs) <= plan.durationUs)
        }
    }

    @Test
    fun `long export frame count follows configured rational fps`() {
        val oneHourUs = 3_600_000_000L
        val expectedFrames = mapOf(24 to 86_400, 30 to 108_000, 60 to 216_000)

        for ((fps, expected) in expectedFrames) {
            val total = ExportFrameGrid.totalFrames(oneHourUs, fps)
            assertEquals("$fps fps frame count", expected.toLong(), total)
            // Rounding semantics: frame instants are round(n·1e6/fps).
            assertEquals("$fps fps frame timestamp", ((total - 1L) * 1_000_000L + fps / 2) / fps, ExportFrameGrid.frameTimeUs((total - 1).toLong(), fps, oneHourUs))
            assertTrue("$fps fps final frame stays inside the half-open duration", ExportFrameGrid.frameTimeUs((total - 1).toLong(), fps, oneHourUs) < oneHourUs)
        }
    }

    @Test
    fun `fractional frame periods do not accumulate integer division drift`() {
        val fps = 60
        val durationUs = 3_600_000_000L
        val frame = 215_999

        assertEquals(3_599_983_333L, ExportFrameGrid.frameTimeUs(frame.toLong(), fps, durationUs))
        assertEquals(216_000, ExportFrameGrid.totalFrames(durationUs, fps))
    }

    @Test
    fun `export frames inside the gap render the same black frame the preview shows`() {
        val project = projectWithGap()
        val plan = TimelineRenderPlan.fromProject(project)
        val fps = 30
        val total = ExportFrameGrid.totalFrames(plan.durationUs, fps)
        var gapFrames = 0
        for (f in 0 until total) {
            val t = ExportFrameGrid.frameTimeUs(f.toLong(), fps, plan.durationUs)
            // What the EXPORT composites at t (RenderScene) == what the
            // PREVIEW composites at t: both empty inside the gap.
            assertEquals(plan.candidatesAt(t).map { it.clipId }, RenderScene.buildAt(project, t).map { it.clipId })
            if (plan.inGap(t)) gapFrames++
        }
        // The 2s gap is ~60 of the 300 frames (±1 for grid phase).
        assertTrue("gapFrames=$gapFrames", gapFrames in 59..61)
    }

    @Test
    fun `timeline to source mapping matches trim and speed for both engines`() {
        val project = projectWithGap()
        val plan = TimelineRenderPlan.fromProject(project)
        val second = plan.segments.first { it.clipId == "clip-2" }
        assertEquals(7_000_000L, second.startUs)
        // t inside clip-2 maps to its trimmed source window, offset by sourceIn.
        assertEquals(1_000_000L, second.sourceUsAt(7_000_000L))
        assertEquals(2_500_000L, second.sourceUsAt(8_500_000L))
        // Never beyond the clip's source out-point.
        assertEquals(3_999_999L, second.sourceUsAt(9_999_999L))
        // Before the clip starts: clamped to the source in-point.
        assertEquals(1_000_000L, second.sourceUsAt(0L))
    }

    @Test
    fun `speed maps timeline instants onto the source at the playback rate`() {
        val base = TestProjects.sampleProject()
        val clip = base.timeline.videoTracks[0].clips[0].copy(speed = 2.0)
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
            ),
        )
        val plan = TimelineRenderPlan.fromProject(project)
        val seg = plan.segments.single()
        // 2× speed: 1s of timeline consumes 2s of source.
        assertEquals(2_000_000L, seg.sourceUsAt(1_000_000L))
        assertEquals(8_000_000L, seg.sourceUsAt(4_000_000L))
        // The segment END shrinks to sourceWindow/speed (5s at 2×).
        assertEquals(5_000_000L, seg.endUs)
    }

    @Test
    fun `pip overlap exposes both layers in plan AND scene - no layer dropped`() {
        val project = pipProject()
        val plan = TimelineRenderPlan.fromProject(project)
        // During [2s,7s) BOTH clips are active for the exporter AND for the
        // preview scene (interval intersection, not time buckets).
        for (t in listOf(2_000_000L, 3_500_000L, 6_999_999L)) {
            assertEquals("at $t", 2, plan.candidatesAt(t).size)
            assertEquals("at $t", 2, RenderScene.buildAt(project, t).size)
        }
        // Outside the PiP window only the base clip is active.
        for (t in listOf(0L, 7_000_000L, 9_500_000L)) {
            assertEquals("at $t", 1, plan.candidatesAt(t).size)
        }
        // Sub-second overlaps are caught too (true interval intersection).
        val tiny = pipProject().let {
            val pip = it.timeline.videoTracks[1].clips[0].copy(
                timelineStartUs = 9_000_000L, sourceOutUs = 200_000L,
            )
            it.copy(
                timeline = it.timeline.copy(
                    videoTracks = listOf(
                        it.timeline.videoTracks[0],
                        VideoTrack(id = "track-2", clips = listOf(pip)),
                    ),
                ),
            )
        }
        assertEquals(2, TimelineRenderPlan.fromProject(tiny).candidatesAt(9_100_000L).size)
    }

    @Test
    fun `scene z-order puts the pip above the base track`() {
        val project = pipProject()
        val layers = RenderScene.buildAt(project, 3_000_000L)
        assertEquals(listOf(0, 10), layers.map { it.z })
        assertEquals("clip-1", layers.first().clipId)
        assertEquals("clip-pip", layers.last().clipId)
    }

    @Test
    fun `hidden tracks are excluded from both plan and scene`() {
        val project = pipProject().let {
            it.copy(
                timeline = it.timeline.copy(
                    videoTracks = listOf(
                        it.timeline.videoTracks[0],
                        it.timeline.videoTracks[1].copy(hidden = true),
                    ),
                ),
            )
        }
        val plan = TimelineRenderPlan.fromProject(project)
        for (t in listOf(0L, 3_000_000L, 8_000_000L)) {
            assertEquals("at $t", 1, plan.candidatesAt(t).size)
            assertEquals("at $t", 1, RenderScene.buildAt(project, t).size)
        }
    }

    // --- Parity expansions: keyframes + transitions + multi-layer combos ---

    @Test
    fun `keyframed transform samples identically for preview and export at every instant`() {
        // A scale keyframe pair on the base clip: the sampled transform the preview shows at t
        // must equal the one the exporter composes at t (same evaluator, same clip-local time).
        val project = TestProjects.sampleProject().let { base ->
            val clip = base.timeline.videoTracks[0].clips[0].copy(
                keyframes = listOf(
                    app.clipforge.core.model.project.Keyframe(
                        app.clipforge.core.model.project.Keyframe.KeyframeProperty.SCALE,
                        0L, 1.0,
                    ),
                    app.clipforge.core.model.project.Keyframe(
                        app.clipforge.core.model.project.Keyframe.KeyframeProperty.SCALE,
                        5_000_000L, 2.0,
                    ),
                ),
            )
            base.copy(
                timeline = base.timeline.copy(
                    videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
                ),
            )
        }
        // Both engines (RenderScene.buildAt is THE shared path) sample at the SAME clip-local t.
        for (t in listOf(0L, 1_250_000L, 2_500_000L, 4_999_999L)) {
            val scene = RenderScene.buildAt(project, t)
            assertEquals("layer count at $t", 1, scene.size)
            val sampled = scene.single().transform
            val expectedScale = 1.0 + (t / 5_000_000.0) * 1.0
            assertEquals("scale at $t", expectedScale, sampled.scale, 1e-9)
        }
    }

    @Test
    fun `keyframed opacity over a PiP pair composes both layers with the same alpha`() {
        // Base clip + PiP, PiP carries an opacity ramp: the scene exposes BOTH layers with the
        // SAME sampled opacity the exporter would apply — one interpretation, one evaluator.
        val project = pipProject().let { p ->
            val pip = p.timeline.videoTracks[1].clips[0].copy(
                keyframes = listOf(
                    app.clipforge.core.model.project.Keyframe(
                        app.clipforge.core.model.project.Keyframe.KeyframeProperty.OPACITY,
                        0L, 1.0,
                    ),
                    app.clipforge.core.model.project.Keyframe(
                        app.clipforge.core.model.project.Keyframe.KeyframeProperty.OPACITY,
                        5_000_000L, 0.0,
                    ),
                ),
            )
            p.copy(
                timeline = p.timeline.copy(
                    videoTracks = listOf(
                        p.timeline.videoTracks[0],
                        VideoTrack(id = "track-2", clips = listOf(pip)),
                    ),
                ),
            )
        }
        for (t in listOf(2_000_000L, 4_500_000L, 6_999_999L)) {
            val layers = RenderScene.buildAt(project, t)
            assertEquals("both layers at $t", 2, layers.size)
            val pipLayer = layers.last()
            val local = t - 2_000_000L
            val expectedOpacity = 1.0 - local / 5_000_000.0
            assertEquals("pip opacity at $t", expectedOpacity, pipLayer.transform.opacity, 1e-9)
        }
    }

    @Test
    fun `clip index change does not alter scene content - buildAt is index-equal`() {
        // Clip-index optimization: a MANY-clip project renders the exact same
        // scene as before — the index is an internal lookup detail, not a semantic change.
        val manyClips = (1..40).map { i ->
            VideoClip(
                id = "clip-$i", trackId = "track-1", sourceRef = "src-1",
                sourceInUs = 0L, sourceOutUs = 1_000_000L, timelineStartUs = (i - 1) * 1_000_000L,
            )
        }
        val project = TestProjects.sampleProject().let { base ->
            base.copy(
                timeline = base.timeline.copy(
                    videoTracks = listOf(VideoTrack(id = "track-1", clips = manyClips)),
                ),
            )
        }
        // With one-second non-overlapping clips, exactly ONE layer is active at any instant.
        for (t in listOf(0L, 999_999L, 1_000_000L, 39_999_999L)) {
            val layers = RenderScene.buildAt(project, t)
            assertEquals("single layer at $t", 1, layers.size)
            val expectedIndex = t / 1_000_000L + 1   // clip-1 covers [0s,1s), clip-2 [1s,2s)…
            assertEquals(
                "expected clip at $t",
                "clip-$expectedIndex",
                layers[0].clipId,
            )
        }
    }

    @Test
    fun `transition state resolves through the same scene for both engines`() {
        // A fade-out on the base clip's outgoing edge: RenderScene.transitionState is computed by
        // the SHARED buildAt — preview and export consume the identical value.
        val project = TestProjects.sampleProject().let { base ->
            val tr = app.clipforge.core.model.project.TransitionInstance(
                id = "tr-1", typeId = "transition.fade", durationUs = 1_000_000L,
            )
            val clip = base.timeline.videoTracks[0].clips[0].copy(transitionOutId = tr.id)
            base.copy(
                transitions = listOf(tr),
                timeline = base.timeline.copy(
                    videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
                ),
            )
        }
        // Late in the clip the fade drives visibility toward 0 — one shared formula.
        val late = RenderScene.buildAt(project, 9_500_000L).single().transition
        assertEquals("fade transition present", true, late != null)
        assertTrue("visibility within (0,1]", late!!.visibility in 0.0..1.0)
        assertTrue("fade is in progress at 9.5s", late.visibility < 1.0)
        // Before the fade window: full visibility.
        val early = RenderScene.buildAt(project, 1_000_000L).single().transition
        assertTrue("no transition active at 1s", early == null || early.visibility >= 1.0)
    }
}
