package app.clipforge.data.repository

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectCover
import app.clipforge.core.model.project.ProjectCoverRenderer
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.data.db.MediaRefDao
import app.clipforge.data.db.MediaRefEntity
import app.clipforge.data.db.ProjectDao
import app.clipforge.data.db.ProjectEntity
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * Cover thumbnail lifecycle at the repository level, with FAKES (no Android, no Robolectric;
 * the same style as [RoomProjectRepositoryIntegrityTest]) persist() stores the REAL path once
 * the jpg exists, null otherwise;
 */
class RoomProjectRepositoryCoverTest {

    // Fakes

    private class FakeProjectDao : ProjectDao {
        val upserts = mutableListOf<ProjectEntity>()
        val thumbnailUpdates = mutableListOf<Pair<String, String?>>()
        private val rows = linkedMapOf<String, ProjectEntity>()
        private val all = MutableStateFlow<List<ProjectEntity>>(emptyList())

        override suspend fun upsert(project: ProjectEntity) {
            upserts += project
            rows[project.id] = project
            all.value = rows.values.sortedByDescending { it.updatedAt }
        }

        override suspend fun get(id: String): ProjectEntity? = rows[id]

        override suspend fun delete(id: String) {
            rows.remove(id)
            all.value = rows.values.toList()
        }

        override suspend fun rename(id: String, name: String, updatedAt: Long) {
            rows[id]?.let { rows[id] = it.copy(name = name, updatedAt = updatedAt) }
        }

        override suspend fun updateThumbnail(id: String, path: String?) {
            thumbnailUpdates += id to path
            rows[id]?.let { rows[id] = it.copy(thumbnailPath = path) }
            all.value = rows.values.toList()
        }

        override fun observeAll(): Flow<List<ProjectEntity>> = all

        override suspend fun updateCanvas(id: String, width: Int, height: Int, fps: Double, updatedAt: Long) = Unit
        override suspend fun updateDuration(id: String, durationMs: Long, lastEditedAt: Long) = Unit
        override fun observeDuration(id: String): Flow<Long?> = all.map { list ->
            list.firstOrNull { it.id == id }?.durationMs
        }
    }

    private class FakeMediaRefDao : MediaRefDao {
        override suspend fun upsertAll(refs: List<MediaRefEntity>) = Unit
        override suspend fun upsert(ref: MediaRefEntity) = Unit
        override suspend fun forProject(projectId: String): List<MediaRefEntity> = emptyList()
        override suspend fun deleteForProject(projectId: String) = Unit
        override suspend fun deleteExcept(projectId: String, keep: List<String>) = Unit
        override suspend fun deleteUris(projectId: String, uris: List<String>) = Unit
    }

    /** Fake renderer: records calls, writes the file on success. */
    private class FakeCoverRenderer : ProjectCoverRenderer {
        data class Call(val targetPath: String, val sourceUri: String, val timeUs: Long, val widthPx: Int)

        val calls = mutableListOf<Call>()
        var succeed = true
        var throwOnRender = false

        var midRender: (suspend (Call) -> Unit)? = null

        override suspend fun render(target: File, cover: ProjectCover, widthPx: Int): Boolean {
            if (throwOnRender) throw IOException("renderer down (simulated)")
            calls += Call(target.absolutePath, cover.sourceUri, cover.sourceInUs, widthPx)
            if (succeed) {
                target.parentFile?.mkdirs()
                target.writeText("jpeg-bytes")
            }
            midRender?.invoke(calls.last())
            return succeed
        }
    }

    // Fixtures

    private fun us(seconds: Long): Long = seconds * 1_000_000L

    /** Project whose first (only) video clip plays [uri] from [inUs]. */
    private fun projectWithVideo(id: String, uri: String, inUs: Long = 0L): EditorProject =
        EditorProject(
            metadata = ProjectMetadata(projectId = id, name = "p-$id", createdAt = 1L, updatedAt = 1L),
            mediaSources = MediaSources(
                videos = listOf(
                    VideoSource("src-$id", uri, "v", us(30), 1920, 1080, 30.0)
                ),
            ),
            timeline = Timeline(
                videoTracks = listOf(
                    VideoTrack(
                        id = "track-1",
                        clips = listOf(
                            VideoClip(
                                id = "clip-$id",
                                trackId = "track-1",
                                sourceRef = "src-$id",
                                sourceInUs = inUs,
                                sourceOutUs = inUs + us(5),
                            ),
                        ),
                    ),
                ),
            ),
        )

    private fun TestScope.repoWith(
        store: AtomicProjectStore,
        dao: FakeProjectDao = FakeProjectDao(),
        renderer: FakeCoverRenderer? = null,
        coversDir: File? = null,
    ): RoomProjectRepository = RoomProjectRepository(
        context = null,
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        overrides = RepositoryOverrides(
            store = store,
            projectDao = dao,
            mediaRefDao = FakeMediaRefDao(),
            coverRenderer = renderer,
            coversDir = coversDir
        ),
    )

    private fun tempStore(): AtomicProjectStore {
        val dir = File.createTempFile("clipforge-cover", null)
        dir.delete()
        dir.mkdirs()
        return AtomicProjectStore(dir)
    }

    private fun tempCoversDir(): File {
        val dir = File.createTempFile("clipforge-covers", null)
        dir.delete()
        dir.mkdirs()
        return dir
    }

    // pure path rule

    @Test
    fun `cover path rule is projects dir dot jpg`() {
        val filesDir = File("/data/user/0/app.clipforge/files")
        val dir = ProjectCovers.coversDir(filesDir)
        val file = ProjectCovers.coverFile(dir, "p-42")
        assertEquals("projects", dir.name)
        assertEquals(File("/data/user/0/app.clipforge/files/projects/p-42.jpg"), file)
        assertEquals(320, ProjectCovers.WIDTH_PX)
    }

    // persist() stores the real path

    @Test
    fun `persist writes the real cover path when the jpg exists, null otherwise`() = runTest {
        val store = tempStore()
        val dao = FakeProjectDao()
        val covers = tempCoversDir()
        val repo = repoWith(store, dao, coversDir = covers)

        // Seed p1's cover file by hand (as if a previous render succeeded).
        val p1File = ProjectCovers.coverFile(covers, "p1").apply {
            parentFile.mkdirs(); writeText("jpeg")
        }
        repo.save(projectWithVideo("p1", "content://video/a"))
        repo.save(projectWithVideo("p2", "content://video/b"))

        val p1Row = dao.upserts.last { it.id == "p1" }
        val p2Row = dao.upserts.last { it.id == "p2" }
        assertEquals(p1File.absolutePath, p1Row.thumbnailPath)
        assertNull(p2Row.thumbnailPath)                       // no file → placeholder
    }

    // regeneration on first-clip change

    @Test
    fun `save triggers one render and the row is updated asynchronously`() = runTest {
        val store = tempStore()
        val dao = FakeProjectDao()
        val covers = tempCoversDir()
        val renderer = FakeCoverRenderer()
        val repo = repoWith(store, dao, renderer, covers)

        repo.save(projectWithVideo("p1", "content://video/a", inUs = us(2)))
        advanceUntilIdle()

        assertEquals(1, renderer.calls.size)
        val call = renderer.calls.single()
        assertEquals(ProjectCovers.coverFile(covers, "p1").absolutePath, call.targetPath)
        assertEquals("content://video/a", call.sourceUri)
        assertEquals(us(2), call.timeUs)                       // frame at the in-point
        assertEquals(ProjectCovers.WIDTH_PX, call.widthPx)
        assertEquals(
            ProjectCovers.coverFile(covers, "p1").absolutePath,
            dao.thumbnailUpdates.single { it.first == "p1" }.second,
        )
    }

    @Test
    fun `cover regenerates only when the first clip source changes`() = runTest {
        val store = tempStore()
        val dao = FakeProjectDao()
        val covers = tempCoversDir()
        val renderer = FakeCoverRenderer()
        val repo = repoWith(store, dao, renderer, covers)

        repo.save(projectWithVideo("p1", "content://video/a"))
        advanceUntilIdle()
        repo.save(projectWithVideo("p1", "content://video/a"))    // same first clip
        advanceUntilIdle()
        assertEquals(1, renderer.calls.size)                      // NO churn on resave

        // A different second clip first on the timeline → new first clip.
        val changed = projectWithVideo("p1", "content://video/b")
        repo.save(changed)
        advanceUntilIdle()
        assertEquals(2, renderer.calls.size)
        assertEquals("content://video/b", renderer.calls.last().sourceUri)
    }

    @Test
    fun `no visual media means no render call`() = runTest {
        val store = tempStore()
        val dao = FakeProjectDao()
        val renderer = FakeCoverRenderer()
        val repo = repoWith(store, dao, renderer, tempCoversDir())

        repo.save(
            EditorProject(metadata = ProjectMetadata("p1", "p1", 1L, 1L))
        )
        advanceUntilIdle()
        assertTrue(renderer.calls.isEmpty())
    }

    // silent failure

    @Test
    fun `renderer failure is silent and never touches the DAO`() = runTest {
        val store = tempStore()
        val dao = FakeProjectDao()
        val renderer = FakeCoverRenderer().apply { succeed = false }
        val repo = repoWith(store, dao, renderer, tempCoversDir())

        repo.save(projectWithVideo("p1", "content://video/a"))     // must NOT throw
        advanceUntilIdle()

        assertTrue(dao.thumbnailUpdates.isEmpty())
        assertNull(dao.upserts.single().thumbnailPath)
        assertFalse(ProjectCovers.coverFile(tempCoversDir(), "p1").exists()) // placeholder stays
    }

    @Test
    fun `renderer throwing is swallowed without touching the DAO`() = runTest {
        val store = tempStore()
        val dao = FakeProjectDao()
        val renderer = FakeCoverRenderer().apply { throwOnRender = true }
        val repo = repoWith(store, dao, renderer, tempCoversDir())

        repo.save(projectWithVideo("p1", "content://video/a"))     // must NOT throw
        advanceUntilIdle()

        assertTrue(dao.thumbnailUpdates.isEmpty())
    }

    // delete cleanup

    @Test
    fun `delete removes the cover file and clears the regeneration guard`() = runTest {
        val store = tempStore()
        val dao = FakeProjectDao()
        val covers = tempCoversDir()
        val renderer = FakeCoverRenderer()
        val repo = repoWith(store, dao, renderer, covers)

        // First save renders the cover (fake renderer writes the file).
        repo.save(projectWithVideo("p1", "content://video/a"))
        advanceUntilIdle()
        val coverFile = ProjectCovers.coverFile(covers, "p1")
        assertTrue(coverFile.exists())

        repo.delete("p1")
        assertFalse(coverFile.exists())                            // jpg gone

        // The guard was cleared: a re-created same-id project re-renders.
        repo.save(projectWithVideo("p1", "content://video/a"))
        advanceUntilIdle()
        assertEquals(2, renderer.calls.size)
    }

    @Test
    fun `delete without an existing cover is a no-op`() = runTest {
        val store = tempStore()
        val dao = FakeProjectDao()
        val repo = repoWith(store, dao, coversDir = tempCoversDir())

        repo.delete("ghost")                                      // must not throw
        assertTrue(dao.thumbnailUpdates.isEmpty())
    }

    @Test
    fun `render completing after delete cleans the orphan jpg`() = runTest {
        val store = tempStore()
        val dao = FakeProjectDao()
        val covers = tempCoversDir()
        val renderer = FakeCoverRenderer()
        var repoRef: RoomProjectRepository? = null
        renderer.midRender = { _ ->
            // The project is deleted WHILE its cover is being rendered.
            repoRef?.delete("p1")
        }
        val repo = repoWith(store, dao, renderer, covers)
        repoRef = repo

        repo.save(projectWithVideo("p1", "content://video/a"))
        advanceUntilIdle()

        assertFalse(ProjectCovers.coverFile(covers, "p1").exists())  // no orphan jpg
        assertTrue(dao.thumbnailUpdates.isEmpty())                    // no update for a dead row
    }
}
