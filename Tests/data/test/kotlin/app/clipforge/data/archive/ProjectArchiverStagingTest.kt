package app.clipforge.data.archive

import android.content.Context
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
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.serialization.ProjectSerialization
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ClipForge 3.2 Phase 1: the import staging tree of [ProjectArchiver] — early project validation,
 * cancellation, an uncancelled commit, Unicode ids, and the sweep of imports that died with the
 * process.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProjectArchiverStagingTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private open class RecordingRepository : ProjectRepository {
        val saved = mutableListOf<EditorProject>()

        override suspend fun create(name: String) = error("not used")

        override suspend fun createInitial(project: EditorProject) = error("not used")

        override suspend fun open(projectId: String): OpenProjectResult = error("not used")

        override suspend fun save(project: EditorProject) {
            saved += project
        }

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

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, bytes) ->
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun projectJson(sourceIds: List<String>, schemaVersion: Int? = null): String {
        val sources = sourceIds.mapIndexed { i, id ->
            VideoSource(
                id = id,
                uri = "content://app.clipforge.test/media/$i",
                displayName = "clip.mp4",
                durationUs = 1_000_000L,
                width = 640,
                height = 480,
                fps = 30.0,
                mimeType = "video/mp4",
            )
        }
        val project =
            EditorProject(
                metadata =
                    ProjectMetadata(
                        projectId = "p-original",
                        name = "Original",
                        createdAt = 1L,
                        updatedAt = 1L,
                    ),
                mediaSources = MediaSources(videos = sources),
                timeline = Timeline(),
            )
        val json = ProjectSerialization.serialize(project)
        return if (schemaVersion == null) json
        else
            json.replaceFirst(
                "\"schemaVersion\":\\d+".toRegex(),
                "\"schemaVersion\":$schemaVersion",
            )
    }

    private fun importedRoot(): File = File(context.filesDir, "imported").also { it.mkdirs() }

    private fun importedDirs(): Set<String> =
        importedRoot().listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.toSet()

    private fun stagingMarkerExists(): Boolean =
        importedRoot().listFiles().orEmpty().any { File(it, ".importing").exists() }

    @Test
    fun `an invalid project json is refused and nothing stays in the import area`() = runBlocking {
        val repo = RecordingRepository()
        val archive =
            zip(
                "project.json" to "{not json".toByteArray(),
                "media/clip-1.mp4" to ByteArray(64 * 1024),
            )
        val thrown = runCatching {
            ProjectArchiver(context).import(ByteArrayInputStream(archive), repo)
        }.exceptionOrNull()
        assertTrue(
            "expected ArchiveException, got $thrown",
            thrown is ProjectArchiveIO.ArchiveException,
        )
        assertEquals(0, repo.saved.size)
        assertTrue(importedDirs().isEmpty())
    }

    @Test
    fun `a project from a newer app version names the reason`() = runBlocking {
        val repo = RecordingRepository()
        val archive =
            zip("project.json" to projectJson(emptyList(), schemaVersion = 99_999).toByteArray())
        val thrown = runCatching {
            ProjectArchiver(context).import(ByteArrayInputStream(archive), repo)
        }.exceptionOrNull()
        assertTrue(thrown is ProjectArchiveIO.ArchiveException)
        assertTrue(
            (thrown as ProjectArchiveIO.ArchiveException)
                .message!!
                .contains("newer ClipForge version")
        )
        assertTrue(importedDirs().isEmpty())
    }

    @Test
    fun `a cancelled import stops before extracting and leaves no staging tree`() = runBlocking {
        val repo = RecordingRepository()
        val job = Job().apply { cancel() }
        val archive =
            zip(
                "project.json" to projectJson(listOf("clip-1")).toByteArray(),
                "media/clip-1.mp4" to ByteArray(256 * 1024),
            )
        val thrown = runCatching {
            withContext(job) {
                ProjectArchiver(context).import(ByteArrayInputStream(archive), repo)
            }
        }
            .exceptionOrNull()
        assertTrue("expected CancellationException, got $thrown", thrown is CancellationException)
        assertEquals(0, repo.saved.size)
        assertTrue(importedDirs().isEmpty())
    }

    @Test
    fun `a successful import removes its staging marker and keeps the media`() = runBlocking {
        val repo = RecordingRepository()
        val payload = ByteArray(4096) { (it % 97).toByte() }
        val archive =
            zip(
                "project.json" to projectJson(listOf("clip-1")).toByteArray(),
                "media/clip-1.mp4" to payload,
            )
        val result = ProjectArchiver(context).import(ByteArrayInputStream(archive), repo)
        assertTrue(result.missingMediaIds.isEmpty())
        assertEquals(1, importedDirs().size)
        assertTrue(!stagingMarkerExists())
        val relinked = repo.saved.single().mediaSources.videos.single().uri
        assertTrue(relinked.startsWith("file://"))
        val extracted = File(android.net.Uri.parse(relinked).path!!)
        assertTrue(extracted.isFile)
        assertTrue(extracted.readBytes().contentEquals(payload))
    }

    @Test
    fun `a repository that refuses the commit gets no media tree`() = runBlocking {
        val refusing =
            object : RecordingRepository() {
                override suspend fun save(project: EditorProject) =
                    throw java.io.IOException("disk full")
            }
        val archive =
            zip(
                "project.json" to projectJson(listOf("clip-1")).toByteArray(),
                "media/clip-1.mp4" to ByteArray(2048),
            )
        val thrown = runCatching {
            ProjectArchiver(context).import(ByteArrayInputStream(archive), refusing)
        }.exceptionOrNull()
        assertTrue("expected the repository failure, got $thrown", thrown is java.io.IOException)
        assertTrue(importedDirs().isEmpty())
    }

    @Test
    fun `an entry name stored in decomposed unicode still matches its source id`() = runBlocking {
        val repo = RecordingRepository()
        val decomposed = "caf" + 'e' + "\u0301" + ".mp4" // NFD
        val composed = "caf\u00e9" // NFC, as the project JSON stores it
        val archive =
            zip(
                "project.json" to projectJson(listOf(composed)).toByteArray(),
                "media/$decomposed" to ByteArray(512) { 3 },
            )
        val result = ProjectArchiver(context).import(ByteArrayInputStream(archive), repo)
        assertTrue("the decomposed entry must relink its source", result.missingMediaIds.isEmpty())
        assertTrue(repo.saved.single().mediaSources.videos.single().uri.startsWith("file://"))
    }

    @Test
    fun `a staging tree left by a dead process is swept, a live one is kept`() = runBlocking {
        val root = importedRoot()
        val abandoned = File(root, "abandoned").apply { mkdirs() }
        File(abandoned, ".importing").writeText("")
        File(abandoned, "media").mkdirs()
        File(File(abandoned, "media"), "a.mp4").writeBytes(ByteArray(64))
        val live = File(root, "live").apply { mkdirs() }
        File(live, "media").mkdirs()
        File(File(live, "media"), "b.mp4").writeBytes(ByteArray(64))
        val downloaded = File(root, "project-1").apply { mkdirs() }
        File(downloaded, "link.mp4").writeBytes(ByteArray(64))

        ProjectArchiver(context).purgeAbandonedImports()

        assertTrue(!abandoned.exists())
        assertTrue(File(File(live, "media"), "b.mp4").isFile)
        assertTrue(File(downloaded, "link.mp4").isFile)
    }

    @Test
    fun `the next import also sweeps the abandoned trees`() = runBlocking {
        val root = importedRoot()
        File(File(root, "abandoned").apply { mkdirs() }, ".importing").writeText("")
        val repo = RecordingRepository()
        val archive = zip("project.json" to projectJson(emptyList()).toByteArray())
        try {
            ProjectArchiver(context).import(ByteArrayInputStream(archive), repo)
        } catch (e: ProjectArchiveIO.ArchiveException) {
            fail("a project without media must import: ${e.message}")
        }
        assertTrue(!File(root, "abandoned").exists())
    }
}
