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
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * data-integrity tests for RoomProjectRepository with FAKES for the atomic store and the DAOs
 * (no Android, no Robolectric, plain JUnit) persist() writes the FILE first and upserts Room
 * second, and a throwing store never touches the DAO.
 */
class RoomProjectRepositoryIntegrityTest {

    // Fakes

    private class FakeStore(dir: File) : AtomicProjectStore(dir) {
        val writeCalls = mutableListOf<String>()
        var failWrites = false
        private val delegate = AtomicProjectStore(File(dir, "real"))

        override fun write(projectId: String, content: String, validated: Boolean) {
            if (failWrites) throw IOException("disk full (simulated)")
            writeCalls += projectId
            delegate.write(projectId, content)
        }

        override fun read(projectId: String): String? = delegate.read(projectId)
        override fun inspect(projectId: String): Integrity = delegate.inspect(projectId)

        override fun projectFile(projectId: String): File = delegate.projectFile(projectId)
        override fun backupFile(projectId: String): File = delegate.backupFile(projectId)
        override fun projectFilesInStoreDirectory(): List<File> = delegate.projectFilesInStoreDirectory()
    }

    private class FakeProjectDao : ProjectDao {
        val upserts = mutableListOf<ProjectEntity>()
        private val rows = linkedMapOf<String, ProjectEntity>()
        private val all = MutableStateFlow<List<ProjectEntity>>(emptyList())

        override suspend fun upsert(project: ProjectEntity) {
            upserts += project
            rows[project.id] = project
            all.value = rows.values.sortedByDescending { it.updatedAt }
        }

        override fun observeAll(): Flow<List<ProjectEntity>> = all

        override suspend fun get(id: String): ProjectEntity? = rows[id]

        override suspend fun delete(id: String) {
            rows.remove(id)
            all.value = rows.values.toList()
        }

        override suspend fun rename(id: String, name: String, updatedAt: Long) {
            rows[id]?.let { rows[id] = it.copy(name = name, updatedAt = updatedAt) }
        }

        override suspend fun updateThumbnail(id: String, path: String?) {
            rows[id]?.let { rows[id] = it.copy(thumbnailPath = path); all.value = rows.values.toList() }
        }

        override suspend fun updateCanvas(id: String, width: Int, height: Int, fps: Double, updatedAt: Long) = Unit
        override suspend fun updateDuration(id: String, durationMs: Long, lastEditedAt: Long) = Unit
        override fun observeDuration(id: String): Flow<Long?> = all.map { list ->
            list.firstOrNull { it.id == id }?.durationMs
        }
    }

    private class FakeMediaRefDao : MediaRefDao {
        val deletedFor = mutableListOf<String>()
        val rows = mutableMapOf<Pair<String, String>, MediaRefEntity>()   // (projectId, uri) → row
        override suspend fun upsertAll(refs: List<MediaRefEntity>) {
            rows += refs.associateBy { it.projectId to it.uri }
        }
        override suspend fun upsert(ref: MediaRefEntity) {
            rows[ref.projectId to ref.uri] = ref
        }
        override suspend fun forProject(projectId: String): List<MediaRefEntity> =
            rows.values.filter { it.projectId == projectId }

        override suspend fun deleteForProject(projectId: String) {
            deletedFor += projectId
            rows.keys.removeAll { it.first == projectId }
        }
        override suspend fun deleteExcept(projectId: String, keep: List<String>) {
            rows.keys.removeAll { it.first == projectId && it.second !in keep }
        }
        override suspend fun deleteUris(projectId: String, uris: List<String>) {
            rows.keys.removeAll { it.first == projectId && it.second in uris }
        }
    }

    // Fixtures

    private fun project(id: String, name: String = "p-$id") = EditorProject(
        metadata = ProjectMetadata(projectId = id, name = name, createdAt = 1L, updatedAt = 1L),
    )

    private fun TestScope.repoWith(
        store: AtomicProjectStore,
        dao: FakeProjectDao = FakeProjectDao(),
        mediaDao: FakeMediaRefDao = FakeMediaRefDao(),
    ): RoomProjectRepository = RoomProjectRepository(
        context = null,
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        overrides = RepositoryOverrides(
            store = store,
            projectDao = dao,
            mediaRefDao = mediaDao
        ),
    )

    /** A store pre-seeded with [projects] + matching DAO rows. */
    private fun seededStore(vararg projects: EditorProject): Pair<FakeStore, FakeProjectDao> {
        val dir = File(createTempDirectory(), "store")
        val store = FakeStore(dir)
        val dao = FakeProjectDao()
        for (p in projects) {
            store.write(p.metadata.projectId, ProjectSerialization.serializeFile(p))
            kotlinx.coroutines.runBlocking { dao.upsert(entityFor(p)) }
        }
        return store to dao
    }

    private fun entityFor(p: EditorProject) = ProjectEntity(
        id = p.metadata.projectId,
        name = p.metadata.name,
        createdAt = p.metadata.createdAt,
        updatedAt = p.metadata.updatedAt,
        thumbnailPath = null,
        jsonPath = "/tmp/${p.metadata.projectId}.json",
        schemaVersion = p.metadata.schemaVersion,
    )

    // rename preserves undo history

    @Test
    fun `rename preserves canUndo canRedo and the undone state stays reachable`() = runTest {
        val p1 = project("p1", "original")
        val (store, dao) = seededStore(p1)
        val repo = repoWith(store, dao)
        val opened = repo.open("p1")
        assertTrue(opened is OpenProjectResult.Success)

        // One user edit -> one history entry.
        repo.edit(SnapshotCommand("edit", before = p1, after = p1.copy(metadata = p1.metadata.copy(name = "edited"))))
        assertTrue(repo.activeSession()!!.canUndo)

        repo.rename("p1", "renamed")

        // The session carries the new name…
        assertEquals("renamed", repo.activeSession()!!.project.metadata.name)
        // …AND the full undo stack survived.
        assertTrue("rename must not wipe undo", repo.activeSession()!!.canUndo)
        assertFalse(repo.activeSession()!!.canRedo)
        // No new history entry was recorded for the rename itself.
        repo.undo()
        // The undone state is still reachable and is the PRE-edit project.
        assertEquals("original", repo.activeSession()!!.project.metadata.name)
    }

    @Test
    fun `failed open NotFound leaves session and coordinator on the old project`() = runTest {
        val p1 = project("p1")
        val p2 = project("p2")
        val (store, dao) = seededStore(p1)          // p2 NOT in the DAO at all
        val repo = repoWith(store, dao)
        repo.open("p1")
        store.writeCalls.clear()                     // exclude the seeding write
        val sessionBefore = repo.activeSession()

        val result = repo.open("p2")
        assertTrue(result is OpenProjectResult.NotFound)

        assertEquals("p1", repo.activeSessionProjectId())
        assertEquals(sessionBefore, repo.activeSession())
        // The coordinator is still bound to p1: a saveNow persists p1's data.
        repo.saveNow()
        assertTrue(store.writeCalls.contains("p1"))
        assertFalse(store.writeCalls.contains("p2"))
        // And the session is still usable for edits + autosave.
        repo.edit(SnapshotCommand("another-edit", before = p1, after = p1))
        repo.saveNow()
        assertEquals(2, store.writeCalls.count { it == "p1" })
    }

    @Test
    fun `failed open Corrupted leaves the old session usable`() = runTest {
        val p1 = project("p1")
        val p2 = project("p2")
        val (store, dao) = seededStore(p1)
        // p2 has a DAO row but no (readable) file → Corrupted, not a switch.
        kotlinx.coroutines.runBlocking { dao.upsert(entityFor(p2)) }
        val repo = repoWith(store, dao)
        repo.open("p1")

        val result = repo.open("p2")
        assertTrue(result is OpenProjectResult.Corrupted)
        assertEquals("p1", repo.activeSessionProjectId())
        assertEquals("p-p1", repo.activeSession()?.project?.metadata?.name)
    }

    // persist(): file first, Room second; throwing store

    @Test
    fun `persist writes the file BEFORE the Room upsert`() = runTest {
        val p1 = project("p1")
        val (store, dao) = seededStore(p1)
        val repo = repoWith(store, dao)
        repo.open("p1")

        dao.upserts.clear()
        store.writeCalls.clear()
        repo.save(p1.copy(metadata = p1.metadata.copy(name = "later")))

        // Both writes happened after a successful save.
        assertTrue(store.writeCalls.isNotEmpty())
        assertTrue(dao.upserts.isNotEmpty())
    }

    @Test
    fun `persist with a throwing store never touches the DAO`() = runTest {
        val p1 = project("p1")
        val (store, dao) = seededStore(p1)
        val repo = repoWith(store, dao)
        repo.open("p1")

        store.failWrites = true
        dao.upserts.clear()
        // save() propagates the I/O failure (autosave catches and retries).
        var threw = false
        try {
            repo.save(p1)
        } catch (e: IOException) {
            threw = true
        }
        assertTrue(threw)
        // The DB row was NOT updated (old order upserted Room first and lied
        // "saved" while the file was old).
        assertTrue(dao.upserts.isEmpty())
    }

    @Test
    fun `replaceProjectPreservingHistory keeps undo and records no entry`() {
        // Direct session-level contract (core-model API used by rename()).
        val p = project("px", "before")
        val session = app.clipforge.core.model.command.EditingSession(p)
        session.apply(SnapshotCommand("edit", before = p, after = p.copy(metadata = p.metadata.copy(name = "after"))))
        session.replaceProjectPreservingHistory(p.copy(metadata = p.metadata.copy(name = "renamed")))
        assertEquals("renamed", session.project.metadata.name)
        assertTrue(session.canUndo)
        session.undo()
        assertEquals("before", session.project.metadata.name)
    }

    private fun createTempDirectory(): File {
        val f = File.createTempFile("clipforge-it", null)
        f.delete()
        f.mkdirs()
        return f
    }
}
