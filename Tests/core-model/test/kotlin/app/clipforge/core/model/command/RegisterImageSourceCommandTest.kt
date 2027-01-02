package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** RegisterImageSourceCommand: register once, undo only while nothing references the image. */
class RegisterImageSourceCommandTest {

    private val image = ImageSource("img1", "file:///tmp/a.png", "a.png", 100, 200)

    private fun project(timeline: Timeline = Timeline()): EditorProject =
        EditorProject(metadata = ProjectMetadata("p1", "test", 0L, 0L), timeline = timeline)

    @Test
    fun `execute adds the source once and is idempotent`() {
        val once = RegisterImageSourceCommand(image).execute(project())
        assertEquals(listOf(image), once.mediaSources.images)
        val twice = RegisterImageSourceCommand(image).execute(once)
        assertEquals(once, twice)
    }

    @Test
    fun `undo removes an unreferenced source`() {
        val registered = RegisterImageSourceCommand(image).execute(project())
        val undone = RegisterImageSourceCommand(image).undo(registered)
        assertTrue(undone.mediaSources.images.isEmpty())
    }

    @Test
    fun `undo keeps the source while an overlay clip uses it`() {
        val overlay = OverlayClip("o1", "track-o", sourceRef = "img1")
        val withOverlay =
            project(
                Timeline(overlayTracks = listOf(OverlayTrack("track-o", clips = listOf(overlay))))
            )
        val registered = RegisterImageSourceCommand(image).execute(withOverlay)

        val undone = RegisterImageSourceCommand(image).undo(registered)

        assertEquals(listOf(image), undone.mediaSources.images)
    }

    @Test
    fun `undo keeps the source while a clip extras cutout backdrop names it`() {
        val extras =
            mapOf(
                "backgroundRemoval" to
                    JsonObject(mapOf("backgroundSourceId" to JsonPrimitive("img1")))
            )
        val clip = VideoClip("v1", "track-v", "src1", extras = extras)
        val withClip =
            project(Timeline(videoTracks = listOf(VideoTrack("track-v", clips = listOf(clip)))))
        val registered = RegisterImageSourceCommand(image).execute(withClip)

        val undone = RegisterImageSourceCommand(image).undo(registered)

        assertEquals(listOf(image), undone.mediaSources.images)
    }

    @Test
    fun `undo keeps the source while a video clip sourceRef names it`() {
        val clip = VideoClip("v1", "track-v", sourceRef = "img1")
        val withClip =
            project(Timeline(videoTracks = listOf(VideoTrack("track-v", clips = listOf(clip)))))
        val registered = RegisterImageSourceCommand(image).execute(withClip)

        assertSame(registered, RegisterImageSourceCommand(image).undo(registered))
    }
}
