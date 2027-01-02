package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrimClipCommandTest {

    @Test
    fun execute_updatesInAndOut_undoRestores() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = session.project.timeline.videoTracks[0].clips[0].id
        val original = session.project.timeline.videoTracks[0].clips[0]

        session.apply(TrimClipCommand(clipId, newSourceInUs = 1_000_000L, newSourceOutUs = 8_000_000L))
        val trimmed = session.project.timeline.videoTracks[0].clips[0]
        assertEquals(1_000_000L, trimmed.sourceInUs)
        assertEquals(8_000_000L, trimmed.sourceOutUs)
        // P2.8 standard-NLE trim: the in-point advance moves timelineStartUs along (right
        // edge anchored): start 1s + duration 7s = the SAME right edge the old 0s+8s gave.
        assertEquals(1_000_000L, trimmed.timelineStartUs)
        assertEquals(7_000_000L, trimmed.durationOnTimelineUs)
        assertEquals(8_000_000L, trimmed.timelineStartUs + trimmed.durationOnTimelineUs)
        // The timeline's rendered duration follows the placement (right edge), not start.
        assertEquals(8_000_000L, session.project.timeline.durationUs)

        session.undo()
        val restored = session.project.timeline.videoTracks[0].clips[0]
        assertEquals(original.sourceInUs, restored.sourceInUs)
        assertEquals(original.sourceOutUs, restored.sourceOutUs)
        assertEquals(original.timelineStartUs, restored.timelineStartUs)
    }

    @Test
    fun coalescedTrimDrag_keepsSingleHistoryEntry() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = session.project.timeline.videoTracks[0].clips[0].id
        repeat(30) { i ->
            session.apply(TrimClipCommand(clipId, newSourceInUs = i * 100_000L, newSourceOutUs = 10_000_000L))
        }
        assertTrue(session.canUndo)
        session.undo()
        // One undo returns to the state before the whole drag.
        assertEquals(0L, session.project.timeline.videoTracks[0].clips[0].sourceInUs)
    }

    // ───────────────────── P2.8: standard-NLE trim (visual/model parity) ─────────────────────

    @Test
    fun `start-trim anchors the RIGHT edge - timelineStartUs advances with the in-point`() {
        val session = EditingSession(TestProjects.sampleProject())
        val clip = session.project.timeline.videoTracks[0].clips[0]   // start 0, in 0, out 10s
        val rightEdgeBefore = clip.timelineStartUs + clip.durationOnTimelineUs

        session.apply(TrimClipCommand(clip.id, newSourceInUs = 2_000_000L, newSourceOutUs = 10_000_000L))

        val trimmed = session.project.timeline.videoTracks[0].clips[0]
        // The RIGHT edge the drag preview showed (left edge moves, right fixed) is the edge
        // the committed clip anchors: start 2s + 8s = 10s — same as before the trim.
        assertEquals(2_000_000L, trimmed.timelineStartUs)
        assertEquals(rightEdgeBefore, trimmed.timelineStartUs + trimmed.durationOnTimelineUs)
    }

    @Test
    fun `end-trim keeps the start and placement untouched`() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = session.project.timeline.videoTracks[0].clips[0].id

        session.apply(TrimClipCommand(clipId, newSourceInUs = 0L, newSourceOutUs = 6_000_000L))

        val trimmed = session.project.timeline.videoTracks[0].clips[0]
        assertEquals(0L, trimmed.timelineStartUs)
        assertEquals(6_000_000L, trimmed.durationOnTimelineUs)
    }

    @Test
    fun `start-trim respects speed in the placement delta`() {
        val session = EditingSession(TestProjects.sampleProject())
        val original = session.project.timeline.videoTracks[0].clips[0]
        // 2x speed: 10s source = 5s on the timeline. In-point +2s (source) = +1s timeline.
        val fast = original.copy(speed = 2.0)
        val p = session.project
        session.reset(
            p.copy(timeline = p.timeline.copy(
                videoTracks = p.timeline.videoTracks.map { t ->
                    t.copy(clips = t.clips.map { c -> if (c.id == original.id) fast else c })
                },
            )),
        )

        session.apply(TrimClipCommand(original.id, newSourceInUs = 2_000_000L, newSourceOutUs = 10_000_000L))

        val trimmed = session.project.timeline.videoTracks[0].clips[0]
        assertEquals(1_000_000L, trimmed.timelineStartUs)   // (2s/2.0) timeline advance
        assertEquals(4_000_000L, trimmed.durationOnTimelineUs)   // (10-2)/2 = 4s
    }

    @Test
    fun `an in-point move that would cross the origin clamps the placement at zero`() {
        val session = EditingSession(TestProjects.sampleProject())
        // A clip placed at the very origin with a NON-ZERO sourceIn: trimming its in-point
        // FURTHER IN must still advance the start — and a clip whose start would compute
        // negative (impossible via trims, possible via serialized states) never lands < 0.
        val clip = session.project.timeline.videoTracks[0].clips[0].copy(
            sourceInUs = 4_000_000L, timelineStartUs = 0L,
        )
        val p = session.project
        session.reset(
            p.copy(timeline = p.timeline.copy(
                videoTracks = p.timeline.videoTracks.map { t ->
                    t.copy(clips = t.clips.map { c -> if (c.id == clip.id) clip else c })
                },
            )),
        )
        val rightEdgeBefore = clip.timelineStartUs + clip.durationOnTimelineUs

        // In-point moves BACK toward 0 (delta would be -4s): the DELTA clamps to -0s (the
        // clip is AT the origin), so the in-point stays 4s and the RIGHT EDGE
        // (start + duration = 10s) cannot move — the old code advanced the in-point anyway,
        // lengthening the clip from 6s to 10s and moving the right edge.
        session.apply(TrimClipCommand(clip.id, newSourceInUs = 0L, newSourceOutUs = 10_000_000L))

        val trimmed = session.project.timeline.videoTracks[0].clips[0]
        org.junit.Assert.assertEquals(0L, trimmed.timelineStartUs)
        // The in-point moved only as far as the clamped delta allows at the origin: NONE.
        org.junit.Assert.assertEquals(4_000_000L, trimmed.sourceInUs)
        org.junit.Assert.assertEquals(6_000_000L, trimmed.sourceOutUs - trimmed.sourceInUs)
        // Right edge anchored by construction.
        org.junit.Assert.assertEquals(
            rightEdgeBefore,
            trimmed.timelineStartUs + trimmed.durationOnTimelineUs,
        )
    }

    // ───────────────────── TASK 2: keyframes follow the in-point ─────────────────────

    /** A clip with transform + effect + volume keyframes, placed at 2s with in-point 2s. */
    private fun keyframedProject(): Pair<EditingSession, String> {
        val base = TestProjects.sampleProject()
        val sourceIn = 2_000_000L
        val start = 2_000_000L
        val clip = VideoClip(
            id = "clip-kf", trackId = "track-1", sourceRef = "src-1",
            sourceInUs = sourceIn, sourceOutUs = 12_000_000L, timelineStartUs = start,
            effectIds = listOf("fx-1"),
            keyframes = listOf(
                Keyframe(Keyframe.KeyframeProperty.OPACITY, 0L, 0.0),      // before any cut
                Keyframe(Keyframe.KeyframeProperty.OPACITY, 4_000_000L, 1.0),   // straddles a 2s cut
                Keyframe(Keyframe.KeyframeProperty.OPACITY, 8_000_000L, 0.5),
                Keyframe(Keyframe.KeyframeProperty.SCALE, 1_000_000L, 2.0),     // dropped by a 2s cut
                Keyframe(Keyframe.KeyframeProperty.SCALE, 6_000_000L, 1.0),
            ),
        )
        val track = base.timeline.videoTracks[0].copy(clips = listOf(clip))
        val p = base.copy(
            timeline = base.timeline.copy(videoTracks = listOf(track)),
            effects = listOf(
                EffectInstance(
                    id = "fx-1", typeId = "effect.brightness",
                    keyframes = listOf(
                        Keyframe(Keyframe.KeyframeProperty.EFFECT_INTENSITY, 1_000_000L, 0.2),
                        Keyframe(Keyframe.KeyframeProperty.EFFECT_INTENSITY, 6_000_000L, 0.8),
                    ),
                ),
            ),
        )
        val session = EditingSession(p)
        return session to "clip-kf"
    }

    @Test
    fun `forward trim shifts keyframes and replaces pre-cut ones with one boundary at t0`() {
        val (session, clipId) = keyframedProject()
        // Start 2s → 4s: forward trim by 2s (timeline delta = 2s, speed 1x).
        session.apply(TrimClipCommand(clipId, newSourceInUs = 4_000_000L, newSourceOutUs = 12_000_000L))

        val clip = session.project.timeline.videoTracks[0].clips[0] as VideoClip
        // Placement follows the in-point; right edge anchored.
        assertEquals(4_000_000L, clip.timelineStartUs)
        assertEquals(10_000_000L, clip.timelineStartUs + clip.durationOnTimelineUs)

        // OPACITY: the 0s keyframe falls before the 2s cut; the 4s and 8s survive at 2s and
        // 6s. No survivor sits at t=0, so ONE boundary keyframe at t=0 holds the value at
        // the cut (0.0 → 1.0 linear over 0s..4s at t=2s = 0.5).
        val opacity = clip.keyframes!!.filter { it.property == Keyframe.KeyframeProperty.OPACITY }
        assertEquals(listOf(0L, 2_000_000L, 6_000_000L), opacity.map { it.timeUs })
        assertEquals(0.5, opacity.first().value, 1e-9)
        assertEquals(1.0, opacity[1].value, 1e-9)
        assertEquals(0.5, opacity[2].value, 1e-9)

        // SCALE: 1s drops (before the 2s cut); ONE boundary at t=0 holds the interpolated
        // value at the cut (2.0 → 1.0 linear over 1s..6s at t=2s: 2.0 - 1.0*(1/5) = 1.8).
        val scale = clip.keyframes!!.filter { it.property == Keyframe.KeyframeProperty.SCALE }
        assertEquals(listOf(0L, 4_000_000L), scale.map { it.timeUs })
        assertEquals(1.8, scale.first().value, 1e-9)
        assertEquals(1.0, scale[1].value, 1e-9)

        // The effect's intensity keyframes shift too (owned exclusively by this clip → in
        // place): 1s falls before the 2s cut (boundary at t=0 = value at 2s on the 1s..6s
        // ramp: 0.2 + 0.6·(1/5) = 0.32), 6s survives at 4s.
        val fx = session.project.effects.first { it.id == "fx-1" }
        assertEquals(
            listOf(0L, 4_000_000L),
            fx.keyframes.map { it.timeUs },
        )
        assertEquals(0.32, fx.keyframes.first().value, 1e-9)
        assertEquals(0.8, fx.keyframes[1].value, 1e-9)
    }

    @Test
    fun `boundary keyframe holds the interpolated value at the cut for easing too`() {
        val (session, clipId) = keyframedProject()
        // Trim by 1.5s: SCALE at t=1.5s on EASE_IN (t²) over 1s..6s → t=0.1, 2.0-1.0*0.01=1.99.
        val base = session.project
        val clip = base.timeline.videoTracks[0].clips[0] as VideoClip
        session.reset(
            base.copy(
                timeline = base.timeline.copy(
                    videoTracks = base.timeline.videoTracks.map { t ->
                        t.copy(clips = t.clips.map { c ->
                            if (c.id != clipId) c else (c as VideoClip).copy(
                                keyframes = listOf(
                                    Keyframe(Keyframe.KeyframeProperty.SCALE, 1_000_000L, 2.0),
                                    Keyframe(
                                        Keyframe.KeyframeProperty.SCALE, 6_000_000L, 1.0,
                                        interpolation = Keyframe.Interpolation.EASE_IN,
                                    ),
                                ),
                            )
                        })
                    },
                ),
            ),
        )
        session.apply(TrimClipCommand(clipId, newSourceInUs = 3_500_000L, newSourceOutUs = 12_000_000L))
        val scale = (session.project.timeline.videoTracks[0].clips[0] as VideoClip)
            .keyframes!!.filter { it.property == Keyframe.KeyframeProperty.SCALE }
        assertEquals(listOf(0L, 4_500_000L), scale.map { it.timeUs })
        assertEquals(1.99, scale.first().value, 1e-9)
    }

    @Test
    fun `backward extend shifts keyframes later without resampling`() {
        val (session, clipId) = keyframedProject()
        // Start 2s → 1s: backward extend by 1s (delta = -1s): every keyframe moves +1s.
        session.apply(TrimClipCommand(clipId, newSourceInUs = 1_000_000L, newSourceOutUs = 12_000_000L))

        val clip = session.project.timeline.videoTracks[0].clips[0] as VideoClip
        assertEquals(1_000_000L, clip.timelineStartUs)
        val opacity = clip.keyframes!!.filter { it.property == Keyframe.KeyframeProperty.OPACITY }
        assertEquals(listOf(1_000_000L, 5_000_000L, 9_000_000L), opacity.map { it.timeUs })
        assertEquals(listOf(0.0, 1.0, 0.5), opacity.map { it.value })
        // The effect keyframes shift too, values untouched.
        val fx = session.project.effects.first { it.id == "fx-1" }
        assertEquals(listOf(2_000_000L, 7_000_000L), fx.keyframes.map { it.timeUs })
        assertEquals(listOf(0.2, 0.8), fx.keyframes.map { it.value })
    }

    @Test
    fun `a shared effect is cloned - the other clip's keyframes stay untouched`() {
        val (session, clipId) = keyframedProject()
        // A second clip referencing the SAME effect id.
        val base = session.project
        val other = VideoClip(
            id = "clip-other", trackId = "track-1", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 20_000_000L,
            effectIds = listOf("fx-1"),
        )
        session.reset(
            base.copy(
                timeline = base.timeline.copy(
                    videoTracks = base.timeline.videoTracks.map { t ->
                        t.copy(clips = t.clips + other)
                    },
                ),
            ),
        )
        val fxBefore = base.effects.first { it.id == "fx-1" }.keyframes

        session.apply(TrimClipCommand(clipId, newSourceInUs = 4_000_000L, newSourceOutUs = 12_000_000L))

        // The trimmed clip now references a CLONE with shifted keyframes…
        val trimmed = session.project.timeline.videoTracks[0].clips
            .first { it.id == clipId } as VideoClip
        val cloneId = trimmed.effectIds.single()
        assertTrue(cloneId != "fx-1")
        val clone = session.project.effects.first { it.id == cloneId }
        // The clone's keyframes shifted like the in-place case (see the forward-trim test).
        assertEquals(listOf(0L, 4_000_000L), clone.keyframes.map { it.timeUs })
        assertEquals(0.32, clone.keyframes.first().value, 1e-9)
        // …the original effect is byte-identical for the other clip.
        val original = session.project.effects.first { it.id == "fx-1" }
        assertEquals(fxBefore, original.keyframes)
        assertEquals("effect.brightness", clone.typeId)
    }

    @Test
    fun `undo and redo round-trip restores keyframes effects and placement exactly`() {
        val (session, clipId) = keyframedProject()
        val before = session.project
        val beforeFx = before.effects.first { it.id == "fx-1" }
        val beforeClip = before.timeline.videoTracks[0].clips[0] as VideoClip

        session.apply(TrimClipCommand(clipId, newSourceInUs = 4_000_000L, newSourceOutUs = 12_000_000L))
        session.undo()
        assertEqualsProjectClips(before, session.project)
        val afterUndo = session.project.timeline.videoTracks[0].clips[0] as VideoClip
        assertEquals(beforeClip.keyframes, afterUndo.keyframes)
        assertEquals(beforeClip.effectIds, afterUndo.effectIds)
        assertEquals(beforeFx.keyframes, session.project.effects.first { it.id == "fx-1" }.keyframes)

        session.redo()
        val afterRedo = session.project.timeline.videoTracks[0].clips[0] as VideoClip
        assertEquals(4_000_000L, afterRedo.sourceInUs)
        assertEquals(
            listOf(0L, 4_000_000L),   // SCALE: boundary + survivor (see the forward-trim test)
            afterRedo.keyframes!!.filter { it.property == Keyframe.KeyframeProperty.SCALE }
                .map { it.timeUs },
        )
    }

    @Test
    fun `audio volume keyframes shift on a start trim`() {
        val base = TestProjects.sampleProject()
        val clip = AudioClip(
            id = "a-1", trackId = "track-1", sourceRef = "src-1",
            sourceInUs = 2_000_000L, sourceOutUs = 12_000_000L, timelineStartUs = 2_000_000L,
            volumeKeyframes = listOf(
                Keyframe(Keyframe.KeyframeProperty.VOLUME, 0L, 0.0),
                Keyframe(Keyframe.KeyframeProperty.VOLUME, 4_000_000L, 1.0),
            ),
        )
        val audioTrack = app.clipforge.core.model.project.AudioTrack(id = "at-1", clips = listOf(clip))
        val p = base.copy(
            timeline = base.timeline.copy(audioTracks = listOf(audioTrack)),
        )
        val session = EditingSession(p)

        session.apply(TrimClipCommand("a-1", newSourceInUs = 4_000_000L, newSourceOutUs = 12_000_000L))

        val trimmed = session.project.timeline.audioTracks[0].clips[0]
        // The 0s keyframe fell before the 2s cut; ONE boundary at t=0 holds the value at
        // the cut (0.0 → 1.0 linear over 0s..4s at t=2s = 0.5), the 4s survivor sits at 2s.
        assertEquals(listOf(0L, 2_000_000L), trimmed.volumeKeyframes!!.map { it.timeUs })
        assertEquals(0.5, trimmed.volumeKeyframes!!.first().value, 1e-9)
        assertEquals(1.0, trimmed.volumeKeyframes!![1].value, 1e-9)
    }

    @Test
    fun `undo after a shared-effect clone removes the clone and restores the original wiring`() {
        val (session, clipId) = keyframedProject()
        val other = VideoClip(
            id = "clip-other", trackId = "track-1", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 20_000_000L,
            effectIds = listOf("fx-1"),
        )
        session.reset(
            session.project.copy(
                timeline = session.project.timeline.copy(
                    videoTracks = session.project.timeline.videoTracks.map { t -> t.copy(clips = t.clips + other) },
                ),
            ),
        )
        val before = session.project

        session.apply(TrimClipCommand(clipId, newSourceInUs = 4_000_000L, newSourceOutUs = 12_000_000L))
        session.undo()

        // The clone is gone, the original effect's keyframes are back, wiring is back.
        assertEquals(before.effects, session.project.effects)
        assertEquals(
            (before.timeline.videoTracks[0].clips.first { it.id == clipId } as VideoClip).effectIds,
            (session.project.timeline.videoTracks[0].clips.first { it.id == clipId } as VideoClip).effectIds,
        )
    }

    /** Structural equality on the whole project (data classes all the way down). */
    private fun assertEqualsProjectClips(expected: EditorProject, actual: EditorProject) {
        assertEquals(expected.timeline, actual.timeline)
        assertEquals(expected.effects, actual.effects)
    }
}
