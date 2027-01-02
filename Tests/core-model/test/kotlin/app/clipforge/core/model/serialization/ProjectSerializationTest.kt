package app.clipforge.core.model.serialization

import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectSchemaVersion
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectSerializationTest {

    @Test
    fun roundTrip_preservesContentExactly() {
        val original = TestProjects.sampleProject("Round Trip")
        val raw = ProjectSerialization.serializeFile(original)
        val restored = ProjectSerialization.deserializeFile(raw)
        assertEquals(original, restored)
    }

    @Test
    fun roundTrip_preservesTimingPrecisionInMicroseconds() {
        val clip = VideoClip(
            id = "c", trackId = "t", sourceRef = "s",
            sourceInUs = 123_456_789L, sourceOutUs = 987_654_321L,
            timelineStartUs = 55_000L, speed = 1.5,
        )
        val project = TestProjects.sampleProject().let {
            it.copy(timeline = it.timeline.copy(videoTracks = listOf(VideoTrack(id = "t", clips = listOf(clip)))))
        }
        val restored = ProjectSerialization.deserializeFile(ProjectSerialization.serializeFile(project))
        val restoredClip = restored.timeline.videoTracks[0].clips[0]
        assertEquals(123_456_789L, restoredClip.sourceInUs)
        assertEquals(987_654_321L, restoredClip.sourceOutUs)
        assertEquals(55_000L, restoredClip.timelineStartUs)
        // Timeline duration = timelineStart + (out - in) / speed
        assertEquals(55_000L + (987_654_321L - 123_456_789L) / 1.5, restored.timeline.durationUs.toDouble(), 1.0)
    }

    @Test
    fun unknownFields_areIgnoredOnLoad() {
        val original = TestProjects.sampleProject()
        val raw = ProjectSerialization.serializeFile(original)
        val withExtra = raw.replaceFirst(
            "{\"formatVersion\"",
            "{\"unknownFutureField\":{\"nested\":true},\"formatVersion\""
        )
        val restored = ProjectSerialization.deserializeFile(withExtra)
        assertEquals(original.metadata, restored.metadata)
    }

    @Test
    fun newerSchema_isRejectedWithClearError() {
        val raw = ProjectSerialization.serializeFile(TestProjects.sampleProject())
        val newer = raw.replace("\"formatVersion\":3", "\"formatVersion\":99")
        try {
            ProjectSerialization.deserializeFile(newer)
            throw AssertionError("Expected ProjectVersionException")
        } catch (e: ProjectVersionException) {
            assertEquals(99, e.fileVersion)
            assertEquals(3, e.appVersion)
        }
    }

    @Test
    fun innerSchemaVersion_isMigratedEvenWhenEnvelopeIsCurrent() {
        // M8: envelope formatVersion is CURRENT (3) but the wrapped project still says
        // metadata.schemaVersion=2 → the inner version must drive the migration.
        val raw = ProjectSerialization.serializeFile(TestProjects.sampleProject())
        assertTrue(raw.contains("\"schemaVersion\":3"))
        val staleInner = raw.replace("\"schemaVersion\":3", "\"schemaVersion\":2")
        val restored = ProjectSerialization.deserializeFile(staleInner)
        assertEquals(ProjectSchemaVersion.CURRENT, restored.schemaVersion)

        // A NEWER inner schemaVersion is rejected like a newer envelope.
        val newerInner = raw.replace("\"schemaVersion\":3", "\"schemaVersion\":99")
        try {
            ProjectSerialization.deserializeFile(newerInner)
            throw AssertionError("Expected ProjectVersionException")
        } catch (e: ProjectVersionException) {
            assertEquals(99, e.fileVersion)
        }
    }

    @Test
    fun migrator_upgradesV1ToCurrent() {
        // v1 payload: project JSON without canvas (the legacy dummy shape).
        val v1 = """
            {
              "formatVersion": 1,
              "metadata": {
                "projectId": "legacy-1", "name": "Legacy",
                "createdAt": 1, "updatedAt": 2, "schemaVersion": 1
              }
            }
        """.trimIndent()
        val restored = ProjectSerialization.deserializeFile(v1)
        assertEquals("Legacy", restored.metadata.name)
        assertEquals(ProjectSchemaVersion.CURRENT, restored.schemaVersion)
        // Migration filled in the default canvas.
        assertEquals(Canvas.AspectRatio.R16_9, restored.canvas.aspectRatio)
        assertTrue(restored.timeline.videoTracks.isEmpty())
    }

    // VOLUME keyframes on AudioClip

    private fun projectWithAudioClip(
        volumeKeyframes: List<app.clipforge.core.model.project.Keyframe>?,
    ): EditorProject {
        val clip = app.clipforge.core.model.project.AudioClip(
            id = "ac", trackId = "at", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 10_000_000L,
            volumeKeyframes = volumeKeyframes,
        )
        val track = app.clipforge.core.model.project.AudioTrack(id = "at", clips = listOf(clip))
        return TestProjects.sampleProject().let {
            it.copy(timeline = it.timeline.copy(audioTracks = listOf(track)))
        }
    }

    @Test
    fun audioClip_volumeKeyframes_roundTripPreserved() {
        val keyframes = listOf(
            app.clipforge.core.model.project.Keyframe(
                app.clipforge.core.model.project.Keyframe.KeyframeProperty.VOLUME,
                1_000_000L, 0.5,
            ),
            app.clipforge.core.model.project.Keyframe(
                app.clipforge.core.model.project.Keyframe.KeyframeProperty.VOLUME,
                4_000_000L, 0.25, app.clipforge.core.model.project.Keyframe.Interpolation.EASE_IN_OUT,
            ),
        )
        val project = projectWithAudioClip(keyframes)
        val restored = ProjectSerialization.deserializeFile(ProjectSerialization.serializeFile(project))
        assertEquals(keyframes, restored.timeline.audioTracks[0].clips[0].volumeKeyframes)
    }

    @Test
    fun audioClip_volumeKeyframes_null_serializesAsNullField_andLoadsBackNull() {
        val project = projectWithAudioClip(null)
        val raw = ProjectSerialization.serializeFile(project)
        // Additive nullable field with encodeDefaults: it appears explicitly…
        assertTrue(raw.contains("\"volumeKeyframes\":null"))
        val restored = ProjectSerialization.deserializeFile(raw)
        assertEquals(null, restored.timeline.audioTracks[0].clips[0].volumeKeyframes)
        assertEquals(project, restored)
    }

    @Test
    fun legacyFile_withoutVolumeKeyfieldsField_loadsWithNoEnvelope() {
        // A pre-3.7a file has NO volumeKeyframes key at all.
        val raw = ProjectSerialization.serializeFile(projectWithAudioClip(null))
            .replace("\"volumeKeyframes\":null,", "")
            .replace(",\"volumeKeyframes\":null", "")
        val restored = ProjectSerialization.deserializeFile(raw)
        assertEquals(null, restored.timeline.audioTracks[0].clips[0].volumeKeyframes)
        // Everything else loads exactly like today.
        assertEquals(1.0, restored.timeline.audioTracks[0].clips[0].volume, 0.0)
    }
}
