package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DuplicateClipCommand. */
class DuplicateClipCommandTest {

    private val source = VideoSource(
        id = "src-1", uri = "content://v1", displayName = "v1.mp4",
        durationUs = 60_000_000L, width = 1920, height = 1080, fps = 30.0, hasAudio = true,
    )

    private fun project(
        clips: List<VideoClip>,
        trackId: String = "track-1",
        locked: Boolean = false,
        effects: List<EffectInstance> = emptyList(),
        transitions: List<TransitionInstance> = emptyList(),
        audioClips: List<AudioClip> = emptyList(),
    ): EditorProject {
        val track = VideoTrack(id = trackId, clips = clips, locked = locked)
        val audioTrack = if (audioClips.isEmpty()) null else AudioTrack(id = "audio-1", clips = audioClips)
        return EditorProject(
            metadata = ProjectMetadata("p1", "P", 1L, 1L),
            mediaSources = MediaSources(videos = listOf(source)),
            timeline = if (audioTrack == null) {
                Timeline(videoTracks = listOf(track))
            } else {
                Timeline(videoTracks = listOf(track), audioTracks = listOf(audioTrack))
            },
            effects = effects,
            transitions = transitions,
        )
    }

    private fun videoClip(
        id: String,
        startUs: Long,
        durationUs: Long = 2_000_000L,
        effectIds: List<String> = emptyList(),
        transitionInId: String? = null,
        transitionOutId: String? = null,
    ) = VideoClip(
        id = id, trackId = "track-1", sourceRef = source.id,
        sourceInUs = 0L, sourceOutUs = durationUs, timelineStartUs = startUs,
        effectIds = effectIds, transitionInId = transitionInId, transitionOutId = transitionOutId,
    )

    private fun clipsOf(p: EditorProject): List<VideoClip> =
        p.timeline.videoTracks.single().clips

    // execute → undo → redo yields the IDENTICAL project

    @Test
    fun `duplicate - undo - redo yields identical project`() {
        val original = videoClip("A", 1_000_000L)
        val session = EditingSession(
            project(
                listOf(original),
                effects = listOf(EffectInstance("fx1", "effect.brightness", mapOf("amount" to 0.5))),
                transitions = listOf(TransitionInstance("t1", "transition.fade")),
            )
        )
        val cmd = DuplicateClipCommand("A", idGen = IdGenerator.counting())
        session.apply(cmd)
        val afterExecute = session.project
        assertEquals(2, clipsOf(afterExecute).size)

        session.undo()
        assertEquals(1, clipsOf(session.project).size)
        session.redo()
        assertEquals(afterExecute, session.project)
    }

    @Test
    fun `undo removes exactly the duplicate and its effect copies`() {
        val original = videoClip(
            "A", 1_000_000L, effectIds = listOf("fx1"),
            transitionInId = "t1",
        )
        val before = project(
            listOf(original),
            effects = listOf(EffectInstance("fx1", "effect.brightness", mapOf("amount" to 0.5))),
            transitions = listOf(TransitionInstance("t1", "transition.fade")),
        )
        val session = EditingSession(before)
        session.apply(DuplicateClipCommand("A", idGen = IdGenerator.counting()))
        assertEquals(2, session.project.effects.size)
        assertEquals(2, session.project.transitions.size)

        session.undo()
        assertEquals(before, session.project)
    }

    // placement

    @Test
    fun `duplicate lands right after the original when the space is free`() {
        val a = videoClip("A", 1_000_000L)            // [1s, 3s)
        val out = DuplicateClipCommand("A", idGen = IdGenerator.counting()).execute(project(listOf(a)))
        val clips = clipsOf(out)
        assertEquals(2, clips.size)
        val dup = clips.single { it.id != "A" }
        assertEquals(3_000_000L, dup.timelineStartUs)
        assertEquals(2_000_000L, dup.durationOnTimelineUs)
        assertEquals("track-1", dup.trackId)
    }

    @Test
    fun `duplicate lands at the next free spot when the space is occupied`() {
        // A [0,2) B [2,4): the window right after A is occupied by B, so the
        // copy lands at 4s (B's end).
        val a = videoClip("A", 0L)
        val b = videoClip("B", 2_000_000L)
        val out = DuplicateClipCommand("A", idGen = IdGenerator.counting()).execute(project(listOf(a, b)))
        val dup = clipsOf(out).single { it.id != "A" && it.id != "B" }
        assertEquals(4_000_000L, dup.timelineStartUs)
    }

    @Test
    fun `next free spot skips several blocking clips in one pass`() {
        // A [0,2), B [1,4), C [3,5): A's end window [2,4) is covered by B/C,
        // the first free 2s window starts at 5s.
        val a = videoClip("A", 0L)
        val b = videoClip("B", 1_000_000L)
        val c = videoClip("C", 3_000_000L)
        val out = DuplicateClipCommand("A", idGen = IdGenerator.counting()).execute(project(listOf(a, b, c)))
        val dup = clipsOf(out).single { it.id !in setOf("A", "B", "C") }
        assertEquals(5_000_000L, dup.timelineStartUs)
    }

    // effects / transitions are copies, not shared

    @Test
    fun `effects are copied with fresh ids and the original stays untouched`() {
        val a = videoClip("A", 0L, effectIds = listOf("fx1"))
        val before = project(
            listOf(a),
            effects = listOf(EffectInstance("fx1", "effect.brightness", mapOf("amount" to 0.5))),
        )
        val out = DuplicateClipCommand("A", idGen = IdGenerator.counting()).execute(before)
        val dup = clipsOf(out).single { it.id != "A" }
        val dupEffectId = dup.effectIds.single()

        assertNotEquals("fx1", dupEffectId)                    // fresh id
        assertEquals("fx1", clipsOf(out).single { it.id == "A" }.effectIds.single())
        assertEquals(2, out.effects.size)                     // original + copy
        val copy = out.effects.single { it.id == dupEffectId }
        assertEquals("effect.brightness", copy.typeId)         // same config…
        assertEquals(0.5, copy.parameters["amount"]!!, 0.0)
        assertEquals("fx1", out.effects.single { it.id != copy.id }.id)
    }

    @Test
    fun `transitions are copied with fresh ids`() {
        val a = videoClip("A", 0L, transitionInId = "t1", transitionOutId = "t2")
        val before = project(
            listOf(a),
            transitions = listOf(
                TransitionInstance("t1", "transition.fade", durationUs = 400_000L),
                TransitionInstance("t2", "transition.slide"),
            ),
        )
        val out = DuplicateClipCommand("A", idGen = IdGenerator.counting()).execute(before)
        val dup = clipsOf(out).single { it.id != "A" }
        assertNotEquals("t1", dup.transitionInId)
        assertNotEquals("t2", dup.transitionOutId)
        assertEquals(4, out.transitions.size)
        // The copies carry the same configuration as the originals.
        val inCopy = out.transitions.single { it.id == dup.transitionInId }
        assertEquals("transition.fade", inCopy.typeId)
        assertEquals(400_000L, inCopy.durationUs)
    }

    @Test
    fun `missing effect references are kept as-is instead of inventing ids`() {
        // A dangling effect id (effect removed earlier) is copied verbatim —
        // the command must not fabricate effect instances.
        val a = videoClip("A", 0L, effectIds = listOf("gone"))
        val out = DuplicateClipCommand("A", idGen = IdGenerator.counting()).execute(project(listOf(a)))
        val dup = clipsOf(out).single { it.id != "A" }
        assertEquals(listOf("gone"), dup.effectIds)
        assertTrue(out.effects.isEmpty())
    }

    // everything else carries over

    @Test
    fun `transform keyframes speed volume and extras are preserved`() {
        val a = videoClip("A", 0L, durationUs = 4_000_000L).copy(
            speed = 1.5,
            volume = 0.7,
            transform = Transform(positionX = 0.25f, positionY = 0.75f, scale = 2f, rotationDegrees = 45f),
            keyframes = listOf(
                Keyframe(Keyframe.KeyframeProperty.POSITION_X, 100_000L, 0.1),
                Keyframe(Keyframe.KeyframeProperty.OPACITY, 400_000L, 0.5),
            ),
            extras = mapOf("blendMode" to kotlinx.serialization.json.JsonPrimitive("screen")),
        )
        val out = DuplicateClipCommand("A", idGen = IdGenerator.counting()).execute(project(listOf(a)))
        val dup = clipsOf(out).single { it.id != "A" }
        assertEquals(a.speed, dup.speed, 0.0)
        assertEquals(a.volume!!, dup.volume!!, 0.0)
        assertEquals(a.transform, dup.transform)
        assertEquals(a.keyframes, dup.keyframes)
        assertEquals(a.extras, dup.extras)
        assertEquals(a.sourceInUs, dup.sourceInUs)
        assertEquals(a.sourceOutUs, dup.sourceOutUs)
    }

    @Test
    fun `duplicating an audio clip keeps volume fades and mute`() {
        val audio = AudioClip(
            id = "a1", trackId = "audio-1", sourceRef = source.id,
            sourceInUs = 0L, sourceOutUs = 3_000_000L, timelineStartUs = 1_000_000L,
            volume = 0.4, fadeInUs = 100_000L, fadeOutUs = 200_000L, muted = true,
        )
        val before = project(emptyList(), audioClips = listOf(audio))
        val out = DuplicateClipCommand("a1", idGen = IdGenerator.counting()).execute(before)
        val clips = out.timeline.audioTracks.single().clips
        assertEquals(2, clips.size)
        val dup = clips.single { it.id != "a1" }
        assertEquals(4_000_000L, dup.timelineStartUs)
        assertEquals(0.4, dup.volume, 0.0)
        assertEquals(100_000L, dup.fadeInUs)
        assertEquals(200_000L, dup.fadeOutUs)
        assertTrue(dup.muted)
    }

    // ids: deterministic on redo, distinct across instances

    @Test
    fun `two different command instances never collide`() {
        val a = videoClip("A", 0L)
        val p = project(listOf(a))
        val first = DuplicateClipCommand("A").execute(p)
        val second = DuplicateClipCommand("A").execute(p)
        val firstId = clipsOf(first).single { it.id != "A" }.id
        val secondId = clipsOf(second).single { it.id != "A" }.id
        assertNotEquals(firstId, secondId)
    }

    @Test
    fun `duplicatedClipId exposes the added id for selection`() {
        val a = videoClip("A", 0L)
        val cmd = DuplicateClipCommand("A", idGen = IdGenerator.counting())
        assertNull(cmd.duplicatedClipId())                    // before execute
        val out = cmd.execute(project(listOf(a)))
        assertEquals(clipsOf(out).single { it.id != "A" }.id, cmd.duplicatedClipId())
    }

    // track locks

    @Test
    fun `track lock gate blocks duplicating a clip on a locked track`() {
        val a = videoClip("A", 0L)
        val locked = project(listOf(a), locked = true)
        assertTrue(TrackLockGate.isBlocked(DuplicateClipCommand("A"), locked))
        val free = project(listOf(a), locked = false)
        assertTrue(!TrackLockGate.isBlocked(DuplicateClipCommand("A"), free))
    }
}
