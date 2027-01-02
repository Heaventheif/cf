package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Keyframe.KeyframeProperty
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-2 command fixes, one test family per fix:
 *
 *  1. SetTransitionCommand REPLACE drops the now-unreferenced old record (the removal
 *     branch's "otherUsers == 0" rule) and undo restores it.
 *  2. SplitClipCommand partitions effect keyframes on BOTH halves, computes text/overlay
 *     source offsets WITHOUT speed, and exposes rightClipId() (stable under collision).
 *  3. RippleDeleteClipCommand leaves LOCKED tracks untouched and undo restores everything.
 */
class CommandRoundFixesTest {

    /** Deterministic id generator: increments 1, 2, 3… */
    private class CountingGen : IdGenerator {
        private var next = 0L
        override fun nextStamp(): Long = ++next
    }

    private fun project(timeline: Timeline = Timeline(), effects: List<EffectInstance> = emptyList(),
                        transitions: List<TransitionInstance> = emptyList()) = EditorProject(
        metadata = ProjectMetadata(projectId = "p", name = "p", createdAt = 1L, updatedAt = 1L),
        timeline = timeline,
        effects = effects,
        transitions = transitions,
    )

    // ───────────── 1. Transition REPLACE drops the orphaned record ─────────────

    @Test
    fun `transition replace leaves exactly one record and undo restores the old one`() {
        val c = VideoClip(id = "a", trackId = "track-1", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L)
        val oldTr = TransitionInstance(id = "tr-old", typeId = "transition.fade", durationUs = 500_000L)
        val p = project(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(c)))),
            transitions = listOf(oldTr),
        ).let { it.copy(timeline = it.timeline.copy(videoTracks = it.timeline.videoTracks.map { t ->
            t.copy(clips = t.clips.map { clip -> clip.copy(transitionInId = "tr-old") })
        })) }

        val session = EditingSession(p)
        val newTr = TransitionInstance(id = "tr-new", typeId = "transition.zoom", durationUs = 700_000L)
        session.apply(SetTransitionCommand("a", newTr, isIncoming = true))

        // Exactly ONE record: the replaced old one must not linger as an orphan.
        assertEquals(listOf("tr-new"), session.project.transitions.map { it.id })
        assertEquals("tr-new", session.project.timeline.videoTracks[0].clips[0].transitionInId)

        // Undo restores the OLD record AND the clip's reference to it.
        session.undo()
        assertEquals(listOf("tr-old"), session.project.transitions.map { it.id })
        assertEquals("tr-old", session.project.timeline.videoTracks[0].clips[0].transitionInId)
        assertEquals(500_000L, session.project.transitions[0].durationUs)
    }

    @Test
    fun `replaced record survives while another clip still references it`() {
        val c1 = VideoClip(id = "a", trackId = "track-1", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 0L, transitionInId = "shared")
        val c2 = VideoClip(id = "b", trackId = "track-1", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 5_000_000L, transitionInId = "shared")
        val shared = TransitionInstance(id = "shared", typeId = "transition.fade")
        val session = EditingSession(project(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(c1, c2)))),
            transitions = listOf(shared),
        ))
        session.apply(SetTransitionCommand("a", TransitionInstance(id = "tr-new", typeId = "transition.zoom"),
            isIncoming = true))

        // b still references "shared": the record survives (the otherUsers == 0 rule).
        assertEquals(setOf("shared", "tr-new"), session.project.transitions.map { it.id }.toSet())
    }

    // ───────────── 2a. Split: effect keyframes partitioned on BOTH halves ─────────────

    @Test
    fun `split partitions effect keyframes on both halves`() {
        val kfs = listOf(
            Keyframe(KeyframeProperty.EFFECT_INTENSITY, 1_000_000L, 0.0),
            Keyframe(KeyframeProperty.EFFECT_INTENSITY, 3_000_000L, 0.5),
            Keyframe(KeyframeProperty.EFFECT_INTENSITY, 6_000_000L, 1.0),
        )
        val fx = EffectInstance(id = "fx-1", typeId = "effect.brightness", keyframes = kfs)
        val c = VideoClip(id = "a", trackId = "track-1", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L, effectIds = listOf("fx-1"))
        val session = EditingSession(project(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(c)))),
            effects = listOf(fx),
        ))
        val cmd = SplitClipCommand("a", 4_000_000L, idGen = CountingGen())
        session.apply(cmd)

        val leftInstance = session.project.effects.first { it.id == "fx-1" }
        val rightId = cmd.rightClipId()!!
        val rightClip = session.project.timeline.videoTracks[0].clips.first { it.id == rightId }
        val rightInstance = session.project.effects.first { it.id == rightClip.effectIds.single() }

        // LEFT: keyframes past the cut (6s) are trimmed from its instance; the cut (4s)
        // fell BETWEEN 3s and 6s, so the left half ENDS at a boundary keyframe holding the
        // interpolated value at the cut (0.5 + (1.0-0.5)/3 = 2/3).
        assertEquals(listOf(1_000_000L, 3_000_000L, 4_000_000L), leftInstance.keyframes.map { it.timeUs })
        assertEquals(2.0 / 3.0, leftInstance.keyframes.last().value, 1e-9)
        // RIGHT: starts at a boundary keyframe (t=0, the cut's interpolated value) and keeps
        // the keyframes at/after the cut shifted into its local window (6s → 2s).
        assertEquals(listOf(0L, 2_000_000L), rightInstance.keyframes.map { it.timeUs })
        assertEquals(2.0 / 3.0, rightInstance.keyframes.first().value, 1e-9)
        assertEquals(1.0, rightInstance.keyframes.last().value, 0.0)
        // The boundary rule is inclusive on both sides (a keyframe exactly AT the cut).
        val atCut = SplitClipCommand("a", 4_000_000L, idGen = CountingGen())
        val kfsBoundary = listOf(
            Keyframe(KeyframeProperty.EFFECT_INTENSITY, 2_000_000L, 0.2),
            Keyframe(KeyframeProperty.EFFECT_INTENSITY, 4_000_000L, 0.6),
        )
        val fx2 = EffectInstance(id = "fx-2", typeId = "effect.brightness", keyframes = kfsBoundary)
        val c2 = c.copy(effectIds = listOf("fx-2"))
        val session2 = EditingSession(project(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(c2)))),
            effects = listOf(fx2),
        ))
        session2.apply(atCut)
        val leftFx2 = session2.project.effects.first { it.id == "fx-2" }
        val rightFx2 = session2.project.effects.first { it.id != "fx-2" }
        assertEquals(listOf(2_000_000L, 4_000_000L), leftFx2.keyframes.map { it.timeUs })
        assertEquals(listOf(0L), rightFx2.keyframes.map { it.timeUs })
    }

    // ───────────── 2b. Split: text/overlay offsets ignore speed ─────────────

    @Test
    fun `splitting a text clip computes source offsets without speed`() {
        // A 10s text clip at 2x speed: durationOnTimelineUs is still sourceOut-sourceIn
        // (NO speed factor), so the split at 4s must map to source offset 4s — the old
        // speed-scaled mapping cut at 8s and desynced the halves from the timeline.
        val t = TextClip(id = "t1", trackId = "text-1", sourceRef = null,
            sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
            speed = 2.0, text = "hello")
        val session = EditingSession(project(
            timeline = Timeline(textTracks = listOf(TextTrack(id = "text-1", clips = listOf(t)))),
        ))
        val cmd = SplitClipCommand("t1", 4_000_000L, idGen = CountingGen())
        session.apply(cmd)
        val halves = session.project.timeline.textTracks[0].clips.sortedBy { it.timelineStartUs }

        assertEquals(0L, halves[0].sourceInUs)
        assertEquals(4_000_000L, halves[0].sourceOutUs)     // plain timeline µs, NOT 2x
        assertEquals(4_000_000L, halves[1].sourceInUs)
        assertEquals(10_000_000L, halves[1].sourceOutUs)
        assertEquals(4_000_000L, halves[1].timelineStartUs)
        // The halves still tile the original timeline span exactly.
        assertEquals(t.durationOnTimelineUs, halves[0].durationOnTimelineUs + halves[1].durationOnTimelineUs)
    }

    @Test
    fun `splitting an overlay clip computes source offsets without speed`() {
        val o = OverlayClip(id = "ov1", trackId = "overlay-1", sourceRef = "img-1",
            sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L, speed = 0.5)
        val session = EditingSession(project(
            timeline = Timeline(overlayTracks = listOf(OverlayTrack(id = "overlay-1", clips = listOf(o)))),
        ))
        session.apply(SplitClipCommand("ov1", 4_000_000L, idGen = CountingGen()))
        val halves = session.project.timeline.overlayTracks[0].clips.sortedBy { it.timelineStartUs }

        assertEquals(4_000_000L, halves[0].sourceOutUs)     // plain µs, NOT 0.5x
        assertEquals(4_000_000L, halves[1].sourceInUs)
    }

    @Test
    fun `video split offsets stay speed-aware`() {
        // The regression guard: video/audio keep the speed-aware mapping.
        val v = VideoClip(id = "v1", trackId = "track-1", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 20_000_000L, timelineStartUs = 0L, speed = 2.0)
        val session = EditingSession(project(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(v)))),
        ))
        session.apply(SplitClipCommand("v1", 4_000_000L, idGen = CountingGen()))
        val halves = session.project.timeline.videoTracks[0].clips.sortedBy { it.timelineStartUs }

        // 4s on the timeline at 2x = 8s of source consumed.
        assertEquals(8_000_000L, halves[0].sourceOutUs)
        assertEquals(8_000_000L, halves[1].sourceInUs)
    }

    // ───────────── 2c. rightClipId() — stable under collision ─────────────

    @Test
    fun `rightClipId equals the created clip even with an id collision`() {
        // Pre-seed the project with a clip whose id IS the naive base id "a~4000000" — the
        // command must disambiguate, and rightClipId() must report the REAL id.
        val squatter = VideoClip(id = "a~4000000", trackId = "track-1", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 3_000_000L, timelineStartUs = 12_000_000L)
        val a = VideoClip(id = "a", trackId = "track-1", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L)
        val session = EditingSession(project(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(a, squatter)))),
        ))
        val cmd = SplitClipCommand("a", 4_000_000L, idGen = CountingGen())
        assertEquals(null, cmd.rightClipId())   // before execute: nothing created yet

        session.apply(cmd)
        val rightId = cmd.rightClipId()
        assertNotNull(rightId)
        // NOT the naive base id — the collision forced a suffix.
        assertNotEquals("a~4000000", rightId)
        assertTrue(rightId!!.startsWith("a~4000000~"))
        // …and the id really is the clip on the timeline (what selection needs).
        assertTrue(session.project.timeline.videoTracks[0].clips.any { it.id == rightId })
        // Redo keeps the SAME id (deterministic).
        session.undo()
        session.apply(cmd)
        assertEquals(rightId, cmd.rightClipId())
    }

    // ───────────── 3. Ripple delete leaves LOCKED tracks untouched ─────────────

    @Test
    fun `ripple with a locked second track leaves it untouched and undo restores`() {
        val a = VideoClip(id = "a", trackId = "track-1", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 0L)
        val b = VideoClip(id = "b", trackId = "track-1", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 4_000_000L)
        val lockedClip = VideoClip(id = "locked-c", trackId = "track-2", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 6_000_000L)
        val p = project(timeline = Timeline(
            videoTracks = listOf(
                VideoTrack(id = "track-1", clips = listOf(a, b)),
                VideoTrack(id = "track-2", clips = listOf(lockedClip), locked = true),
            ),
        ))
        val session = EditingSession(p)
        session.apply(RippleDeleteClipCommand("a"))

        // track-1 rippled: b moved left by a's 4s duration…
        val t1 = session.project.timeline.videoTracks[0]
        assertEquals(listOf("b"), t1.clips.map { it.id })
        assertEquals(0L, t1.clips[0].timelineStartUs)
        // …but the LOCKED track-2 did not move (locked lanes keep their positions).
        val t2 = session.project.timeline.videoTracks[1]
        assertEquals(6_000_000L, t2.clips[0].timelineStartUs)

        // Undo restores the exact pre-delete project — both tracks.
        session.undo()
        assertEquals(p, session.project)
    }

    @Test
    fun `shift-clips-right skips locked tracks and undo restores`() {
        val a = VideoClip(id = "a", trackId = "track-1", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 6_000_000L)
        val lockedClip = VideoClip(id = "l", trackId = "track-2", sourceRef = "src",
            sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 6_000_000L)
        val p = project(timeline = Timeline(
            videoTracks = listOf(
                VideoTrack(id = "track-1", clips = listOf(a)),
                VideoTrack(id = "track-2", clips = listOf(lockedClip), locked = true),
            ),
        ))
        val session = EditingSession(p)
        session.apply(ShiftClipsRightCommand(4_000_000L, 2_000_000L))

        assertEquals(8_000_000L, session.project.timeline.videoTracks[0].clips[0].timelineStartUs)
        assertEquals(6_000_000L, session.project.timeline.videoTracks[1].clips[0].timelineStartUs)
        session.undo()
        assertEquals(p, session.project)
    }
}
