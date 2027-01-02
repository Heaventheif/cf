package app.clipforge.core.model.command

import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimationCommandsTest {

    private fun clipIdOf(s: EditingSession) = s.project.timeline.videoTracks[0].clips[0].id

    @Test
    fun addKeyframe_thenReplaceSameTime_undo() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = clipIdOf(session)
        val kf = Keyframe(Keyframe.KeyframeProperty.OPACITY, 2_000_000L, 0.0)
        session.apply(AddKeyframeCommand(clipId, kf))
        assertEquals(1, session.project.timeline.videoTracks[0].clips[0].keyframes!!.size)

        // Same time+property → replaces.
        val kf2 = Keyframe(Keyframe.KeyframeProperty.OPACITY, 2_000_000L, 0.5)
        session.apply(AddKeyframeCommand(clipId, kf2))
        val kfs = session.project.timeline.videoTracks[0].clips[0].keyframes!!
        assertEquals(1, kfs.size)
        assertEquals(0.5, kfs[0].value, 0.001)

        session.undo()
        assertEquals(0.0, session.project.timeline.videoTracks[0].clips[0].keyframes!![0].value, 0.001)
        session.undo()
        assertTrue(session.project.timeline.videoTracks[0].clips[0].keyframes.isNullOrEmpty())
    }

    @Test
    fun removeKeyframe_undoRestores() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = clipIdOf(session)
        val kf = Keyframe(Keyframe.KeyframeProperty.SCALE, 1_000_000L, 2.0)
        session.apply(AddKeyframeCommand(clipId, kf))
        session.apply(RemoveKeyframeCommand(clipId, kf))
        assertTrue(session.project.timeline.videoTracks[0].clips[0].keyframes.isNullOrEmpty())
        session.undo()
        assertEquals(1, session.project.timeline.videoTracks[0].clips[0].keyframes!!.size)
    }

    @Test
    fun setTransition_inAndOut_undo() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = clipIdOf(session)
        val t = TransitionInstance(id = "t1", typeId = "transition.fade")
        session.apply(SetTransitionCommand(clipId, t, isIncoming = true))
        assertEquals("t1", session.project.timeline.videoTracks[0].clips[0].transitionInId)
        assertEquals(1, session.project.transitions.size)
        session.undo()
        assertTrue(session.project.transitions.isEmpty())
        assertTrue(session.project.timeline.videoTracks[0].clips[0].transitionInId == null)
    }

    @Test
    fun keyframesAndTransitions_roundTrip() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = clipIdOf(session)
        session.apply(AddKeyframeCommand(clipId,
            Keyframe(Keyframe.KeyframeProperty.POSITION_X, 0L, 0.0)))
        session.apply(AddKeyframeCommand(clipId,
            Keyframe(Keyframe.KeyframeProperty.POSITION_X, 5_000_000L, 1.0,
                Keyframe.Interpolation.EASE_IN_OUT)))
        session.apply(SetTransitionCommand(clipId,
            TransitionInstance(id = "t1", typeId = "transition.zoom", durationUs = 800_000L),
            isIncoming = false))
        val restored = ProjectSerialization.deserializeFile(
            ProjectSerialization.serializeFile(session.project))
        val clip = restored.timeline.videoTracks[0].clips[0]
        assertEquals(2, clip.keyframes!!.size)
        assertEquals(Keyframe.Interpolation.EASE_IN_OUT, clip.keyframes[1].interpolation)
        assertEquals("t1", clip.transitionOutId)
        assertEquals(1, restored.transitions.size)
        assertEquals("transition.zoom", restored.transitions[0].typeId)
    }
}

class SchemaV3MigrationTest {

    @Test
    fun v2File_opensInV3_withoutLoss() {
        // A v2 file (an older format): no keyframes field, version 2.
        val v2Json = """
            {
              "formatVersion": 2,
              "project": {
                "metadata": {
                  "projectId": "p2", "name": "Phase 1 Project",
                  "createdAt": 1, "updatedAt": 2, "schemaVersion": 2
                },
                "timeline": {
                  "videoTracks": [
                    { "id": "track-1", "name": "Video", "clips": [
                      { "id": "clip-1", "trackId": "track-1", "sourceRef": "src-1",
                        "sourceInUs": 0, "sourceOutUs": 5000000, "timelineStartUs": 0,
                        "speed": 1.0, "transform": {}, "effectIds": [] }
                    ], "locked": false, "hidden": false }
                  ]
                }
              }
            }
        """.trimIndent()
        val restored = ProjectSerialization.deserializeFile(v2Json)
        assertEquals(3, restored.schemaVersion)   // migrated
        assertEquals("Phase 1 Project", restored.metadata.name)
        val clip = restored.timeline.videoTracks[0].clips[0]
        assertEquals(5_000_000L, clip.sourceOutUs)
        assertTrue("v2 clips have no keyframes — must stay null/empty",
            clip.keyframes.isNullOrEmpty())
        // Re-saving produces a valid v3 file.
        val saved = ProjectSerialization.serializeFile(restored)
        assertTrue(saved.contains("\"schemaVersion\":3"))
    }

    @Test
    fun v1File_stillMigratesThroughV2ToV3() {
        val v1Json = """
            {
              "formatVersion": 1,
              "metadata": { "projectId": "p1", "name": "Legacy",
                "createdAt": 1, "updatedAt": 1, "schemaVersion": 1 }
            }
        """.trimIndent()
        val restored = ProjectSerialization.deserializeFile(v1Json)
        assertEquals(3, restored.schemaVersion)
    }

    @Test
    fun newerThanV3_rejected() {
        val current = ProjectSerialization.serializeFile(TestProjects.sampleProject())
        val future = current.replace("\"formatVersion\":3", "\"formatVersion\":4")
        try {
            ProjectSerialization.deserializeFile(future)
            throw AssertionError("expected rejection")
        } catch (e: app.clipforge.core.model.serialization.ProjectVersionException) {
            assertEquals(4, e.fileVersion)
        }
    }
}
