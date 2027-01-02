package app.clipforge.core.model.command

import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Transition REMOVAL must really remove — the clip's reference becomes null and the transition
 * record disappears once unused.
 */
class TransitionRemovalTest {

    private fun clipIdOf(p: EditorProject) = p.timeline.videoTracks[0].clips[0].id

    @Test
    fun `remove transition clears reference and deletes record`() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = clipIdOf(session.project)
        session.apply(SetTransitionCommand(clipId, TransitionInstance("t1", "transition.fade"), isIncoming = false))
        assertEquals(1, session.project.transitions.size)

        session.apply(SetTransitionCommand(clipId, null, isIncoming = false))
        val clip = session.project.timeline.videoTracks[0].clips[0]
        assertNull("reference must be null after removal", clip.transitionOutId)
        assertNull(clip.transitionInId)
        assertTrue("no empty record may remain", session.project.transitions.isEmpty())
    }

    @Test
    fun `undo of removal restores transition`() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = clipIdOf(session.project)
        session.apply(SetTransitionCommand(clipId, TransitionInstance("t1", "transition.zoom"), isIncoming = true))
        session.apply(SetTransitionCommand(clipId, null, isIncoming = true))
        session.undo()
        assertEquals("t1", session.project.timeline.videoTracks[0].clips[0].transitionInId)
        assertEquals(1, session.project.transitions.size)
        assertEquals("transition.zoom", session.project.transitions[0].typeId)
    }

    @Test
    fun `remove on clip without transition is a no-op`() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = clipIdOf(session.project)
        session.apply(SetTransitionCommand(clipId, null, isIncoming = false))
        assertTrue(session.project.transitions.isEmpty())
        assertNull(session.project.timeline.videoTracks[0].clips[0].transitionOutId)
    }

    @Test
    fun `shared transition record survives removal by one clip only`() {
        // Two clips sharing one transition record: removing it from one clip
        // must NOT delete the record the other clip still uses.
        val base = TestProjects.sampleProject()
        val clip1 = base.timeline.videoTracks[0].clips[0]
        val clip2 = clip1.copy(id = "clip-2", timelineStartUs = 10_000_000L)
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    base.timeline.videoTracks[0].copy(clips = listOf(clip1, clip2)),
                ),
            ),
            transitions = listOf(TransitionInstance("shared", "transition.fade")),
        )
        val session = EditingSession(project)
        // Point both clips at the shared record.
        session.reset(
            project.copy(
                timeline = project.timeline.copy(
                    videoTracks = listOf(
                        project.timeline.videoTracks[0].copy(
                            clips = listOf(
                                clip1.copy(transitionOutId = "shared"),
                                clip2.copy(transitionOutId = "shared"),
                            ),
                        ),
                    ),
                ),
            )
        )
        session.apply(SetTransitionCommand(clip1.id, null, isIncoming = false))
        assertNull(session.project.timeline.videoTracks[0].clips[0].transitionOutId)
        assertEquals("shared", session.project.timeline.videoTracks[0].clips[1].transitionOutId)
        assertTrue(
            "record must survive while another clip uses it",
            session.project.transitions.any { it.id == "shared" },
        )

        // Removing from the second clip too deletes the now-orphaned record.
        session.apply(SetTransitionCommand(clip2.id, null, isIncoming = false))
        assertTrue(session.project.transitions.isEmpty())
    }

    @Test
    fun `legacy empty records are purged`() {
        val base = TestProjects.sampleProject()
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    base.timeline.videoTracks[0].copy(
                        clips = listOf(
                            base.timeline.videoTracks[0].clips[0].copy(transitionOutId = ""),
                        ),
                    ),
                ),
            ),
            transitions = listOf(TransitionInstance("", "")),
        )
        val session = EditingSession(project)
        // Any transition command on this project purges the legacy garbage.
        session.apply(SetTransitionCommand(clipIdOf(project), null, isIncoming = false))
        assertTrue(session.project.transitions.isEmpty())
        assertNull(session.project.timeline.videoTracks[0].clips[0].transitionOutId)
    }

    @Test
    fun `removal round-trips through serialization`() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = clipIdOf(session.project)
        session.apply(SetTransitionCommand(clipId, TransitionInstance("t1", "transition.fade"), isIncoming = false))
        session.apply(SetTransitionCommand(clipId, null, isIncoming = false))
        val restored = app.clipforge.core.model.serialization.ProjectSerialization.deserializeFile(
            app.clipforge.core.model.serialization.ProjectSerialization.serializeFile(session.project)
        )
        assertNull(restored.timeline.videoTracks[0].clips[0].transitionOutId)
        assertTrue(restored.transitions.isEmpty())
    }
}

/**
 * /4.5: overlay clips are first-class timeline citizens — created by AddOverlayClipCommand,
 * movable, splittable, ripple-deletable, undoable.
 */
class OverlayClipCommandTest {

    private fun projectWithOverlay(): EditorProject {
        val base = TestProjects.sampleProject()
        return base.copy(
            mediaSources = base.mediaSources.copy(
                images = listOf(
                    app.clipforge.core.model.project.ImageSource(
                        id = "img-1", uri = "content://x", displayName = "logo.png",
                        width = 512, height = 512,
                    ),
                ),
            ),
            timeline = base.timeline.copy(
                overlayTracks = listOf(
                    OverlayTrack(
                        id = "overlay-1",
                        clips = listOf(
                            OverlayClip(
                                id = "ov-1", trackId = "overlay-1", sourceRef = "img-1",
                                timelineStartUs = 1_000_000L, sourceOutUs = 4_000_000L,
                            ),
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `add overlay clip creates track and clip`() {
        val session = EditingSession(TestProjects.sampleProject())
        session.apply(
            AddOverlayClipCommand(
                app.clipforge.core.model.project.ImageSource(
                    id = "img-9", uri = "content://y", displayName = "b.png", width = 10, height = 10,
                ),
                timelineStartUs = 2_000_000L,
            )
        )
        val overlays = session.project.timeline.overlayTracks
        assertEquals(1, overlays.size)
        assertEquals(1, overlays[0].clips.size)
        assertEquals(2_000_000L, overlays[0].clips[0].timelineStartUs)
        // Undo removes clip AND source.
        session.undo()
        assertTrue(session.project.timeline.overlayTracks.all { it.clips.isEmpty() })
        assertTrue(session.project.mediaSources.images.isEmpty())
    }

    @Test
    fun `move and ripple-delete work on overlay clips`() {
        val session = EditingSession(projectWithOverlay())
        session.apply(MoveClipCommand("ov-1", 5_000_000L))
        assertEquals(5_000_000L, session.project.timeline.overlayTracks[0].clips[0].timelineStartUs)
        session.undo()
        assertEquals(1_000_000L, session.project.timeline.overlayTracks[0].clips[0].timelineStartUs)

        session.apply(RippleDeleteClipCommand("ov-1"))
        assertTrue(session.project.timeline.overlayTracks[0].clips.isEmpty())
        session.undo()
        assertEquals(1, session.project.timeline.overlayTracks[0].clips.size)
    }

    @Test
    fun `split works on overlay clips`() {
        val session = EditingSession(projectWithOverlay())
        session.apply(SplitClipCommand("ov-1", 2_000_000L))
        val clips = session.project.timeline.overlayTracks[0].clips
        assertEquals(2, clips.size)
        assertTrue(clips.any { it.id == "ov-1~2000000" })
    }

    @Test
    fun `overlay timeline duration is included`() {
        // An overlay ending later than the video extends the timeline.
        val project = projectWithOverlay().let {
            it.copy(
                timeline = it.timeline.copy(
                    overlayTracks = listOf(
                        it.timeline.overlayTracks[0].copy(
                            clips = listOf(
                                it.timeline.overlayTracks[0].clips[0].copy(
                                    timelineStartUs = 9_000_000L, sourceOutUs = 9_000_000L,
                                ),
                            ),
                        ),
                    ),
                ),
            )
        }
        assertTrue(project.timeline.durationUs > 10_000_000L)
    }
}

/** /4.7: effect parameter schema + enable/reorder commands. */
class EffectEditingCommandsTest {

    @Test
    fun `setEffectEnabled toggles and undoes`() {
        val base = TestProjects.sampleProject()
        val fx = EffectInstance(id = "fx-1", typeId = "effect.blur", parameters = mapOf("intensity" to 0.5))
        val project = base.copy(
            effects = listOf(fx),
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    base.timeline.videoTracks[0].copy(
                        clips = listOf(base.timeline.videoTracks[0].clips[0].copy(effectIds = listOf("fx-1"))),
                    ),
                ),
            ),
        )
        val session = EditingSession(project)
        session.apply(SetEffectEnabledCommand("fx-1", false))
        assertEquals(false, session.project.effects[0].enabled)
        session.undo()
        assertEquals(true, session.project.effects[0].enabled)
    }

    @Test
    fun `reorder swaps adjacent effect ids on the clip`() {
        val base = TestProjects.sampleProject()
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    base.timeline.videoTracks[0].copy(
                        clips = listOf(
                            base.timeline.videoTracks[0].clips[0].copy(
                                effectIds = listOf("fx-1", "fx-2", "fx-3"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val session = EditingSession(project)
        session.apply(ReorderEffectCommand("fx-2", session.project.timeline.videoTracks[0].clips[0].id, up = false))
        assertEquals(
            listOf("fx-1", "fx-3", "fx-2"),
            session.project.timeline.videoTracks[0].clips[0].effectIds,
        )
        session.undo()
        assertEquals(
            listOf("fx-1", "fx-2", "fx-3"),
            session.project.timeline.videoTracks[0].clips[0].effectIds,
        )
        // No-op at the ends.
        session.apply(ReorderEffectCommand("fx-1", session.project.timeline.videoTracks[0].clips[0].id, up = true))
        assertEquals(
            listOf("fx-1", "fx-2", "fx-3"),
            session.project.timeline.videoTracks[0].clips[0].effectIds,
        )
    }

    @Test
    fun `schema resolves intensity with legacy amount fallback`() {
        val modern = EffectInstance(id = "a", typeId = "effect.blur", parameters = mapOf("intensity" to 0.7))
        val legacy = EffectInstance(id = "b", typeId = "effect.blur", parameters = mapOf("amount" to 0.4))
        val none = EffectInstance(id = "c", typeId = "effect.blur")
        assertEquals(0.7, app.clipforge.core.model.feature.EffectParameterSchema.intensityOf(modern), 1e-9)
        assertEquals(0.4, app.clipforge.core.model.feature.EffectParameterSchema.intensityOf(legacy), 1e-9)
        assertEquals(0.0, app.clipforge.core.model.feature.EffectParameterSchema.intensityOf(none), 1e-9)
    }

    @Test
    fun `schema defaults exist for every known effect`() {
        listOf(
            "effect.brightness", "effect.contrast", "effect.saturation",
            "effect.temperature", "effect.tint", "effect.blur",
            "effect.sharpen", "effect.vignette", "effect.colorgrade",
        ).forEach { id ->
            assertTrue("defaults for $id", app.clipforge.core.model.feature.EffectParameterSchema.defaultsFor(id).isNotEmpty())
        }
    }
}
