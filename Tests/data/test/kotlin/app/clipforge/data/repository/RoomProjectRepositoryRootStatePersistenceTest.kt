package app.clipforge.data.repository

import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.command.SnapshotCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.db.MediaRefDao
import app.clipforge.data.db.MediaRefEntity
import app.clipforge.data.db.ProjectDao
import app.clipforge.data.db.ProjectEntity
import app.clipforge.data.db.UndoHistoryDao
import app.clipforge.data.db.entity.EditSnapshotEntity
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * P4.20 REGRESSION: the `chain.size < 2` (root-state) path of
 * [RoomProjectRepository.persistUndoHistory].
 *
 * The old code swallowed `clearForProject` failures with `catch (_: Exception) {}` and STILL
 * stamped `persistedUndoRevision` — so a failing clear left the stale rows on disk FOREVER
 * (every later save saw "already persisted" and never retried), and the next open()'s hash
 * gate could resurrect a history the user had already rewound past. The fix: the revision is
 * marked persisted ONLY when the clear succeeds; a failure leaves the revision dirty (the
 * next save retries), is logged, and the in-memory undo chain is untouched.
 */
class RoomProjectRepositoryRootStatePersistenceTest {

    private class FakeStore(dir: File) : AtomicProjectStore(dir) {
        private val delegate = AtomicProjectStore(File(dir, "real"))
        override fun write(projectId: String, content: String, validated: Boolean) = delegate.write(projectId, content)
        override fun read(projectId: String): String? = delegate.read(projectId)
        override fun inspect(projectId: String): Integrity = delegate.inspect(projectId)
        override fun projectFile(projectId: String): File = delegate.projectFile(projectId)
        override fun backupFile(projectId: String): File = delegate.backupFile(projectId)
        override fun projectFilesInStoreDirectory(): List<File> = delegate.projectFilesInStoreDirectory()
    }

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

    /** Fake undo DAO whose clearForProject can be made to fail on demand. */
    private class FailingClearUndoDao : UndoHistoryDao {
        val rows = mutableListOf<EditSnapshotEntity>()
        var failClear = false
        var clearsAttempted = 0
        var insertsAttempted = 0
        private var nextId = 1L

        fun forProject(projectId: String) = rows.filter { it.projectId == projectId }

        override suspend fun insert(snapshot: EditSnapshotEntity): Long {
            insertsAttempted++
            val id = nextId++
            rows += snapshot.copy(snapshotId = id)
            return id
        }

        override suspend fun newest(projectId: String, limit: Int): List<EditSnapshotEntity> =
            forProject(projectId).sortedByDescending { it.seq }.take(limit)

        override fun observeCount(projectId: String): Flow<Int> =
            MutableStateFlow(forProject(projectId).size)

        override suspend fun nextSeq(projectId: String): Long =
            (forProject(projectId).maxOfOrNull { it.seq } ?: 0L) + 1L

        override suspend fun pruneOlderThan(projectId: String, keep: Int) = Unit
        override suspend fun deleteAfter(projectId: String, seq: Long) = Unit

        override suspend fun clearForProject(projectId: String) {
            clearsAttempted++
            if (failClear) throw IOException("disk I/O error (simulated clear failure)")
            rows.removeAll { it.projectId == projectId }
        }
    }

    private fun project(id: String) = EditorProject(
        metadata = ProjectMetadata(projectId = id, name = "p-$id", createdAt = 1L, updatedAt = 1L),
    )

    private fun renameEdit(p: EditorProject, name: String) = SnapshotCommand(
        "rename to $name",
        before = p,
        after = p.copy(metadata = p.metadata.copy(name = name)),
    )

    private fun tempDir(): File {
        val f = File.createTempFile("clipforge-root-state", null)
        f.delete()
        f.mkdirs()
        return f
    }

    private fun seededRepo(dir: File, undoDao: FailingClearUndoDao): Triple<AtomicProjectStore, FakeProjectDao, RoomProjectRepository> {
        val store = FakeStore(dir)
        val dao = FakeProjectDao()
        val repo = RoomProjectRepository(
            context = null,
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined),
            overrides = RepositoryOverrides(
                store = store,
                projectDao = dao,
                mediaRefDao = FakeMediaRefDao(),
                undoHistoryDao = undoDao
            ),
        )
        val p = project("p1")
        kotlinx.coroutines.runBlocking {
            store.write("p1", ProjectSerialization.serializeFile(p))
            dao.upsert(
                ProjectEntity(
                    id = "p1", name = "p1", createdAt = 1L, updatedAt = 1L,
                    thumbnailPath = null, jsonPath = "/tmp/p1.json", schemaVersion = 3,
                )
            )
            assertTrue(repo.open("p1") is OpenProjectResult.Success)
        }
        return Triple(store, dao, repo)
    }

    @Test
    fun `root-state save clears the stale rows and marks the revision persisted`() {
        val undoDao = FailingClearUndoDao()
        val (_, _, repo) = seededRepo(tempDir(), undoDao)
        val p = project("p1")
        kotlinx.coroutines.runBlocking {
            repo.edit(renameEdit(p, "e1"))
            repo.saveNow()
            assertEquals(2, undoDao.forProject("p1").size)

            // Undo back to the ROOT state: chain.size < 2 → the stale row must be cleared…
            repo.undo()
            repo.saveNow()
            assertTrue(undoDao.forProject("p1").isEmpty())

            // …and the revision IS marked persisted: a SECOND no-change save does not re-clear.
            val clearsBefore = undoDao.clearsAttempted
            repo.saveNow()
            assertEquals(clearsBefore, undoDao.clearsAttempted)
        }
    }

    @Test
    fun `a failing clear does NOT mark the revision persisted - the next save retries`() {
        val undoDao = FailingClearUndoDao()
        val (_, _, repo) = seededRepo(tempDir(), undoDao)
        val p = project("p1")
        kotlinx.coroutines.runBlocking {
            repo.edit(renameEdit(p, "e1"))
            repo.saveNow()
            assertEquals(2, undoDao.forProject("p1").size)

            // The clear now fails AND the save lands on the root state (chain.size < 2).
            undoDao.failClear = true
            repo.undo()
            repo.saveNow()
            // The stale row SURVIVED (the clear failed)…
            assertEquals(2, undoDao.forProject("p1").size)
            // …but the revision stayed dirty: the next save re-attempts the clear.
            undoDao.failClear = false
            repo.saveNow()
            assertTrue(undoDao.forProject("p1").isEmpty())
            assertTrue(undoDao.clearsAttempted >= 2)
        }
    }

    @Test
    fun `a failing clear keeps the in-memory undo chain working`() {
        val undoDao = FailingClearUndoDao()
        val (_, _, repo) = seededRepo(tempDir(), undoDao)
        val p = project("p1")
        kotlinx.coroutines.runBlocking {
            repo.edit(renameEdit(p, "e1"))
            undoDao.failClear = true
            repo.undo()
            repo.saveNow()   // root state; the clear fails and is logged, never crashes

            // The in-memory session is untouched by the DB failure:
            assertFalse(repo.activeSession()!!.canUndo)
            assertEquals("p-p1", repo.activeSession()!!.project.metadata.name)
            // Redo still works (the history itself was preserved in memory):
            assertTrue(repo.activeSession()!!.canRedo)
            repo.redo()
            assertEquals("e1", repo.activeSession()!!.project.metadata.name)
        }
    }

    @Test
    fun `empty history from a fresh session writes nothing and never throws`() {
        val undoDao = FailingClearUndoDao()
        val (_, _, repo) = seededRepo(tempDir(), undoDao)
        kotlinx.coroutines.runBlocking {
            // No edits at all: the session starts at the root state; a save must clear (no-op)
            // and persist cleanly, and a second save is a no-op.
            repo.saveNow()
            assertTrue(undoDao.forProject("p1").isEmpty())
            val clearsBefore = undoDao.clearsAttempted
            repo.saveNow()
            assertEquals(clearsBefore, undoDao.clearsAttempted)
        }
    }

    @Test
    fun `a single-entry chain after a failing clear is retried as a full rewrite`() {
        // Mixed case: the clear fails while the chain is still ≥ 2 states — the whole write
        // (clear + inserts) fails, nothing partial lands, and the next save rewrites all rows.
        val undoDao = FailingClearUndoDao()
        val (_, _, repo) = seededRepo(tempDir(), undoDao)
        val p = project("p1")
        kotlinx.coroutines.runBlocking {
            undoDao.failClear = true
            repo.edit(renameEdit(p, "e1"))
            repo.saveNow()
            // Nothing landed and nothing was lost — the next successful save writes the FULL chain.
            assertTrue(undoDao.forProject("p1").isEmpty())
            undoDao.failClear = false
            repo.edit(renameEdit(p.copy(metadata = p.metadata.copy(name = "e1")), "e2"))
            repo.saveNow()
            assertEquals(3, undoDao.forProject("p1").size)
        }
    }
}
