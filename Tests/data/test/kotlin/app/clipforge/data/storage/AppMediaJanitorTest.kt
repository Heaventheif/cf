package app.clipforge.data.storage

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.command.SetClipLutCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.repository.ProjectCovers
import java.io.File
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Only unreferenced AND old app-owned media goes; everything a saved project names, and anything fresh, stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppMediaJanitorTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val filesDir: File get() = context.filesDir
    private val cacheDir: File get() = context.cacheDir

    private fun old(file: File): File = file.apply { setLastModified(System.currentTimeMillis() - 2 * 60 * 60 * 1000L) }

    private fun write(path: String, bytes: Int = 10): File =
        File(path).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes)); old(this) }

    @Test
    fun `unreferenced old stickers and luts are deleted and referenced or fresh ones stay`() {
        val stickers = File(filesDir, "stickers")
        val luts = File(filesDir, "luts")
        val used = write(stickers.resolve("drawing-1.png").path, 100)
        val lutId = "3f2a9c1e-7b4d-4e8a-9c2f-1d5e6a7b8c9d"
        val usedLut = write(luts.resolve("$lutId.cube").path, 200)
        val orphan = write(stickers.resolve("sticker-orphan.png").path, 50)
        val orphanLut = write(luts.resolve("00000000-0000-0000-0000-000000000000.cube").path, 80)
        val fresh = File(stickers, "sticker-fresh.png").apply { writeBytes(ByteArray(30)) }

        val project = projectReferencing(used, lutId)
        File(filesDir, "${ProjectCovers.DIR_NAME}/p1.json").apply { parentFile!!.mkdirs() }
            .writeText(ProjectSerialization.serializeFile(project))

        val report = AppMediaJanitor(filesDir, cacheDir).sweep()

        assertTrue(used.exists())
        assertTrue(usedLut.exists())
        assertFalse(orphan.exists())
        assertFalse(orphanLut.exists())
        assertTrue("a freshly imported sticker is not autosaved yet", fresh.exists())
        assertEquals(2, report.deletedFiles)
        assertEquals(130L, report.freedBytes)
    }

    private fun projectReferencing(sticker: File, lutId: String): EditorProject {
        val source =
            VideoSource(
                id = "src-1",
                uri = Uri.fromFile(sticker).toString(),
                displayName = "d",
                durationUs = 1L,
                width = 1,
                height = 1,
                fps = 1.0,
                mimeType = "image/png",
            )
        val clip =
            VideoClip(
                id = "c-1",
                trackId = "t-1",
                sourceRef = "src-1",
                sourceOutUs = 1L,
                extras = mapOf(SetClipLutCommand.EXTRA_KEY to JsonPrimitive(lutId)),
            )
        return EditorProject(
            metadata = ProjectMetadata(projectId = "p1", name = "p", createdAt = 1L, updatedAt = 1L),
            mediaSources = MediaSources(videos = listOf(source)),
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "t-1", clips = listOf(clip)))),
        )
    }

    @Test
    fun `old export scratch goes and other cache files are never touched`() {
        val scratch = write(File(cacheDir, "export_mix_1.wav").path, 40)
        val freshScratch = File(cacheDir, "export_mix_2.wav").apply { writeBytes(ByteArray(40)) }
        val other = write(File(cacheDir, "waveforms.bin").path, 40)

        val report = AppMediaJanitor(filesDir, cacheDir).sweep()

        assertFalse(scratch.exists())
        assertTrue("an export in progress keeps its scratch", freshScratch.exists())
        assertTrue(other.exists())
        assertEquals(1, report.deletedFiles)
    }

    @Test
    fun `a store that cannot be read sweeps nothing from the media folders`() {
        val orphan = write(File(filesDir, "stickers/orphan.png").path, 10)
        File(filesDir, ProjectCovers.DIR_NAME).apply { mkdirs() }.resolve("broken.json").writeText("{ not a project")
        // The broken file alone must not make the sweep treat everything as unreferenced.
        AppMediaJanitor(filesDir, cacheDir).sweep()
        assertTrue(orphan.exists())
    }
}
