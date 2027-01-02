package app.clipforge.core.model.command

import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.VideoSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The standalone-session seam Home creation goes through before the repository sees anything. */
class InitialProjectSetupTest {

    private fun videoSource(pid: String) = VideoSource(
        id = "src-${pid.take(8)}",
        uri = "content://media/video1",
        displayName = "video1.mp4",
        durationUs = 9_000_000L,
        width = 1080,
        height = 1920,
        fps = 30.0,
        rotationDegrees = 0,
        hasAudio = true,
        mimeType = "video/mp4",
    )

    private fun imageSource(pid: String) = ImageSource(
        id = "img-${pid.take(8)}",
        uri = "content://media/pic1",
        displayName = "pic1.jpg",
        width = 4000,
        height = 3000,
        mimeType = "image/jpeg",
    )

    @Test
    fun `video setup builds the project - first clip imported, canvas defaulted`() {
        val setup = InitialProjectSetup(newProjectId = { "videopro" }, clock = { 42L })

        val project = setup.build("My Movie") { fresh ->
            listOf(AddVideoClipCommand(videoSource(fresh.metadata.projectId)))
        }

        assertEquals("My Movie", project.metadata.name)
        assertEquals("videopro", project.metadata.projectId)
        assertEquals(42L, project.metadata.createdAt)
        assertEquals(42L, project.metadata.updatedAt)
        // First clip imported on track-1 …
        val track = project.timeline.videoTracks.single()
        assertEquals("track-1", track.id)
        assertEquals(1, track.clips.size)
        assertEquals("src-videopro", track.clips.single().sourceRef)
        assertEquals(1, project.mediaSources.videos.size)
        // … and the canvas defaults from that first clip (Instant Project Creation).
        assertEquals(1080, project.canvas.width)
        assertEquals(1920, project.canvas.height)
    }

    @Test
    fun `image setup applies both commands - clip imported, canvas chosen`() {
        val setup = InitialProjectSetup(newProjectId = { "imagepro" }, clock = { 7L })

        val project = setup.build("Photo Project") { fresh ->
            // Canvas = the image, long side capped at 1920 — same rule as Home.
            val scale = minOf(1f, 1920f / maxOf(4000, 3000))
            listOf(
                AddImageClipCommand(imageSource(fresh.metadata.projectId)),
                SetCanvasSizeCommand((4000 * scale).toInt(), (3000 * scale).toInt()),
            )
        }

        assertEquals("imagepro", project.metadata.projectId)
        // The picture became the first clip …
        assertEquals("img-imagepro", project.timeline.videoTracks.single().clips.single().sourceRef)
        assertEquals(1, project.mediaSources.images.size)
        // … and the canvas was chosen from it (capped to 1920 on the long side).
        assertTrue(project.canvasChosen)
        assertEquals(1920, project.canvas.width)
        assertEquals(1440, project.canvas.height)
    }

    @Test
    fun `two builds never share a project id`() {
        val ids = mutableSetOf<String>()
        repeat(5) {
            val project = InitialProjectSetup().build("p$it") { emptyList() }
            ids += project.metadata.projectId
        }
        assertEquals(5, ids.size)
    }

    @Test
    fun `a setup that fails midway propagates - no project escapes the build`() {
        val setup = InitialProjectSetup()
        try {
            setup.build("boom") { fresh ->
                // First command builds fine, the SECOND step fails midway —
                // exactly the shape of a creation failure (probe/read error).
                listOf(AddImageClipCommand(imageSource(fresh.metadata.projectId)))
                    .also { throw IllegalStateException("creation failed midway") }
            }
            fail("build must propagate a midway setup failure")
        } catch (expected: IllegalStateException) {
            assertEquals("creation failed midway", expected.message)
        }
    }
}
