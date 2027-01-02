package app.clipforge.core.model.command

import app.clipforge.core.model.animation.ClipKeyframes
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.core.model.serialization.TestProjects
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ClipForge 3.2 "PiP animation": a PiP image ([OverlayClip]) carries transform keyframes the same
 * way a video clip does — the keyframe commands, split, trim and the file format treat both alike.
 * Written during the 3.2 roadmap; execution is deferred to the verification phase.
 */
class OverlayKeyframeCommandsTest {

    private val positionX = Keyframe.KeyframeProperty.POSITION_X

    /** A 4 s slide from 0.2 to 0.8 of the canvas width. */
    private val slide =
        listOf(
            Keyframe(positionX, 0L, 0.2),
            Keyframe(positionX, 4_000_000L, 0.8, Keyframe.Interpolation.EASE_IN_OUT),
        )

    /** The sample project plus one 5 s PiP image that starts 1 s into the timeline. */
    private fun sessionWith(keyframes: List<Keyframe>? = null): EditingSession {
        val base = TestProjects.sampleProject()
        val pip =
            OverlayClip(
                id = "pip",
                trackId = "ov",
                sourceRef = "logo",
                sourceInUs = 0L,
                sourceOutUs = 5_000_000L,
                timelineStartUs = 1_000_000L,
                keyframes = keyframes,
            )
        return EditingSession(
            base.copy(
                timeline =
                    base.timeline.copy(
                        overlayTracks = listOf(OverlayTrack(id = "ov", clips = listOf(pip)))
                    )
            )
        )
    }

    private fun pipOf(project: EditorProject): OverlayClip =
        project.timeline.overlayTracks.single().clips.single().also { assertEquals("pip", it.id) }

    @Test
    fun `add keyframe lands on the PiP image only`() {
        val session = sessionWith()
        val kf = Keyframe(Keyframe.KeyframeProperty.OPACITY, 2_000_000L, 0.5)
        session.apply(AddKeyframeCommand("pip", kf))
        assertEquals(listOf(kf), pipOf(session.project).keyframes)
        // The video clip on the video track is untouched.
        val video = session.project.timeline.videoTracks.single().clips.single()
        assertNull(ClipKeyframes.raw(video))
    }

    @Test
    fun `add keyframe replaces the same time and property and undo restores both states`() {
        val session = sessionWith()
        val first = Keyframe(Keyframe.KeyframeProperty.OPACITY, 2_000_000L, 0.5)
        val second = Keyframe(Keyframe.KeyframeProperty.OPACITY, 2_000_000L, 0.9)
        session.apply(AddKeyframeCommand("pip", first))
        session.apply(AddKeyframeCommand("pip", second))
        assertEquals(listOf(second), pipOf(session.project).keyframes)
        session.undo()
        assertEquals(listOf(first), pipOf(session.project).keyframes)
        session.undo()
        assertTrue(pipOf(session.project).keyframes.isNullOrEmpty())
    }

    @Test
    fun `update keyframe edits the PiP curve and undo restores it`() {
        val session = sessionWith(slide)
        val edited = slide[1].copy(value = 0.4)
        session.apply(UpdateKeyframeCommand("pip", slide[1], edited))
        assertEquals(listOf(slide[0], edited), pipOf(session.project).keyframes)
        session.undo()
        assertEquals(slide, pipOf(session.project).keyframes)
    }

    @Test
    fun `remove keyframe deletes from the PiP image and undo puts it back`() {
        val session = sessionWith(slide)
        session.apply(RemoveKeyframeCommand("pip", slide[0]))
        assertEquals(listOf(slide[1]), pipOf(session.project).keyframes)
        session.undo()
        assertEquals(slide, pipOf(session.project).keyframes)
    }

    @Test
    fun `split partitions the PiP curve at the cut`() {
        val session = sessionWith(slide)
        // The clip starts at 1 s, so the cut at 3 s is 2 s into the clip — between the two
        // keyframes. Both halves therefore gain a boundary keyframe at the cut.
        session.apply(SplitClipCommand("pip", 3_000_000L))
        val halves =
            session.project.timeline.overlayTracks.single().clips.sortedBy { it.timelineStartUs }
        assertEquals(2, halves.size)
        assertEquals(1_000_000L, halves[0].timelineStartUs)
        assertEquals(3_000_000L, halves[1].timelineStartUs)
        val left = ClipKeyframes.of(halves[0]).filter { it.property == positionX }
        val right = ClipKeyframes.of(halves[1]).filter { it.property == positionX }
        assertEquals(listOf(0L, 2_000_000L), left.map { it.timeUs })
        assertEquals(listOf(0L, 2_000_000L), right.map { it.timeUs })
        assertEquals(0.2, left[0].value, 1e-6)
        assertEquals(0.5, left[1].value, 1e-6)
        assertEquals(left[1].value, right[0].value, 0.0)
        assertEquals(0.8, right[1].value, 1e-6)
        session.undo()
        assertEquals(slide, pipOf(session.project).keyframes)
    }

    @Test
    fun `trimming the PiP start moves its keyframes with the in-point`() {
        val session = sessionWith(slide)
        // The in-point moves 1 s later; the right edge stays, so the clip now starts at 2 s.
        session.apply(TrimClipCommand("pip", 1_000_000L, 5_000_000L))
        val pip = pipOf(session.project)
        assertEquals(2_000_000L, pip.timelineStartUs)
        // The keyframe at 0 s fell before the new in-point. The curve keeps its shape: a
        // boundary keyframe at 0 s holds the value at the cut, the end keyframe is now 3 s in.
        val keys = ClipKeyframes.of(pip).filter { it.property == positionX }
        assertEquals(listOf(0L, 3_000_000L), keys.map { it.timeUs })
        assertTrue(keys[0].value > 0.2 && keys[0].value < 0.5)
        assertEquals(0.8, keys[1].value, 1e-6)
        session.undo()
        assertEquals(slide, pipOf(session.project).keyframes)
    }

    @Test
    fun `PiP keyframes survive a file round trip`() {
        val restored =
            ProjectSerialization.deserializeFile(
                ProjectSerialization.serializeFile(sessionWith(slide).project)
            )
        assertEquals(slide, pipOf(restored).keyframes)
    }

    @Test
    fun `a PiP image without keyframes loads back without keyframes`() {
        val restored =
            ProjectSerialization.deserializeFile(
                ProjectSerialization.serializeFile(sessionWith().project)
            )
        assertNull(pipOf(restored).keyframes)
    }

    @Test
    fun `a file written before this feature loads with a static PiP image`() {
        // An older build writes no "keyframes" member on the overlay clip. Strip the member
        // from a current file to reproduce that shape.
        val root =
            ProjectSerialization.json
                .parseToJsonElement(ProjectSerialization.serializeFile(sessionWith().project))
                .jsonObject
        val project = root.getValue("project").jsonObject
        val timeline = project.getValue("timeline").jsonObject
        val track = timeline.getValue("overlayTracks").jsonArray[0].jsonObject
        val clip = track.getValue("clips").jsonArray[0].jsonObject
        assertTrue("keyframes" in clip)
        val olderClip = JsonObject(clip.filterKeys { it != "keyframes" })
        val olderTrack = JsonObject(track + ("clips" to JsonArray(listOf(olderClip))))
        val olderTimeline =
            JsonObject(timeline + ("overlayTracks" to JsonArray(listOf(olderTrack))))
        val olderProject = JsonObject(project + ("timeline" to olderTimeline))
        val olderRoot = JsonObject(root + ("project" to olderProject))
        val olderFile =
            ProjectSerialization.json.encodeToString(JsonElement.serializer(), olderRoot)

        val restored = ProjectSerialization.deserializeFile(olderFile)
        assertNull(pipOf(restored).keyframes)
    }

    @Test
    fun `an unknown PiP keyframe property is skipped instead of failing the load`() {
        val raw = ProjectSerialization.serializeFile(sessionWith(slide).project)
        val foreign = raw.replace("\"property\":\"$positionX\"", "\"property\":\"HOLOGRAM_X\"")
        assertTrue(foreign != raw)
        val restored = ProjectSerialization.deserializeFile(foreign)
        // Both keyframes named the unknown property, so the PiP image loads without a curve.
        assertTrue(pipOf(restored).keyframes.orEmpty().isEmpty())
    }
}
