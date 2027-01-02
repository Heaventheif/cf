package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2.7: overlay (image-layer) clips are first-class command targets — `SetVideoClipExtraCommand`
 * and `SetTransitionCommand` (blend/mask/chroma, transitions) update `overlayTracks` with exact
 * undo, and `TrackLockGate` blocks edits on locked/hidden overlay tracks.
 */
class OverlayTracksCommandSupportTest {

    private fun overlayProject(locked: Boolean = false, hidden: Boolean = false): EditorProject {
        val overlay = OverlayClip(
            id = "ov-1", trackId = "overlay-1", sourceRef = "img-1",
            sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 0L,
        )
        val video = VideoClip(
            id = "vc-1", trackId = "track-1", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 0L,
        )
        return EditorProject(
            metadata = ProjectMetadata(projectId = "p", name = "p", createdAt = 1L, updatedAt = 1L),
            mediaSources = MediaSources(
                images = listOf(ImageSource(id = "img-1", uri = "content://img/1", displayName = "logo.png", width = 512, height = 512)),
                videos = listOf(
                    app.clipforge.core.model.project.VideoSource(
                        id = "src-1", uri = "content://video/1", displayName = "v.mp4",
                        durationUs = 5_000_000L, width = 1920, height = 1080, fps = 30.0, hasAudio = false,
                    ),
                ),
            ),
            timeline = Timeline(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(video))),
                overlayTracks = listOf(
                    OverlayTrack(id = "overlay-1", clips = listOf(overlay), locked = locked, hidden = hidden),
                ),
            ),
        )
    }

    // ───────────────────── SetVideoClipExtraCommand on overlay clips ─────────────────────

    @Test
    fun `blend mode extras apply to overlay clips`() {
        val session = EditingSession(overlayProject())
        val value = buildJsonObject { put("mode", JsonPrimitive("screen")) }

        session.apply(SetVideoClipExtraCommand("ov-1", "blendMode", value))

        val overlay = session.project.timeline.overlayTracks[0].clips.single()
        assertEquals(value, overlay.extras["blendMode"])
    }

    @Test
    fun `chroma key extras apply to overlay clips and undo exactly`() {
        val session = EditingSession(overlayProject())
        val before = session.project
        val value = buildJsonObject {
            put("hue", JsonPrimitive(120))
            put("tolerance", JsonPrimitive(0.35))
        }
        session.apply(SetVideoClipExtraCommand("ov-1", "chromaKey", value))
        assertEquals(value, session.project.timeline.overlayTracks[0].clips.single().extras["chromaKey"])

        session.undo()
        assertEquals(before, session.project)
    }

    @Test
    fun `removing an extra from an overlay clip clears it`() {
        val session = EditingSession(overlayProject())
        session.apply(SetVideoClipExtraCommand("ov-1", "mask", buildJsonObject { put("shape", JsonPrimitive("rect")) }))
        session.apply(SetVideoClipExtraCommand("ov-1", "mask", null))
        val overlay = session.project.timeline.overlayTracks[0].clips.single()
        assertNull(overlay.extras["mask"])
    }

    @Test
    fun `video clip extras still work alongside the overlay pass`() {
        val session = EditingSession(overlayProject())
        session.apply(SetVideoClipExtraCommand("vc-1", "blendMode", JsonPrimitive("multiply")))
        assertEquals(
            JsonPrimitive("multiply"),
            session.project.timeline.videoTracks[0].clips.single().extras["blendMode"],
        )
        // And the overlay clip was NOT touched by a video-clip edit:
        assertTrue(session.project.timeline.overlayTracks[0].clips.single().extras.isEmpty())
    }

    // ───────────────────── SetTransitionCommand on overlay clips ─────────────────────

    @Test
    fun `transitions apply to overlay clips`() {
        val session = EditingSession(overlayProject())
        val tr = TransitionInstance(id = "tr-1", typeId = "transition.fade")

        session.apply(SetTransitionCommand("ov-1", tr, isIncoming = true))

        val overlay = session.project.timeline.overlayTracks[0].clips.single()
        assertEquals("tr-1", overlay.transitionInId)
        assertTrue(session.project.transitions.any { it.id == "tr-1" })
    }

    @Test
    fun `overlay transition removal deletes the unreferenced record and undo restores it`() {
        val session = EditingSession(overlayProject())
        val tr = TransitionInstance(id = "tr-1", typeId = "transition.fade")
        session.apply(SetTransitionCommand("ov-1", tr, isIncoming = true))
        val afterSet = session.project

        session.apply(SetTransitionCommand("ov-1", null, isIncoming = true))

        val overlay = session.project.timeline.overlayTracks[0].clips.single()
        assertNull(overlay.transitionInId)
        assertTrue(session.project.transitions.none { it.id == "tr-1" })   // record dropped

        session.undo()
        assertEquals(afterSet, session.project)
    }

    @Test
    fun `a transition shared by video AND overlay clips is kept when only one clears it`() {
        val session = EditingSession(overlayProject())
        val tr = TransitionInstance(id = "tr-shared", typeId = "transition.fade")
        session.apply(SetTransitionCommand("ov-1", tr, isIncoming = true))
        session.apply(SetTransitionCommand("vc-1", tr, isIncoming = true))

        session.apply(SetTransitionCommand("ov-1", null, isIncoming = true))

        // Still referenced by the video clip: the record survives.
        assertTrue(session.project.transitions.any { it.id == "tr-shared" })
        assertNull(session.project.timeline.overlayTracks[0].clips.single().transitionInId)
    }

    // ───────────────────── TrackLockGate on overlay tracks ─────────────────────

    @Test
    fun `TrackLockGate blocks extra edits on a locked overlay track`() {
        val locked = overlayProject(locked = true)
        assertTrue(
            TrackLockGate.isBlocked(SetVideoClipExtraCommand("ov-1", "blendMode", JsonPrimitive("x")), locked),
        )
    }

    @Test
    fun `TrackLockGate blocks transitions on a hidden overlay track`() {
        val hidden = overlayProject(hidden = true)
        val tr = TransitionInstance(id = "tr-1", typeId = "transition.fade")
        assertTrue(TrackLockGate.isBlocked(SetTransitionCommand("ov-1", tr, isIncoming = true), hidden))
    }

    @Test
    fun `TrackLockGate allows overlay edits on an unlocked visible track`() {
        val open = overlayProject()
        assertEquals(
            false,
            TrackLockGate.isBlocked(
                SetVideoClipExtraCommand("ov-1", "blendMode", JsonPrimitive("x")), open,
            ),
        )
    }

    @Test
    fun `TrackLockGate blocks split and trim on a locked overlay track`() {
        val locked = overlayProject(locked = true)
        assertTrue(TrackLockGate.isBlocked(SplitClipCommand("ov-1", 1_000_000L), locked))
        assertTrue(TrackLockGate.isBlocked(TrimClipCommand("ov-1", 500_000L, 4_000_000L), locked))
    }
}
