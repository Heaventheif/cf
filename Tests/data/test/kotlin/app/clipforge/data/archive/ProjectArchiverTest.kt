package app.clipforge.data.archive

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.AutoSaveState
import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.ProjectSummary
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.io.File

/**
 * Android glue coverage for [ProjectArchiver]: a real archive(export) → import round trip,
 * malformed archives, and the extraction storage budget. The ZIP core itself is covered by
 * ProjectArchiveIOTest / ProjectArchiveSecurityTest.
 */
@RunWith(RobolectricTestRunner::class)
class ProjectArchiverTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private class RecordingRepository : ProjectRepository {
        val saved = mutableListOf<EditorProject>()
        override suspend fun create(name: String) = error("not used")
        override suspend fun createInitial(project: EditorProject) = error("not used")
        override suspend fun open(projectId: String): OpenProjectResult = error("not used")
        override suspend fun save(project: EditorProject) { saved += project }
        override suspend fun delete(projectId: String) = Unit
        override suspend fun rename(projectId: String, name: String) = Unit
        override suspend fun loadSnapshot(projectId: String): EditorProject? = null
        override fun observeSummaries(): Flow<List<ProjectSummary>> = MutableStateFlow(emptyList())
        override fun activeSession(): EditingSession? = null
        override fun activeSessionProjectId(): String? = null
        override fun edit(command: EditingCommand): EditorProject? = null
        override fun undo(): EditorProject? = null
        override fun redo(): EditorProject? = null
        override suspend fun saveNow() = Unit
        override val autosaveState: StateFlow<AutoSaveState> = MutableStateFlow(AutoSaveState.IDLE)
        override fun flushPendingEdits() = Unit
    }

    private fun sourceUri(id: String): Uri =
        Uri.parse("content://app.clipforge.test/media/$id")

    private fun registerBytes(id: String, bytes: ByteArray) {
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(sourceUri(id)) {
            ByteArrayInputStream(bytes)
        }
    }

    private fun projectWithMedia(vararg ids: String): EditorProject {
        val sources = ids.mapIndexed { i, id ->
            VideoSource(
                id = id,
                uri = sourceUri(id).toString(),
                displayName = "clip-$id.mp4",
                durationUs = 2_000_000L,
                width = 1280,
                height = 720,
                fps = 30.0,
                mimeType = "video/mp4",
            )
        }
        val clips = sources.mapIndexed { i, src ->
            VideoClip(
                id = "clip-$i",
                trackId = "track-1",
                sourceRef = src.id,
                sourceOutUs = 2_000_000L,
            )
        }
        return EditorProject(
            metadata = ProjectMetadata(projectId = "p-original", name = "Original", createdAt = 1L, updatedAt = 1L),
            mediaSources = MediaSources(videos = sources),
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = clips))),
        )
    }

    private fun importedDirs(): Set<String> =
        File(context.filesDir, "imported").listFiles().orEmpty().map { it.name }.toSet()

    @Test
    fun `archive then import round trips media and re-links sources to extracted files`() = runBlocking {
        val payload = ByteArray(512) { (it % 251).toByte() }
        registerBytes("src-1", payload)
        val original = projectWithMedia("src-1")
        val archive = ByteArrayOutputStream()
        val result = ProjectArchiver(context).archive(original, archive)
        assertEquals(1, result.mediaCount)
        assertTrue(result.skipped.isEmpty())

        val repo = RecordingRepository()
        val imported = ProjectArchiver(context).import(ByteArrayInputStream(archive.toByteArray()), repo)

        assertEquals(1, repo.saved.size)
        assertEquals(imported.project, repo.saved.single())
        assertNotEquals(original.metadata.projectId, imported.project.metadata.projectId)
        assertEquals("Original (imported)", imported.project.metadata.name)
        assertTrue("carried media must not be reported missing: ${imported.missingMediaIds}", imported.missingMediaIds.isEmpty())

        val extractedUri = imported.project.mediaSources.videos.single().uri
        assertTrue("relinked uri must be a file uri: $extractedUri", extractedUri.startsWith("file://"))
        val extracted = File(Uri.parse(extractedUri).path!!)
        assertTrue("extracted media file must exist", extracted.isFile)
        assertArrayEquals(payload, extracted.readBytes())
        assertEquals(imported.project.metadata.projectId, extracted.parentFile!!.parentFile!!.name)
    }

    @Test
    fun `content uri media not carried by the archive is cleared and reported missing`() = runBlocking {
        registerBytes("src-1", byteArrayOf(1, 2, 3, 4))
        // src-2 is referenced but cannot be opened on this device — the archive skips it.
        val original = projectWithMedia("src-1", "src-2")
        val archive = ByteArrayOutputStream()
        val written = ProjectArchiver(context).archive(original, archive)
        assertEquals(1, written.mediaCount)
        assertEquals(listOf("src-2.mp4"), written.skipped)

        val repo = RecordingRepository()
        val imported = ProjectArchiver(context).import(ByteArrayInputStream(archive.toByteArray()), repo)
        val byId = imported.project.mediaSources.videos.associateBy { it.id }
        assertTrue(byId.getValue("src-1").uri.startsWith("file://"))
        assertEquals("an un-carried content uri must not survive the move", "", byId.getValue("src-2").uri)
        assertEquals(listOf("src-2"), imported.missingMediaIds)
    }

    @Test
    fun `import of a corrupt archive fails loudly and leaves no project or staging files`() = runBlocking {
        val repo = RecordingRepository()
        val before = importedDirs()
        try {
            ProjectArchiver(context).import(
                ByteArrayInputStream("this is not a zip archive".toByteArray()),
                repo,
            )
            fail("a corrupt archive must be rejected")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.isNotBlank())
        }
        assertTrue("repository must not see a rejected import", repo.saved.isEmpty())
        assertEquals("staging directory must be removed", before, importedDirs())
    }

    @Test
    fun `import of a zip whose project json is invalid fails without mutating the repository`() = runBlocking {
        val archive = ByteArrayOutputStream()
        ProjectArchiveIO.write(
            projectJson = "{not a valid project",
            media = listOf(
                ProjectArchiveIO.MediaSource("src-1.mp4") { ByteArrayInputStream(byteArrayOf(7, 8, 9)) },
            ),
            output = archive,
        )
        val repo = RecordingRepository()
        val before = importedDirs()
        try {
            ProjectArchiver(context).import(ByteArrayInputStream(archive.toByteArray()), repo)
            fail("invalid project.json must be rejected")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("project.json"))
        }
        assertTrue(repo.saved.isEmpty())
        assertEquals("extracted media of a rejected import must be cleaned up", before, importedDirs())
    }

    @Test
    fun `import rejects media exceeding the usable-space budget and cleans up`() = runBlocking {
        val payload = ByteArray(64) { 5 }
        registerBytes("src-1", payload)
        val archive = ByteArrayOutputStream()
        ProjectArchiver(context).archive(projectWithMedia("src-1"), archive)

        val repo = RecordingRepository()
        val before = importedDirs()
        // Usable space 40 bytes → budget is 90% = 36 bytes; the 64-byte entry cannot fit.
        val lowDiskArchiver = ProjectArchiver(context, usableSpace = { 40L })
        try {
            lowDiskArchiver.import(ByteArrayInputStream(archive.toByteArray()), repo)
            fail("an archive larger than the storage budget must be rejected")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue("unexpected message: ${e.message}", e.message!!.contains("Not enough storage"))
        }
        assertTrue("nothing may be committed to the repository", repo.saved.isEmpty())
        assertEquals("partial extraction must be deleted", before, importedDirs())
    }

    @Test
    fun `import succeeds when the extracted media fits inside the budget`() = runBlocking {
        val payload = ByteArray(64) { 9 }
        registerBytes("src-1", payload)
        val archive = ByteArrayOutputStream()
        ProjectArchiver(context).archive(projectWithMedia("src-1"), archive)

        val repo = RecordingRepository()
        // Usable space 80 bytes → budget 72 bytes ≥ 64-byte entry.
        val result = ProjectArchiver(context, usableSpace = { 80L })
            .import(ByteArrayInputStream(archive.toByteArray()), repo)
        assertEquals(1, repo.saved.size)
        assertTrue(result.missingMediaIds.isEmpty())
        val extracted = File(Uri.parse(result.project.mediaSources.videos.single().uri).path!!)
        assertArrayEquals(payload, extracted.readBytes())
        // Cleanup the extracted tree created by this test.
        File(context.filesDir, "imported/${result.project.metadata.projectId}").deleteRecursively()
        assertFalse(extracted.exists())
    }

    @Test
    fun `archive writes one entry per source id and skips ids that are not a plain file name`() = runBlocking {
        // The same id twice (video and image lists) and an id carrying a path separator.
        // src-1 is readable (registered); the duplicate id and the escaping id are not written.
        registerBytes("src-1", byteArrayOf(1, 2, 3))
        val project = projectWithMedia("src-1", "src-1", "../escape")
        val archive = ByteArrayOutputStream()
        val result = ProjectArchiver(context).archive(project, archive)

        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(archive.toByteArray())).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) { names += entry.name; entry = zip.nextEntry }
        }
        assertEquals(1, names.count { it.startsWith("media/") })
        assertTrue(result.skipped.contains("../escape"))
    }
}
