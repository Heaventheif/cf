package app.clipforge.data.repository

import app.clipforge.core.model.AutoSaveState
import app.clipforge.core.model.command.SnapshotCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.storage.AtomicProjectStore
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
 * DEFECT #9 (HIGH): pending edits are lost on backgrounding or process death.
 * [RoomProjectRepository.flushPendingEdits] (ON_STOP hook) must persist the session's
 * pending edits on the REPOSITORY'S OWN scope, retry a failing save with bounded backoff,
 * and end in [AutoSaveState.ERROR] — never silently drop the edits.
 */
class RoomProjectRepositoryFlushTest {

    private fun project(id: String, name: String = "p-$id") = EditorProject(
        metadata = ProjectMetadata(projectId = id, name = name, createdAt = 1L, updatedAt = 1L),
    )

    @Test
    fun `flush persists a pending edit immediately on the repository scope`() = runTest {
        val repo = repo(failWrites = false)
        val p1 = project("p1")
        repo.createInitial(p1)
        // One unsaved edit: pending work exists (PENDING state).
        repo.edit(SnapshotCommand("edit", before = p1, after = p1.copy(metadata = p1.metadata.copy(name = "edited"))))

        repo.flushPendingEdits()
        // The repository scope and its file-IO dispatcher share this test's scheduler, so
        // advanceUntilIdle() runs the flush and its IO hop to completion deterministically.
        advanceUntilIdle()

        fun persistedName() = ProjectSerialization.deserializeFile(store.read("p1")!!).metadata.name
        assertEquals("edited", persistedName())
    }

    @Test
    fun `failed flush retries then surfaces ERROR and keeps the session`() = runTest {
        // Seed with a WORKING store first (createInitial must succeed), THEN break writes.
        val repo = repo(failWrites = false)
        val p1 = project("p1")
        repo.createInitial(p1)
        repo.edit(SnapshotCommand("edit", before = p1, after = p1.copy(metadata = p1.metadata.copy(name = "unsaved"))))
        failWrites = true
        store.writeAttempts = 0
        // Run the debounced autosave scheduled by the edit under the failing store: it makes
        // ONE failed attempt and returns to PENDING (autosave itself does not retry).
        advanceUntilIdle()
        assertEquals("debounced autosave attempt", 1, store.writeAttempts)
        val before = store.writeAttempts

        repo.flushPendingEdits()
        // The flush retry loop's backoff delays are virtual and its file writes run on the
        // same test scheduler, so one advanceUntilIdle() spends the whole bounded retry budget.
        advanceUntilIdle()

        // BOUNDED retry: the flush itself made exactly maxRetries (3) attempts, then gave up.
        assertEquals("flush attempts (before=$before)", before + 3, store.writeAttempts)
        // Persistent error state surfaced to the UI.
        assertEquals(AutoSaveState.ERROR, repo.autosaveState.value)
        // The session (and its unsaved edit) is STILL in memory — not dropped.
        assertEquals("p1", repo.activeSessionProjectId())
        assertEquals("unsaved", repo.activeSession()!!.project.metadata.name)
    }

    // Harness ------------------------------------------------------------

    private lateinit var store: FailCountingStore
    private var failWrites = false
    private lateinit var testScope: TestScope

    private fun TestScope.repo(failWrites: Boolean): RoomProjectRepository {
        this@RoomProjectRepositoryFlushTest.failWrites = failWrites
        this@RoomProjectRepositoryFlushTest.testScope = this
        val dir = kotlin.io.path.createTempDirectory("flushstore").toFile()
        store = FailCountingStore(dir, this@RoomProjectRepositoryFlushTest)
        return repoWith(store)
    }

    private fun repoStoreWrites(@Suppress("UNUSED_PARAMETER") repo: RoomProjectRepository): Int = store.writeAttempts

    private inner class FailCountingStore(dir: File, outer: RoomProjectRepositoryFlushTest) :
        app.clipforge.data.storage.AtomicProjectStore(dir) {
        var writeAttempts = 0
        private val delegate = AtomicProjectStore(File(dir, "real"))
        private val fail: () -> Boolean = { outer.failWrites }
        override fun write(projectId: String, content: String, validated: Boolean) {
            writeAttempts++
            if (fail()) throw IOException("disk full (simulated)")
            delegate.write(projectId, content)
        }
        override fun read(projectId: String): String? = delegate.read(projectId)
        override fun inspect(projectId: String): Integrity = delegate.inspect(projectId)
        override fun projectFile(projectId: String): File = delegate.projectFile(projectId)
        override fun backupFile(projectId: String): File = delegate.backupFile(projectId)
        override fun projectFilesInStoreDirectory(): List<File> = delegate.projectFilesInStoreDirectory()
    }

    private fun repoWith(store: AtomicProjectStore): RoomProjectRepository {
        val repository = RoomProjectRepository(
            context = null,
            // The REPOSITORY'S OWN scope — the one that outlives the ViewModel (defect #9).
            // Driven by the SAME test scheduler so advanceUntilIdle in the test drives it.
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() +
                    StandardTestDispatcher(testScope.testScheduler),
            ),
            overrides = RepositoryOverrides(
                store = store,
                projectDao = FakeProjectDaoFlush(),
                mediaRefDao = FakeMediaRefDaoFlush()
            ),
            // persistLocked()'s file writes hop here; keep them on the test scheduler so the
            // test is driven entirely by advanceUntilIdle() with no wall-clock polling.
            ioDispatcher = StandardTestDispatcher(testScope.testScheduler),
        )
        // The repository's init collect runs in its scope; give it a tick to subscribe.
        kotlinx.coroutines.runBlocking { repository.activeSession() }
        return repository
    }

    private class FakeProjectDaoFlush : app.clipforge.data.db.ProjectDao {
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

    private class FakeMediaRefDaoFlush : app.clipforge.data.db.MediaRefDao {
        override suspend fun upsertAll(refs: List<app.clipforge.data.db.MediaRefEntity>) = Unit
        override suspend fun upsert(ref: app.clipforge.data.db.MediaRefEntity) = Unit
        override suspend fun forProject(projectId: String): List<app.clipforge.data.db.MediaRefEntity> = emptyList()
        override suspend fun deleteForProject(projectId: String) = Unit
        override suspend fun deleteExcept(projectId: String, keep: List<String>) = Unit
        override suspend fun deleteUris(projectId: String, uris: List<String>) = Unit
    }
}
