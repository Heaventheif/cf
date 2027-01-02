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
import app.clipforge.core.model.serialization.ProjectSerialization
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The archive as a trust boundary: an archive (or a project file) only carries words, so a
 * `file://` uri it names is read only from this app's own storage, a source the archive did not
 * carry is never re-linked to a foreign file, and ambiguous media entries are refused.
 */
@RunWith(RobolectricTestRunner::class)
class ProjectArchiverTrustBoundaryTest {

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

    private fun projectWith(uri: String): EditorProject {
        val source =
            VideoSource(
                id = "src-1",
                uri = uri,
                displayName = "clip.bin",
                durationUs = 2_000_000L,
                width = 1280,
                height = 720,
                fps = 30.0,
                mimeType = "video/mp4",
            )
        return EditorProject(
            metadata = ProjectMetadata(projectId = "p", name = "p", createdAt = 1L, updatedAt = 1L),
            mediaSources = MediaSources(videos = listOf(source)),
            timeline =
                Timeline(
                    videoTracks =
                        listOf(
                            VideoTrack(
                                id = "track-1",
                                clips = listOf(VideoClip(id = "clip-1", trackId = "track-1", sourceRef = "src-1", sourceOutUs = 2_000_000L)),
                            ),
                        ),
                ),
        )
    }

    /** An archive with [project] and media entries of the given names and payloads. */
    private fun archiveOf(project: EditorProject, vararg media: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ProjectArchiveIO.write(
            ProjectSerialization.serialize(project),
            media.map { (name, bytes) -> ProjectArchiveIO.MediaSource(name) { ByteArrayInputStream(bytes) } },
            out,
        )
        return out.toByteArray()
    }

    private fun importedDirs(): Set<String> =
        File(context.filesDir, "imported").listFiles().orEmpty().map { it.name }.toSet()

    // Export: what may be read

    @Test
    fun `a file uri outside the app's own storage is never copied into an archive`() = runBlocking {
        val secret = File(context.filesDir.parentFile, "databases/clipforge.db").apply { parentFile!!.mkdirs() }
        secret.writeText("PRIVATE DATABASE BYTES")
        try {
            val out = ByteArrayOutputStream()
            val result = ProjectArchiver(context).archive(projectWith(Uri.fromFile(secret).toString()), out)
            assertEquals(0, result.mediaCount)
            assertEquals(listOf("src-1"), result.skipped)
            assertFalse(String(out.toByteArray(), Charsets.ISO_8859_1).contains("PRIVATE DATABASE BYTES"))
        } finally {
            secret.deleteRecursively()
        }
    }

    @Test
    fun `a file uri inside the files or cache directory is archived`() = runBlocking {
        val inFiles = File(context.filesDir, "stickers/drawing.png").apply { parentFile!!.mkdirs() }
        inFiles.writeBytes(byteArrayOf(1, 2, 3))
        val inCache = File(context.cacheDir, "export_mix.wav").apply { parentFile!!.mkdirs() }
        inCache.writeBytes(byteArrayOf(9, 8))
        try {
            for (file in listOf(inFiles, inCache)) {
                val out = ByteArrayOutputStream()
                val result = ProjectArchiver(context).archive(projectWith(Uri.fromFile(file).toString()), out)
                assertEquals(file.path, 1, result.mediaCount)
                assertTrue(result.skipped.isEmpty())
                assertArrayEquals(file.readBytes(), ZipBytes(out).bytesOf("media/src-1.mp4"))
            }
        } finally {
            inFiles.deleteRecursively()
            inCache.deleteRecursively()
        }
    }

    @Test
    fun `a source that is neither content nor an app file is skipped on export`() = runBlocking {
        for (uri in listOf("https://media.example/clip.mp4", "file:///sdcard/DCIM/clip.mp4", "", "not a uri")) {
            val out = ByteArrayOutputStream()
            val result = ProjectArchiver(context).archive(projectWith(uri), out)
            assertEquals(uri, 0, result.mediaCount)
            assertEquals(uri, listOf("src-1"), result.skipped)
        }
    }

    /** Reads the entries of a zip written by [ProjectArchiveIO.write]. */
    private class ZipBytes(out: ByteArrayOutputStream) {
        private val entries = mutableMapOf<String, ByteArray>()

        init {
            java.util.zip.ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    entries[entry.name] = zip.readBytes()
                    entry = zip.nextEntry
                }
            }
        }

        fun bytesOf(name: String): ByteArray = entries.getValue(name)
    }

    // Import: what a carried project may claim

    @Test
    fun `a source the archive did not carry is missing whatever its old uri said`() = runBlocking {
        val foreign = projectWith("file:///data/data/app.clipforge/databases/clipforge.db")
        val archive = archiveOf(foreign)
        val repo = RecordingRepository()
        val imported = ProjectArchiver(context).import(ByteArrayInputStream(archive), repo)
        assertEquals("", imported.project.mediaSources.videos.single().uri)
        assertEquals(listOf("src-1"), imported.missingMediaIds)
        File(context.filesDir, "imported/${imported.project.metadata.projectId}").deleteRecursively()
        Unit
    }

    @Test
    fun `a source whose entry the archive carries points at the extracted file`() = runBlocking {
        val payload = ByteArray(32) { 7 }
        val archive = archiveOf(projectWith("file:///data/data/app.clipforge/databases/clipforge.db"), "src-1.mp4" to payload)
        val repo = RecordingRepository()
        val imported = ProjectArchiver(context).import(ByteArrayInputStream(archive), repo)
        val uri = imported.project.mediaSources.videos.single().uri
        assertTrue(uri, uri.startsWith("file://"))
        assertArrayEquals(payload, File(Uri.parse(uri).path!!).readBytes())
        assertTrue(imported.missingMediaIds.isEmpty())
        File(context.filesDir, "imported/${imported.project.metadata.projectId}").deleteRecursively()
        Unit
    }

    @Test
    fun `two media entries for one source id are refused and nothing is kept`() = runBlocking {
        for (names in listOf(listOf("src-1.mp4", "src-1.png"))) {
            val archive = archiveOf(projectWith(""), *(names.map { it to ByteArray(4) }.toTypedArray()))
            val repo = RecordingRepository()
            val before = importedDirs()
            try {
                ProjectArchiver(context).import(ByteArrayInputStream(archive), repo)
                fail("an archive with two entries for one id must be refused: $names")
            } catch (e: ProjectArchiveIO.ArchiveException) {
                assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("Duplicate media entry"))
            }
            assertTrue(repo.saved.isEmpty())
            assertEquals(before, importedDirs())
        }
    }

    @Test
    fun `entry names that differ only by unicode normalization are one id`() = runBlocking {
        val composed = "src-1-caf\u00e9.mp4"
        val decomposed = "src-1-cafe\u0301.mp4"
        val archive = archiveOf(projectWith(""), composed to ByteArray(4), decomposed to ByteArray(4))
        val repo = RecordingRepository()
        try {
            ProjectArchiver(context).import(ByteArrayInputStream(archive), repo)
            fail("an archive with two spellings of one id must be refused")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("Duplicate media entry"))
        }
        assertTrue(repo.saved.isEmpty())
    }

    @Test
    fun `a media entry whose id starts with a dot is refused`() = runBlocking {
        val archive = archiveOf(projectWith(""), ".hidden.mp4" to ByteArray(4))
        val repo = RecordingRepository()
        val before = importedDirs()
        try {
            ProjectArchiver(context).import(ByteArrayInputStream(archive), repo)
            fail("a hidden-file entry name must be refused")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("Unsafe media entry name"))
        }
        assertTrue(repo.saved.isEmpty())
        assertEquals(before, importedDirs())
    }

    @Test
    fun `an unreadable free-space figure still imports a small archive`() = runBlocking {
        val archive = archiveOf(projectWith(""), "src-1.mp4" to ByteArray(64))
        val repo = RecordingRepository()
        val result = ProjectArchiver(context, usableSpace = { 0L }).import(ByteArrayInputStream(archive), repo)
        assertEquals(1, repo.saved.size)
        assertTrue(result.missingMediaIds.isEmpty())
        File(context.filesDir, "imported/${result.project.metadata.projectId}").deleteRecursively()
        Unit
    }
}
