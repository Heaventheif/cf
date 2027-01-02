package app.clipforge.core.model.serialization

import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.project.VideoClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A project written by a NEWER build may carry enum names this build doesn't know. Unknown KEYS
 * already survived through `extras`; these tests pin the same rule for enum VALUES: the project
 * loads, the unknown value takes a safe default, and an unknowable keyframe is dropped rather than
 * applied to the wrong property.
 */
class ForwardCompatEnumsTest {

    private val project = TestProjects.sampleProject()

    @Test
    fun `unknown fit mode alignment and aspect fall back to their defaults`() {
        val raw =
            ProjectSerialization.serializeFile(project)
                .replace("\"fitMode\":\"FIT\"", "\"fitMode\":\"FUTURE_WARP\"")
                .replace("\"alignment\":\"CENTER\"", "\"alignment\":\"FUTURE_ALIGN\"")
                .replace("\"aspectRatio\":\"R16_9\"", "\"aspectRatio\":\"R21_9\"")

        val loaded = ProjectSerialization.deserializeFile(raw)

        assertEquals(
            Transform.FitMode.FIT,
            loaded.timeline.videoTracks[0].clips[0].transform.fitMode,
        )
        assertEquals(TextStyle.TextAlignment.CENTER, TextStyle().alignment)
        assertEquals(Canvas.AspectRatio.R16_9, loaded.canvas.aspectRatio)
        assertEquals(1920, loaded.canvas.width)
    }

    @Test
    fun `unknown easing decodes as linear`() {
        val withKeyframes =
            project.copy(
                timeline =
                    project.timeline.copy(
                        videoTracks =
                            listOf(
                                project.timeline.videoTracks[0].copy(
                                    clips =
                                        listOf(
                                            project.timeline.videoTracks[0]
                                                .clips[0]
                                                .copy(
                                                    keyframes =
                                                        listOf(
                                                            Keyframe(
                                                                Keyframe.KeyframeProperty.OPACITY,
                                                                0L,
                                                                0.0,
                                                            )
                                                        )
                                                )
                                        )
                                )
                            )
                    )
            )
        val raw =
            ProjectSerialization.serializeFile(withKeyframes)
                .replace("\"interpolation\":\"LINEAR\"", "\"interpolation\":\"BEZIER\"")

        val loaded = ProjectSerialization.deserializeFile(raw)

        val keyframes = loaded.timeline.videoTracks[0].clips[0].keyframes!!
        assertEquals(1, keyframes.size)
        assertEquals(Keyframe.Interpolation.LINEAR, keyframes[0].interpolation)
    }

    @Test
    fun `keyframes of an unknown property are dropped and the others kept`() {
        val clip =
            project.timeline.videoTracks[0]
                .clips[0]
                .copy(
                    keyframes =
                        listOf(
                            Keyframe(Keyframe.KeyframeProperty.OPACITY, 0L, 0.0),
                            Keyframe(Keyframe.KeyframeProperty.POSITION_X, 1_000_000L, 0.1),
                            Keyframe(Keyframe.KeyframeProperty.OPACITY, 2_000_000L, 1.0),
                        )
                )
        val raw =
            ProjectSerialization.serializeFile(
                    project.copy(
                        timeline =
                            project.timeline.copy(
                                videoTracks =
                                    listOf(
                                        project.timeline.videoTracks[0].copy(clips = listOf(clip))
                                    )
                            )
                    )
                )
                .replace("\"property\":\"POSITION_X\"", "\"property\":\"MESH_DEFORM\"")

        val loaded = ProjectSerialization.deserializeFile(raw)

        val keyframes = loaded.timeline.videoTracks[0].clips[0].keyframes!!
        assertEquals(listOf(0L, 2_000_000L), keyframes.map { it.timeUs })
        assertTrue(keyframes.all { it.property == Keyframe.KeyframeProperty.OPACITY })
    }

    @Test
    fun `null keyframe lists stay null and valid values round-trip unchanged`() {
        val loaded =
            ProjectSerialization.deserializeFile(ProjectSerialization.serializeFile(project))
        assertNull(loaded.timeline.videoTracks[0].clips[0].keyframes)

        val animated =
            project.timeline.videoTracks[0]
                .clips[0]
                .copy(
                    keyframes =
                        listOf(
                            Keyframe(
                                Keyframe.KeyframeProperty.SCALE,
                                500_000L,
                                1.5,
                                Keyframe.Interpolation.EASE_IN_OUT,
                            )
                        )
                )
        val text =
            TextClip(
                "t1",
                "track-1",
                text = "hi",
                style = TextStyle(alignment = TextStyle.TextAlignment.END),
            )
        val withBoth =
            project.copy(
                timeline =
                    project.timeline.copy(
                        videoTracks =
                            listOf(project.timeline.videoTracks[0].copy(clips = listOf(animated))),
                        textTracks =
                            listOf(
                                app.clipforge.core.model.project.TextTrack(
                                    "track-1",
                                    clips = listOf(text),
                                )
                            ),
                    )
            )
        val back =
            ProjectSerialization.deserializeFile(ProjectSerialization.serializeFile(withBoth))
        assertEquals(withBoth, back)
    }

    @Test
    fun `a clip without keyframes still serializes without the keyframes field`() {
        val raw = ProjectSerialization.serializeFile(project)
        val clipJson = raw.substringAfter("\"clips\":[").substringBefore("]")
        assertTrue("expected no keyframes entry in $clipJson", !clipJson.contains("\"keyframes\""))
    }

    private fun VideoClip.keyframesOrEmpty() = keyframes ?: emptyList()
}

class SchemaVersionParsingTest {
    @Test
    fun `an integral double written by a foreign tool is accepted`() {
        val raw =
            ProjectSerialization.serializeFile(TestProjects.sampleProject())
                .replace("\"formatVersion\":3", "\"formatVersion\":3.0")
        assertEquals(3, ProjectSerialization.deserializeFile(raw).schemaVersion)
    }

    @Test
    fun `fractional textual and missing versions are rejected as format errors`() {
        val raw = ProjectSerialization.serializeFile(TestProjects.sampleProject())
        for (bad in
            listOf(
                "\"formatVersion\":3.5",
                "\"formatVersion\":\"three\"",
                "\"formatVersion\":null",
            )) {
            val result = runCatching {
                ProjectSerialization.deserializeFile(raw.replace("\"formatVersion\":3", bad))
            }
            assertTrue("$bad -> $result", result.exceptionOrNull() is ProjectFormatException)
        }
    }
}
