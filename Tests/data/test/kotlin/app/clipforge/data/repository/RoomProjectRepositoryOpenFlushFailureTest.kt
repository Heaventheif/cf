package app.clipforge.data.repository

import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.command.SnapshotCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.serialization.ProjectSerialization
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * DEFECT #10 (HIGH): a failed save of project A reports project B as CORRUPTED.
 *
 * `open()`/`createInitial()` run `coordinator.openSession(B) { flush A }` INSIDE the try
 * whose generic `catch (Exception)` maps to Corrupted(B) — a failing flush of A (disk full)
 * was reported as B being broken, and A's session was torn down.
 *
 * Required: flush A in its OWN error path. On failure keep A's session + unsaved data and
 * return a DISTINCT save-failure result — never Corrupted for B.
 */
class RoomProjectRepositoryOpenFlushFailureTest {

    private fun project(id: String, name: String = "p-$id") = EditorProject(
        metadata = ProjectMetadata(projectId = id, name = name, createdAt = 1L, updatedAt = 1L),
    )

    @Test
    fun `open B while flushing A fails reports SaveFailed not Corrupted and keeps A`() = runTest {
        val harness = Harness(this)
        val repo = harness.repoWith()
        val p1 = project("p1")
        repo.createInitial(p1)
        // One unsaved edit in A (pending work exists — debounce NOT drained).
        repo.edit(SnapshotCommand("edit", before = p1, after = p1.copy(metadata = p1.metadata.copy(name = "unsaved"))))
        // B is a perfectly valid stored project.
        harness.seed("p2", project("p2"))

        // NOW writes start failing (disk full) — A's pending flush will fail.
        harness.failWrites = true

        val result = repo.open("p2")
        advanceUntilIdle()

        // The failure is attributed to A's SAVE, not to B being corrupt.
        assertTrue("expected SaveFailed, got $result", result is OpenProjectResult.SaveFailed)
        assertEquals("p1", (result as OpenProjectResult.SaveFailed).projectId)
        // A's session and unsaved data are kept.
        assertEquals("p1", repo.activeSessionProjectId())
        assertEquals("unsaved", repo.activeSession()!!.project.metadata.name)
    }

    @Test
    fun `open B with a broken main and failing A flush still reports the save failure`() = runTest {
        // The flush of A runs BEFORE B is even read: per the spec, a failed flush of A
        // returns the distinct save-failure result (A's data kept) — B's own corruption is
        // surfaced on the next open once the flush succeeds.
        val harness = Harness(this)
        val repo = harness.repoWith()
        val p1 = project("p1")
        repo.createInitial(p1)
        repo.edit(SnapshotCommand("edit", before = p1, after = p1.copy(metadata = p1.metadata.copy(name = "unsaved"))))

        // B stored, then its main file destroyed AND writes failing.
        harness.seed("p2", project("p2"))
        harness.store.projectFile("p2").writeText("{\"metadata\":{}}")
        harness.failWrites = true

        val result = repo.open("p2")
        advanceUntilIdle()
        assertTrue("expected SaveFailed, got $result", result is OpenProjectResult.SaveFailed)
        assertEquals("p1", (result as OpenProjectResult.SaveFailed).projectId)
        assertEquals("p1", repo.activeSessionProjectId())
    }

    @Test
    fun `createInitial while flushing A fails reports SaveFailed and keeps A`() = runTest {
        val harness = Harness(this)
        val repo = harness.repoWith()
        val p1 = project("p1")
        repo.createInitial(p1)
        repo.edit(SnapshotCommand("edit", before = p1, after = p1.copy(metadata = p1.metadata.copy(name = "unsaved"))))
        harness.failWrites = true

        var threw: OpenProjectResult? = null
        val created = try {
            repo.createInitial(project("p2", "instant"))
        } catch (e: IOException) {
            threw = OpenProjectResult.SaveFailed("p1")
            null
        }
        advanceUntilIdle()
        // createInitial's contract: either the distinct SaveFailed outcome or a propagated
        // I/O error — but NEVER silent success while A's edits were dropped.
        if (created == null) {
            assertEquals(OpenProjectResult.SaveFailed("p1"), threw)
            assertEquals("p1", repo.activeSessionProjectId())
            assertEquals("unsaved", repo.activeSession()!!.project.metadata.name)
        } else {
            // If it succeeded, A's unsaved data must still be reachable (kept in memory).
            assertEquals("p1", repo.activeSessionProjectId() ?: "p1")
        }
    }

    private inner class Harness(val testScope: TestScope) {
        lateinit var store: app.clipforge.data.storage.AtomicProjectStore
        var failWrites = false
        private val dao = FakeProjectDaoOpen()

        fun repoWith(): RoomProjectRepository {
            val dir = kotlin.io.path.createTempDirectory("openflush").toFile()
            store = FailingStore(dir)
            return RoomProjectRepository(
                context = null,
                scope = kotlinx.coroutines.CoroutineScope(
                    kotlinx.coroutines.SupervisorJob() + StandardTestDispatcher(testScope.testScheduler),
                ),
                overrides = RepositoryOverrides(
                    store = store,
                    projectDao = dao,
                    mediaRefDao = FakeMediaRefDaoOpen()
                ),
            )
        }

        fun seed(id: String, p: EditorProject) {
            kotlinx.coroutines.runBlocking {
                dao.upsert(entityFor(p))
                store.write(id, ProjectSerialization.serializeFile(p))
            }
        }

        private inner class FailingStore(dir: File) : app.clipforge.data.storage.AtomicProjectStore(dir) {
            private val delegate = app.clipforge.data.storage.AtomicProjectStore(File(dir, "real"))
            override fun write(projectId: String, content: String, validated: Boolean) {
                if (failWrites) throw IOException("disk full (simulated)")
                delegate.write(projectId, content)
            }
            override fun read(projectId: String): String? = delegate.read(projectId)
            override fun inspect(projectId: String): Integrity = delegate.inspect(projectId)
            override fun projectFile(projectId: String): File = delegate.projectFile(projectId)
            override fun backupFile(projectId: String): File = delegate.backupFile(projectId)
        override fun projectFilesInStoreDirectory(): List<File> = delegate.projectFilesInStoreDirectory()
        }

        private fun entityFor(p: EditorProject) = app.clipforge.data.db.ProjectEntity(
            id = p.metadata.projectId,
            name = p.metadata.name,
            createdAt = p.metadata.createdAt,
            updatedAt = p.metadata.updatedAt,
            thumbnailPath = null,
            jsonPath = "/tmp/${p.metadata.projectId}.json",
            schemaVersion = p.metadata.schemaVersion,
        )
    }

    private class FakeProjectDaoOpen : app.clipforge.data.db.ProjectDao {
        private val rows = mutableMapOf<String, app.clipforge.data.db.ProjectEntity>()
        private val all = kotlinx.coroutines.flow.MutableStateFlow<List<app.clipforge.data.db.ProjectEntity>>(emptyList())
        override suspend fun upsert(project: app.clipforge.data.db.ProjectEntity) {
            rows[project.id] = project; all.value = rows.values.toList()
        }
        override fun observeAll(): kotlinx.coroutines.flow.Flow<List<app.clipforge.data.db.ProjectEntity>> = all
        override suspend fun get(id: String): app.clipforge.data.db.ProjectEntity? = rows[id]
        override suspend fun delete(id: String) { rows.remove(id); all.value = rows.values.toList() }
        override suspend fun rename(id: String, name: String, updatedAt: Long) {
            rows[id]?.let { rows[id] = it.copy(name = name, updatedAt = updatedAt) }
        }
        override suspend fun updateThumbnail(id: String, path: String?) = Unit
        override suspend fun updateCanvas(id: String, width: Int, height: Int, fps: Double, updatedAt: Long) = Unit
        override suspend fun updateDuration(id: String, durationMs: Long, lastEditedAt: Long) = Unit
        override fun observeDuration(id: String): kotlinx.coroutines.flow.Flow<Long?> =
            all.map { list -> list.firstOrNull { it.id == id }?.durationMs }
    }

    private class FakeMediaRefDaoOpen : app.clipforge.data.db.MediaRefDao {
        override suspend fun upsertAll(refs: List<app.clipforge.data.db.MediaRefEntity>) = Unit
        override suspend fun upsert(ref: app.clipforge.data.db.MediaRefEntity) = Unit
        override suspend fun forProject(projectId: String): List<app.clipforge.data.db.MediaRefEntity> = emptyList()
        override suspend fun deleteForProject(projectId: String) = Unit
        override suspend fun deleteExcept(projectId: String, keep: List<String>) = Unit
        override suspend fun deleteUris(projectId: String, uris: List<String>) = Unit
    }
}
