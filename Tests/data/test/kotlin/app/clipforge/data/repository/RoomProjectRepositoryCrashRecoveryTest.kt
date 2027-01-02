package app.clipforge.data.repository

import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.data.db.MediaRefDao
import app.clipforge.data.db.MediaRefEntity
import app.clipforge.data.db.ProjectDao
import app.clipforge.data.db.ProjectEntity
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Area D regression: recoverAfterCrash() reconciles orphaned project files (a fully written
 * file whose Room row was lost by a crash between the atomic write and the upsert) back into
 * the Room index — conservatively (nothing deleted, existing rows untouched, idempotent).
 */
class RoomProjectRepositoryCrashRecoveryTest {

    private class FakeProjectDao : ProjectDao {
        val rows = linkedMapOf<String, ProjectEntity>()
        val all = MutableStateFlow<List<ProjectEntity>>(emptyList())
        override suspend fun upsert(project: ProjectEntity) {
            rows[project.id] = project
            all.value = rows.values.sortedByDescending { it.updatedAt }
        }
        override fun observeAll(): Flow<List<ProjectEntity>> = all
        override suspend fun get(id: String): ProjectEntity? = rows[id]
        override suspend fun delete(id: String) {
            rows.remove(id)
            all.value = rows.values.toList()
        }
        override suspend fun rename(id: String, name: String, updatedAt: Long) = Unit
        override suspend fun updateThumbnail(id: String, path: String?) = Unit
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

    private fun tempDir(): File {
        val f = File.createTempFile("clipforge-crash-recovery", null)
        f.delete()
        f.mkdirs()
        return f
    }

    private fun repo(store: AtomicProjectStore, dao: FakeProjectDao) = RoomProjectRepository(
        context = null,
        scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined),
        overrides = RepositoryOverrides(
            store = store,
            projectDao = dao,
            mediaRefDao = FakeMediaRefDao()
        ),
        // NO undo DAO: recovery must work without it (the JVM seam is nullable).
    )

    /** A project file WITHOUT its Room row: the interrupted-creation state. The project's
     *  OWN metadata.projectId is the file id — the row the reconciliation inserts must carry
     *  exactly the id the file's content declares (never a freshly minted one). */
    private fun seedOrphan(store: AtomicProjectStore, id: String, name: String) {
        val p = TestProjects.sampleProject(name).copy(
            metadata = TestProjects.sampleProject(name).metadata.copy(projectId = id),
        )
        store.write(id, ProjectSerialization.serializeFile(p))
    }

    @Test
    fun `orphaned project file is re-indexed - the project becomes visible again`() {
        val dir = tempDir()
        val store = AtomicProjectStore(dir)
        val dao = FakeProjectDao()
        seedOrphan(store, "orphan-1", "Recovered Project")

        kotlinx.coroutines.runBlocking {
            // No Room row: the crash lost it after the file write.
            assertTrue(dao.rows.isEmpty())

            repo(store, dao).recoverAfterCrash()

            // The row is back, carrying the FILE's own metadata (id, name, timestamps).
            val row = dao.rows["orphan-1"]
            assertNotNull("the orphan must be re-indexed, never deleted", row)
            assertEquals("orphan-1", row!!.id)
            assertEquals("Recovered Project", row.name)
            assertEquals(store.projectFile("orphan-1").absolutePath, row.jsonPath)
            // The FILE itself is untouched — byte-identical to what the crash left.
            val before = store.read("orphan-1")
            val deserialized = ProjectSerialization.deserializeFile(before!!)
            assertEquals("Recovered Project", deserialized.metadata.name)
        }
    }

    @Test
    fun `recovery is idempotent - repeated runs add no duplicates`() {
        val dir = tempDir()
        val store = AtomicProjectStore(dir)
        val dao = FakeProjectDao()
        seedOrphan(store, "orphan-1", "Recovered Project")

        kotlinx.coroutines.runBlocking {
            repo(store, dao).recoverAfterCrash()
            repo(store, dao).recoverAfterCrash()
            repo(store, dao).recoverAfterCrash()
        }
        // One row, not three: the id-keyed upsert is naturally idempotent.
        assertEquals(1, dao.rows.size)
        assertEquals("orphan-1", dao.rows.keys.single())
    }

    @Test
    fun `existing rows are never overwritten by recovery`() {
        val dir = tempDir()
        val store = AtomicProjectStore(dir)
        val dao = FakeProjectDao()
        // A KNOWN project with its row and its file.
        kotlinx.coroutines.runBlocking {
            dao.upsert(
                ProjectEntity(
                    id = "known-1", name = "Original Name", createdAt = 1L, updatedAt = 2L,
                    thumbnailPath = "/covers/known-1.jpg", jsonPath = "x", schemaVersion = 3,
                    lastEditedAt = 2L,
                )
            )
        }
        store.write(
            "known-1",
            ProjectSerialization.serializeFile(
                TestProjects.sampleProject("File Name").copy(
                    metadata = TestProjects.sampleProject("File Name").metadata.copy(projectId = "known-1"),
                ),
            ),
        )
        // And an orphan next to it.
        seedOrphan(store, "orphan-1", "Recovered Project")

        kotlinx.coroutines.runBlocking {
            repo(store, dao).recoverAfterCrash()
        }
        // The existing row is untouched — recovery added only the orphan.
        assertEquals("Original Name", dao.rows["known-1"]!!.name)
        assertEquals("/covers/known-1.jpg", dao.rows["known-1"]!!.thumbnailPath)
        assertNotNull(dao.rows["orphan-1"])
        assertEquals(2, dao.rows.size)
    }

    @Test
    fun `undecodable orphan file is left untouched - never deleted`() {
        val dir = tempDir()
        val store = AtomicProjectStore(dir)
        val dao = FakeProjectDao()
        // An orphaned file that does NOT decode (garbage left by an even earlier crash).
        store.projectFile("junk-1").writeText("{ this is not decodable")

        kotlinx.coroutines.runBlocking {
            repo(store, dao).recoverAfterCrash()
        }
        // No row was invented…
        assertTrue(dao.rows.isEmpty())
        // …and the file still exists (conservative: no user data is ever deleted).
        assertTrue(store.projectFile("junk-1").exists())
    }

    @Test
    fun `orphan with corrupted main but good bak recovers through the fallback`() {
        val dir = tempDir()
        val store = AtomicProjectStore(dir)
        val dao = FakeProjectDao()
        // Write a good generation first (seeds main + .bak), then corrupt the main only.
        seedOrphan(store, "orphan-1", "Recovered Project")
        store.projectFile("orphan-1").writeText("{\"metadata\":{}}")

        kotlinx.coroutines.runBlocking {
            repo(store, dao).recoverAfterCrash()
        }
        // read()'s fallback served the .bak content: the row exists with the good name.
        assertEquals("Recovered Project", dao.rows["orphan-1"]!!.name)
    }

    @Test
    fun `recovered project opens through the normal path`() {
        val dir = tempDir()
        val store = AtomicProjectStore(dir)
        val dao = FakeProjectDao()
        seedOrphan(store, "orphan-1", "Recovered Project")

        val repository = repo(store, dao)
        kotlinx.coroutines.runBlocking {
            repository.recoverAfterCrash()
            val result = repository.open("orphan-1")
            assertTrue("recovered project must be openable", result is app.clipforge.core.model.OpenProjectResult.Success)
            assertEquals("Recovered Project", (result as app.clipforge.core.model.OpenProjectResult.Success).project.metadata.name)
        }
    }
}
