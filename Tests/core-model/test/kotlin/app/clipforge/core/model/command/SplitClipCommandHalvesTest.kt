package app.clipforge.core.model.command

import app.clipforge.core.model.command.SplitClipCommand.Companion.partitionKeyframes
import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Keyframe.KeyframeProperty
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2.6: `SplitClipCommand` produces two INDEPENDENT halves — cloned effects for the right,
 * partitioned keyframes, cleared cut-side transitions/fades, collision-safe right ids, exact undo.
 */
class SplitClipCommandHalvesTest {

    /** Deterministic id generator: increments 1, 2, 3… (collision tests stay readable). */
    private class CountingGen : IdGenerator {
        private var next = 0L
        override fun nextStamp(): Long = ++next
    }

    private fun project(vararg clips: VideoClip, effects: List<EffectInstance> = emptyList(),
                         transitions: List<TransitionInstance> = emptyList()): EditorProject {
        val track = VideoTrack(id = "track-1", clips = clips.toList())
        return EditorProject(
            metadata = ProjectMetadata(projectId = "p", name = "p", createdAt = 1L, updatedAt = 1L),
            timeline = Timeline(videoTracks = listOf(track)),
            effects = effects,
            transitions = transitions,
        )
    }

    private fun clip(id: String, start: Long, end: Long) = VideoClip(
        id = id, trackId = "track-1", sourceRef = "src",
        sourceInUs = start, sourceOutUs = end, timelineStartUs = start,
    )

    // ───────────────────── Effects: cloned, never shared ─────────────────────

    @Test
    fun `right half references CLONED effects - deleting one half's effect spares the other`() {
        val fx = EffectInstance(id = "fx-1", typeId = "effect.brightness")
        val c = clip("a", 0L, 10_000_000L).copy(effectIds = listOf("fx-1"))
        var p = project(c, effects = listOf(fx))

        val session = EditingSession(p)
        session.apply(SplitClipCommand("a", 4_000_000L, idGen = CountingGen()))
        val clips = session.project.timeline.videoTracks[0].clips.sortedBy { it.timelineStartUs }
        val left = clips[0]
        val right = clips[1]

        // Left keeps the ORIGINAL instance id; right references a fresh clone.
        assertEquals(listOf("fx-1"), left.effectIds)
        assertNotEquals("fx-1", right.effectIds.single())
        // The clone exists as its own EffectInstance…
        assertEquals(2, session.project.effects.size)
        val cloned = session.project.effects.first { it.id != "fx-1" }
        assertEquals(right.effectIds.single(), cloned.id)
        // …so deleting the RIGHT half's effect does not strip the LEFT half.
        session.apply(RemoveClipCommand(right.id))
        assertEquals(listOf("fx-1"), left.effectIds)
        assertTrue(session.project.effects.any { it.id == "fx-1" })
    }

    @Test
    fun `cloned effect ids are deterministic across undo and redo`() {
        val fx = EffectInstance(id = "fx-1", typeId = "effect.brightness")
        val c = clip("a", 0L, 10_000_000L).copy(effectIds = listOf("fx-1"))
        val session = EditingSession(project(c, effects = listOf(fx)))
        val cmd = SplitClipCommand("a", 4_000_000L, idGen = CountingGen())
        session.apply(cmd)
        val rightAfterFirst = session.project.timeline.videoTracks[0].clips[1].effectIds.single()
        session.undo()
        session.apply(cmd)   // redo reuses the SAME generated ids
        assertEquals(rightAfterFirst, session.project.timeline.videoTracks[0].clips[1].effectIds.single())
    }

    @Test
    fun `shared effect is cloned for BOTH halves - the sibling clip keeps the original`() {
        val kfs = listOf(
            Keyframe(KeyframeProperty.EFFECT_INTENSITY, 1_000_000L, 0.0),
            Keyframe(KeyframeProperty.EFFECT_INTENSITY, 6_000_000L, 1.0),
        )
        val fx = EffectInstance(id = "fx-1", typeId = "effect.brightness", keyframes = kfs)
        val a = clip("a", 0L, 10_000_000L).copy(effectIds = listOf("fx-1"))
        // A second clip shares the same effect instance.
        val b = clip("b", 12_000_000L, 20_000_000L).copy(effectIds = listOf("fx-1"))
        val session = EditingSession(project(a, b, effects = listOf(fx)))
        val cmd = SplitClipCommand("a", 4_000_000L, idGen = CountingGen())
        session.apply(cmd)

        val clips = session.project.timeline.videoTracks[0].clips
        val left = clips.first { it.id == "a" }
        val sibling = clips.first { it.id == "b" }
        val right = clips.first { it.id != "a" && it.id != "b" }

        // The sibling clip keeps the ORIGINAL effect instance, untouched.
        assertEquals(listOf("fx-1"), sibling.effectIds)
        assertEquals(kfs, session.project.effects.first { it.id == "fx-1" }.keyframes)
        // BOTH halves reference existing fresh clones — never the original (left half
        // pointing at a nonexistent effectId was the defect).
        val leftId = left.effectIds.single()
        val rightId = right.effectIds.single()
        assertNotEquals("fx-1", leftId)
        assertNotEquals("fx-1", rightId)
        assertNotEquals(leftId, rightId)
        assertEquals(3, session.project.effects.size)
        assertNotNull(session.project.effects.firstOrNull { it.id == leftId })
        assertNotNull(session.project.effects.firstOrNull { it.id == rightId })

        // Undo → redo reuses the SAME generated left/right clone ids.
        session.undo()
        session.apply(cmd)
        val clipsAgain = session.project.timeline.videoTracks[0].clips
        assertEquals(leftId, clipsAgain.first { it.id == "a" }.effectIds.single())
        assertEquals(
            rightId,
            clipsAgain.first { it.id != "a" && it.id != "b" }.effectIds.single(),
        )
        assertEquals(3, session.project.effects.size)
    }

    // ───────────────────── Effect keyframes partitioned ─────────────────────

    @Test
    fun `cloned effect keyframes are partitioned and shifted for the right half`() {
        val kfs = listOf(
            Keyframe(KeyframeProperty.EFFECT_INTENSITY, 1_000_000L, 0.0),
            Keyframe(KeyframeProperty.EFFECT_INTENSITY, 3_000_000L, 0.5),
            Keyframe(KeyframeProperty.EFFECT_INTENSITY, 6_000_000L, 1.0),
        )
        val fx = EffectInstance(id = "fx-1", typeId = "effect.brightness", keyframes = kfs)
        val c = clip("a", 0L, 10_000_000L).copy(effectIds = listOf("fx-1"))
        val session = EditingSession(project(c, effects = listOf(fx)))
        session.apply(SplitClipCommand("a", 4_000_000L, idGen = CountingGen()))

        val original = session.project.effects.first { it.id == "fx-1" }
        val clone = session.project.effects.first { it.id != "fx-1" }

        // ORIGINAL (left half's instance): re-keyed to the LEFT window — keyframes past the
        // cut (6s) belong to the right half's source window and are dropped from the left;
        // the cut (4s) is BETWEEN 3s and 6s, so a boundary keyframe at 4s holds the
        // interpolated value (2/3), keeping the left half's curve continuous to the cut.
        // The id is unchanged — external references stay stable.
        assertEquals(listOf(1_000_000L, 3_000_000L, 4_000_000L), original.keyframes.map { it.timeUs })
        assertEquals(2.0 / 3.0, original.keyframes.last().value, 1e-9)
        // CLONE (right half's instance): starts at a boundary keyframe (t=0, the cut's
        // interpolated value) then the shifted survivor (6s → 2s).
        assertEquals(listOf(0L, 2_000_000L), clone.keyframes.map { it.timeUs })
        assertEquals(2.0 / 3.0, clone.keyframes.first().value, 1e-9)
        assertEquals(1.0, clone.keyframes.last().value, 0.0)
    }

    // ───────────────────── Transform keyframes partitioned ─────────────────────

    @Test
    fun `transform keyframes are partitioned between the halves`() {
        val kfs = listOf(
            Keyframe(KeyframeProperty.POSITION_X, 0L, 0.0),
            Keyframe(KeyframeProperty.POSITION_X, 4_000_000L, 0.5),   // boundary: kept by BOTH
            Keyframe(KeyframeProperty.POSITION_X, 7_000_000L, 1.0),
        )
        val c = clip("a", 0L, 10_000_000L).copy(keyframes = kfs)
        val session = EditingSession(project(c))
        session.apply(SplitClipCommand("a", 4_000_000L, idGen = CountingGen()))
        val clips = session.project.timeline.videoTracks[0].clips.sortedBy { it.timelineStartUs }

        // Left: 0s and 4s (boundary inclusive).
        assertEquals(listOf(0L, 4_000_000L), clips[0].keyframes!!.map { it.timeUs })
        // Right: 4s (shifted to 0) and 7s (shifted to 3s).
        assertEquals(listOf(0L, 3_000_000L), clips[1].keyframes!!.map { it.timeUs })
    }

    // ───────────────────── Transitions cleared at the cut ─────────────────────

    @Test
    fun `the internal cut carries no transition`() {
        val c = clip("a", 0L, 10_000_000L).copy(transitionInId = "tr-in", transitionOutId = "tr-out")
        val session = EditingSession(project(c))
        session.apply(SplitClipCommand("a", 4_000_000L, idGen = CountingGen()))
        val clips = session.project.timeline.videoTracks[0].clips.sortedBy { it.timelineStartUs }

        assertEquals("tr-in", clips[0].transitionInId)     // left keeps its own in-transition
        assertNull(clips[0].transitionOutId)              // …but NO out at the cut
        assertNull(clips[1].transitionInId)                // right has NO in at the cut
        assertEquals("tr-out", clips[1].transitionOutId)    // …but keeps its out-transition
    }

    // ───────────────────── Audio fades cleared at the cut ─────────────────────

    @Test
    fun `audio fades do not bleed across the cut`() {
        val a = AudioClip(
            id = "a", trackId = "track-1", sourceRef = "src-a",
            sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
            fadeInUs = 500_000L, fadeOutUs = 800_000L,
            volumeKeyframes = listOf(
                Keyframe(KeyframeProperty.VOLUME, 2_000_000L, 0.4),
                Keyframe(KeyframeProperty.VOLUME, 6_000_000L, 0.9),
            ),
        )
        val track = app.clipforge.core.model.project.AudioTrack(id = "audio-1", clips = listOf(a))
        val p = EditorProject(
            metadata = ProjectMetadata(projectId = "p", name = "p", createdAt = 1L, updatedAt = 1L),
            timeline = Timeline(audioTracks = listOf(track)),
        )
        val session = EditingSession(p)
        session.apply(SplitClipCommand("a", 4_000_000L, idGen = CountingGen()))
        val halves = session.project.timeline.audioTracks[0].clips.sortedBy { it.timelineStartUs }

        assertEquals(500_000L, halves[0].fadeInUs)   // left keeps its fade-in
        assertEquals(0L, halves[0].fadeOutUs)        // …no fade-OUT into the cut
        assertEquals(0L, halves[1].fadeInUs)          // right has no fade-IN at the cut
        assertEquals(800_000L, halves[1].fadeOutUs)   // …keeps its own fade-out
        // Volume keyframes partitioned likewise (2s < cut 4s < 6s → boundary at the cut on
        // the left, boundary at t=0 + shifted survivor on the right; value at 4s = 0.65).
        assertEquals(listOf(2_000_000L, 4_000_000L), halves[0].volumeKeyframes!!.map { it.timeUs })
        assertEquals(0.65, halves[0].volumeKeyframes!!.last().value, 1e-9)
        assertEquals(listOf(0L, 2_000_000L), halves[1].volumeKeyframes!!.map { it.timeUs })  // 6s - 4s
        assertEquals(0.65, halves[1].volumeKeyframes!!.first().value, 1e-9)
    }

    @Test
    fun `kept fades are clamped to each half's timeline duration`() {
        // M1: 0..2s audio with a 1.5s fade-in and 1.5s fade-out, cut at 1s → left = 1s,
        // right = 1s; the kept fade on each half may not exceed the half's own duration.
        val a = AudioClip(
            id = "a", trackId = "track-1", sourceRef = "src-a",
            sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 0L,
            fadeInUs = 1_500_000L, fadeOutUs = 1_500_000L,
        )
        val track = app.clipforge.core.model.project.AudioTrack(id = "audio-1", clips = listOf(a))
        val p = EditorProject(
            metadata = ProjectMetadata(projectId = "p", name = "p", createdAt = 1L, updatedAt = 1L),
            timeline = Timeline(audioTracks = listOf(track)),
        )
        val session = EditingSession(p)
        session.apply(SplitClipCommand("a", 1_000_000L, idGen = CountingGen()))
        val halves = session.project.timeline.audioTracks[0].clips.sortedBy { it.timelineStartUs }
        assertEquals(1_000_000L, halves[0].fadeInUs)    // clamped to the 1s left half
        assertEquals(0L, halves[0].fadeOutUs)
        assertEquals(0L, halves[1].fadeInUs)
        assertEquals(1_000_000L, halves[1].fadeOutUs)   // clamped to the 1s right half
    }

    // ───────────────────── Collision-safe right ids ─────────────────────

    @Test
    fun `re-split at the same timestamp never collides with an existing id`() {
        // Split a, then MOVE the right half, then re-split the LEFT at the SAME timeline
        // timestamp: the naive "a~4000000" would collide with the moved half's id.
        val session = EditingSession(project(clip("a", 0L, 10_000_000L)))
        session.apply(SplitClipCommand("a", 4_000_000L, idGen = CountingGen()))
        val firstRight = session.project.timeline.videoTracks[0].clips[1]

        // Move the right half to start at 12s (free space, out of the way).
        session.apply(MoveClipCommand(firstRight.id, 12_000_000L))
        // Re-split the left half at the same 4s point.
        val left = session.project.timeline.videoTracks[0].clips.sortedBy { it.timelineStartUs }[0]
        session.apply(SplitClipCommand(left.id, 4_000_000L, idGen = CountingGen()))

        val ids = session.project.timeline.videoTracks[0].clips.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(ids.contains(firstRight.id))
    }

    // ───────────────────── Undo exactness ─────────────────────

    @Test
    fun `undo restores the exact pre-split project`() {
        val fx = EffectInstance(id = "fx-1", typeId = "effect.brightness")
        val c = clip("a", 0L, 10_000_000L).copy(
            effectIds = listOf("fx-1"),
            keyframes = listOf(Keyframe(KeyframeProperty.SCALE, 2_000_000L, 1.0)),
            transitionInId = "tr-in",
        )
        val before = project(c, effects = listOf(fx))
        val session = EditingSession(before)

        session.apply(SplitClipCommand("a", 4_000_000L, idGen = CountingGen()))
        assertEquals(2, session.project.timeline.videoTracks[0].clips.size)
        assertEquals(2, session.project.effects.size)   // original + clone

        session.undo()
        assertEquals(before, session.project)
    }

    // ───────────────────── The pure partition helper ─────────────────────

    @Test
    fun `partitionKeyframes boundary belongs to both halves`() {
        val kfs = listOf(
            Keyframe(KeyframeProperty.SCALE, 1_000_000L, 0.1),
            Keyframe(KeyframeProperty.SCALE, 4_000_000L, 0.5),
            Keyframe(KeyframeProperty.SCALE, 5_000_000L, 0.9),
        )
        val left = partitionKeyframes(kfs, 4_000_000L, keepLeft = true)
        val right = partitionKeyframes(kfs, 4_000_000L, keepLeft = false)
        assertEquals(listOf(1_000_000L, 4_000_000L), left.map { it.timeUs })
        assertEquals(listOf(0L, 1_000_000L), right.map { it.timeUs })
    }

    // ───────────── Phase 0: continuity when the cut is BETWEEN keyframes ─────────────

    @Test
    fun `cut between keyframes synthesizes the interpolated boundary on both halves`() {
        val kfs = listOf(
            Keyframe(KeyframeProperty.SCALE, 1_000_000L, 0.1),
            Keyframe(KeyframeProperty.SCALE, 3_000_000L, 0.5),
            Keyframe(KeyframeProperty.SCALE, 6_000_000L, 1.0),
        )
        val left = partitionKeyframes(kfs, 4_000_000L, keepLeft = true)
        val right = partitionKeyframes(kfs, 4_000_000L, keepLeft = false)

        // LEFT ends at the cut with the interpolated value (0.5 + 0.5/3).
        assertEquals(listOf(1_000_000L, 3_000_000L, 4_000_000L), left.map { it.timeUs })
        assertEquals(2.0 / 3.0, left.last().value, 1e-9)
        // RIGHT starts at t=0 with the same value, then the shifted survivor.
        assertEquals(listOf(0L, 2_000_000L), right.map { it.timeUs })
        assertEquals(2.0 / 3.0, right.first().value, 1e-9)
        assertEquals(1.0, right.last().value, 0.0)
    }

    @Test
    fun `cut before all keyframes keeps the clamped value on the left`() {
        val kfs = listOf(
            Keyframe(KeyframeProperty.SCALE, 6_000_000L, 0.8),
            Keyframe(KeyframeProperty.SCALE, 8_000_000L, 1.0),
        )
        val left = partitionKeyframes(kfs, 4_000_000L, keepLeft = true)
        val right = partitionKeyframes(kfs, 4_000_000L, keepLeft = false)

        // The left half's whole window clamps to the first keyframe's value — kept as data.
        assertEquals(listOf(0L), left.map { it.timeUs })
        assertEquals(0.8, left.single().value, 1e-9)
        // The right half keeps everything shifted; nothing was before the cut, no boundary.
        assertEquals(listOf(2_000_000L, 4_000_000L), right.map { it.timeUs })
    }

    @Test
    fun `cut after all keyframes keeps the clamped value on the right`() {
        val kfs = listOf(
            Keyframe(KeyframeProperty.SCALE, 1_000_000L, 0.2),
            Keyframe(KeyframeProperty.SCALE, 2_000_000L, 0.4),
        )
        val left = partitionKeyframes(kfs, 4_000_000L, keepLeft = true)
        val right = partitionKeyframes(kfs, 4_000_000L, keepLeft = false)

        // The left half keeps its whole curve; nothing was past the cut, no boundary.
        assertEquals(listOf(1_000_000L, 2_000_000L), left.map { it.timeUs })
        // The right half clamps to the last keyframe's value from the cut onward.
        assertEquals(listOf(0L), right.map { it.timeUs })
        assertEquals(0.4, right.single().value, 1e-9)
    }

    @Test
    fun `an empty keyframe list stays empty on both halves`() {
        assertTrue(partitionKeyframes(emptyList(), 4_000_000L, keepLeft = true).isEmpty())
        assertTrue(partitionKeyframes(emptyList(), 4_000_000L, keepLeft = false).isEmpty())
    }

    // ───────────────────── M1: speed-aware split keeps both halves non-empty ─────────────────────

    @Test
    fun `slow-speed split at the first microsecond clamps into the source window`() {
        // speed 0.25: a 1 µs timeline offset maps to 0 µs of source (rounded). Without the M1
        // clamp the left half would be EMPTY in source time (sourceOut == sourceIn).
        val c = clip("a", 0L, 10_000_000L).copy(speed = 0.25)
        val session = EditingSession(project(c))
        session.apply(SplitClipCommand("a", 1L, idGen = CountingGen()))
        val clips = session.project.timeline.videoTracks[0].clips.sortedBy { it.timelineStartUs }
        assertEquals(2, clips.size)
        val left = clips[0]
        val right = clips[1]
        assertEquals("left half must keep at least 1 µs of source", 1L, left.sourceOutUs)
        assertEquals(1L, right.sourceInUs)
        assertEquals(0L, left.sourceInUs)
        assertEquals(10_000_000L, right.sourceOutUs)
    }
}
