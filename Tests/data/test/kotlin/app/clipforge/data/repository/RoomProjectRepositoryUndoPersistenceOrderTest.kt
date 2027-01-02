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
 * Area B regression: [RoomProjectRepository.persistUndoHistory] marks the revision persisted
 * ONLY after the DB writes succeed — a failing DAO leaves the revision dirty so the next save
 * retries, and the clear+insert replacement never leaves a partial chain behind.
 */
class RoomProjectRepositoryUndoPersistenceOrderTest {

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

    /**
     * Fake undo DAO with an INJECTABLE failure: [failOnInsert] makes every insert after the
     * clear throw — exactly the partial-persistence window the fix must survive.
     */
    private class FailingUndoHistoryDao : UndoHistoryDao {
        val rows = mutableListOf<EditSnapshotEntity>()
        var failOnInsert = false
        var insertsAttempted = 0
        private var nextId = 1L

        fun forProject(projectId: String) = rows.filter { it.projectId == projectId }

        override suspend fun insert(snapshot: EditSnapshotEntity): Long {
            insertsAttempted++
            if (failOnInsert) throw IOException("disk I/O error (simulated)")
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
        val f = File.createTempFile("clipforge-undo-order", null)
        f.delete()
        f.mkdirs()
        return f
    }

    @Test
    fun `failed persistence leaves no rows and the next save retries`() {
        val dir = tempDir()
        val store = FakeStore(dir)
        val dao = FakeProjectDao()
        val undoDao = FailingUndoHistoryDao()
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

            // First edit: the snapshot persistence FAILS mid-way (insert throws after clear).
            undoDao.failOnInsert = true
            repo.edit(renameEdit(p, "e1"))
            repo.saveNow()
            assertTrue("no partial chain after a failed persist", undoDao.forProject("p1").isEmpty())

            // Retry after the failure (revision stayed dirty): the chain lands COMPLETE.
            undoDao.failOnInsert = false
            repo.saveNow()
            assertEquals(2, undoDao.forProject("p1").size)
            assertTrue("undo works after the retried persist", repo.activeSession()!!.canUndo)
            repo.undo()
            assertEquals("p-p1", repo.activeSession()!!.project.metadata.name)
        }
    }

    @Test
    fun `failed persistence is not remembered as persisted - subsequent saves still attempt`() {
        val dir = tempDir()
        val store = FakeStore(dir)
        val dao = FakeProjectDao()
        val undoDao = FailingUndoHistoryDao()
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
            repo.open("p1")

            // EVERY snapshot write fails…
            undoDao.failOnInsert = true
            repo.edit(renameEdit(p, "e1"))
            repo.saveNow()
            repo.edit(renameEdit(p.copy(metadata = p.metadata.copy(name = "e1")), "e2"))
            repo.saveNow()

            // …so the DAO saw attempts from BOTH saves (the revision was never marked
            // persisted — a stale "already done" flag would have suppressed the retry).
            assertTrue(undoDao.insertsAttempted >= 2)
            assertTrue(undoDao.forProject("p1").isEmpty())
        }
    }

    @Test
    fun `successful persistence still writes exactly the full chain`() {
        val dir = tempDir()
        val store = FakeStore(dir)
        val dao = FakeProjectDao()
        val undoDao = FailingUndoHistoryDao()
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
            repo.open("p1")

            repo.edit(renameEdit(p, "e1"))
            repo.edit(renameEdit(p.copy(metadata = p.metadata.copy(name = "e1")), "e2"))
            repo.saveNow()
            assertEquals(3, undoDao.forProject("p1").size)

            // An UNCHANGED save does not rewrite the chain (the revision is marked persisted).
            val insertsBefore = undoDao.insertsAttempted
            repo.saveNow()
            assertEquals(insertsBefore, undoDao.insertsAttempted)
        }
    }
}
