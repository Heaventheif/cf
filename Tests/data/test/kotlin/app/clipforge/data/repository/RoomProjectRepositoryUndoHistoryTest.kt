package app.clipforge.data.repository

import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.command.SnapshotCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.db.MediaRefDao
import app.clipforge.data.db.MediaRefEntity
import app.clipforge.data.db.ProjectDao
import app.clipforge.data.db.ProjectEntity
import app.clipforge.data.db.UndoHistoryDao
import app.clipforge.data.db.entity.EditSnapshotEntity
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Persisted undo history (edit_snapshots), with fakes for the store and the DAOs (no Android,
 * no Robolectric, plain JUnit)
 */
class RoomProjectRepositoryUndoHistoryTest {

    // Fakes

    private class FakeStore(dir: File) : AtomicProjectStore(dir) {
        private val delegate = AtomicProjectStore(File(dir, "real"))

        override fun write(projectId: String, content: String, validated: Boolean) {
            delegate.write(projectId, content)
        }

        override fun read(projectId: String): String? = delegate.read(projectId)
        override fun inspect(projectId: String): Integrity = delegate.inspect(projectId)
        override fun projectFile(projectId: String): File = delegate.projectFile(projectId)
        override fun backupFile(projectId: String): File = delegate.backupFile(projectId)
        override fun projectFilesInStoreDirectory(): List<File> = delegate.projectFilesInStoreDirectory()
    }

    private class FakeProjectDao : ProjectDao {
        private val rows = linkedMapOf<String, ProjectEntity>()
        private val all = MutableStateFlow<List<ProjectEntity>>(emptyList())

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

        override suspend fun rename(id: String, name: String, updatedAt: Long) {
            rows[id]?.let { rows[id] = it.copy(name = name, updatedAt = updatedAt) }
        }

        override suspend fun updateThumbnail(id: String, path: String?) {
            rows[id]?.let { rows[id] = it.copy(thumbnailPath = path) }
        }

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

    /** In-memory edit_snapshots; mirrors the real table's seq semantics. */
    private class FakeUndoHistoryDao : UndoHistoryDao {
        val rows = mutableListOf<EditSnapshotEntity>()
        private var nextId = 1L

        fun forProject(projectId: String) = rows.filter { it.projectId == projectId }

        override suspend fun insert(snapshot: EditSnapshotEntity): Long {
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

        override suspend fun pruneOlderThan(projectId: String, keep: Int) {
            val keepIds = forProject(projectId).sortedByDescending { it.seq }
                .take(keep).mapTo(mutableSetOf()) { it.snapshotId }
            rows.removeAll { it.projectId == projectId && it.snapshotId !in keepIds }
        }

        override suspend fun deleteAfter(projectId: String, seq: Long) {
            rows.removeAll { it.projectId == projectId && it.seq > seq }
        }

        override suspend fun clearForProject(projectId: String) {
            rows.removeAll { it.projectId == projectId }
        }
    }

    // Fixtures

    private fun project(id: String, name: String = "p-$id") = EditorProject(
        metadata = ProjectMetadata(projectId = id, name = name, createdAt = 1L, updatedAt = 1L),
    )

    private fun TestScope.repoWith(
        store: AtomicProjectStore,
        dao: FakeProjectDao,
        undoDao: FakeUndoHistoryDao = FakeUndoHistoryDao(),
    ): RoomProjectRepository = RoomProjectRepository(
        context = null,
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        overrides = RepositoryOverrides(
            store = store,
            projectDao = dao,
            mediaRefDao = FakeMediaRefDao(),
            undoHistoryDao = undoDao
        ),
    )

    /** Store + DAO pre-seeded with [project] so open() finds it. */
    private fun seeded(p: EditorProject): Triple<FakeStore, FakeProjectDao, FakeUndoHistoryDao> {
        val dir = File(createTempDirectory(), "store")
        val store = FakeStore(dir)
        val dao = FakeProjectDao()
        store.write(p.metadata.projectId, ProjectSerialization.serializeFile(p))
        kotlinx.coroutines.runBlocking { dao.upsert(entityFor(p)) }
        return Triple(store, dao, FakeUndoHistoryDao())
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

    private fun createTempDirectory(): File {
        val f = File.createTempFile("clipforge-undo", null)
        f.delete()
        f.mkdirs()
        return f
    }

    /** Renames [p] to [name] via the session (one undo step). */
    // WP1: the persisted chain only restores STRUCTURE on undo (the current name survives),
    // so each edit also flips a structural marker the assertions can follow.
    private fun renameEdit(p: EditorProject, name: String) =
        SnapshotCommand(
            "rename to $name",
            before = p,
            after = p.copy(
                metadata = p.metadata.copy(name = name),
                extras = mapOf("step" to kotlinx.serialization.json.JsonPrimitive(name)),
            ),
        )

    // restore: undo works after "restart"

    @Test
    fun `restore matches - undo works after reopen`() = runTest {
        val base = project("p1", "base")
        val (store, dao, undoDao) = seeded(base)
        val repo = repoWith(store, dao, undoDao)
        repo.open("p1")

        val afterE1 = base.copy(
            metadata = base.metadata.copy(name = "e1"),
            extras = mapOf("step" to kotlinx.serialization.json.JsonPrimitive("e1")),
        )
        repo.edit(renameEdit(base, "e1"))
        repo.edit(renameEdit(afterE1, "e2"))
        repo.saveNow()

        // Snapshots followed the save: 3 states (base + 2 steps).
        assertEquals(3, undoDao.forProject("p1").size)

        // "Restart": a fresh repository over the SAME store + Room fakes.
        val restarted = repoWith(store, dao, undoDao)
        val result = restarted.open("p1")
        assertTrue(result is OpenProjectResult.Success)
        val session = restarted.activeSession()!!
        assertTrue("undo history must survive the restart", session.canUndo)

        // WP1: undo restores STRUCTURE (the extras marker), the name stays "e2".
        restarted.undo()
        assertEquals("e1", session.project.extras["step"]?.jsonPrimitive?.content)
        assertEquals("e2", session.project.metadata.name)
        restarted.undo()
        assertNull(session.project.extras["step"])
        assertFalse(session.canUndo)
    }

    @Test
    fun `pure updatedAt re-stamp of the file does not discard the history`() = runTest {
        val base = project("p1", "base")
        val (store, dao, undoDao) = seeded(base)
        val repo = repoWith(store, dao, undoDao)
        repo.open("p1")
        repo.edit(renameEdit(base, "e1"))
        repo.saveNow()

        // A later save that ONLY re-stamps updatedAt (no content change).
        val onDisk = ProjectSerialization.deserializeFile(store.read("p1")!!)
        store.write(
            "p1",
            ProjectSerialization.serializeFile(
                onDisk.copy(metadata = onDisk.metadata.copy(updatedAt = onDisk.metadata.updatedAt + 42L)),
            ),
        )

        val restarted = repoWith(store, dao, undoDao)
        assertTrue(restarted.open("p1") is OpenProjectResult.Success)
        assertTrue(restarted.activeSession()!!.canUndo)
    }

    // mismatch: newer file silently discards

    @Test
    fun `file newer than the history discards it silently - no crash no prompt`() = runTest {
        val base = project("p1", "base")
        val (store, dao, undoDao) = seeded(base)
        val repo = repoWith(store, dao, undoDao)
        repo.open("p1")
        repo.edit(renameEdit(base, "e1"))
        repo.saveNow()
        assertTrue(undoDao.forProject("p1").isNotEmpty())

        // The file is written AFTER the last snapshot (external edit).
        val externallyNewer = base.copy(metadata = base.metadata.copy(name = "externally-edited"))
        store.write("p1", ProjectSerialization.serializeFile(externallyNewer))

        val restarted = repoWith(store, dao, undoDao)
        val result = restarted.open("p1")   // opens FINE — never a crash
        assertTrue(result is OpenProjectResult.Success)
        assertEquals("externally-edited", (result as OpenProjectResult.Success).project.metadata.name)
        // …but the stale history was discarded, silently.
        assertFalse(restarted.activeSession()!!.canUndo)
        assertTrue(undoDao.forProject("p1").isEmpty())
    }

    // bounds

    @Test
    fun `bound enforced - the 51st step evicts the oldest state, 50 steps survive`() = runTest {
        val base = project("p1", "base")
        val (store, dao, undoDao) = seeded(base)
        val repo = repoWith(store, dao, undoDao)
        repo.open("p1")

        var current = base
        repeat(55) { i ->
            val next = current.copy(
                metadata = current.metadata.copy(name = "e${i + 1}"),
                extras = mapOf("step" to kotlinx.serialization.json.JsonPrimitive("e${i + 1}")),
            )
            repo.edit(renameEdit(current, "e${i + 1}"))
            current = next
        }
        repo.saveNow()

        // 55 steps + base = 56 states; only the newest 51 states are kept
        // (states e5..e55) — the oldest 5 states were evicted.
        val rows = undoDao.forProject("p1")
        assertEquals(51, rows.size)
        val oldest = ProjectSerialization.deserialize(rows.minByOrNull { it.seq }!!.layersJson)
        assertEquals("e5", oldest.metadata.name)

        // …and the restart restores exactly 50 undo steps.
        val restarted = repoWith(store, dao, undoDao)
        restarted.open("p1")
        repeat(50) { restarted.undo() }
        assertEquals("e5", restarted.activeSession()!!.project.extras["step"]?.jsonPrimitive?.content)
        assertFalse(restarted.activeSession()!!.canUndo)
        // The 51st undo is a no-op, not a crash.
        assertEquals("e5", restarted.undo()?.extras?.get("step")?.jsonPrimitive?.content)
    }

    @Test
    fun `total size cap keeps only the newest states that fit`() = runTest {
        val bigText = "x".repeat(800_000)
        val base = project("p1", "base").copy(
            timeline = Timeline(
                textTracks = listOf(
                    TextTrack(
                        id = "tt",
                        clips = listOf(
                            TextClip(id = "tc", trackId = "tt", sourceOutUs = 1_000_000L, text = bigText),
                        ),
                    ),
                ),
            ),
        )
        val (store, dao, undoDao) = seeded(base)
        val repo = repoWith(store, dao, undoDao)
        repo.open("p1")

        var current = base
        repeat(3) { i ->
            repo.edit(renameEdit(current, "e${i + 1}"))
            current = current.copy(
                metadata = current.metadata.copy(name = "e${i + 1}"),
                extras = mapOf("step" to kotlinx.serialization.json.JsonPrimitive("e${i + 1}")),
            )
        }
        repo.saveNow()

        // Each state serializes to > 800 KB: the ~2 MB cap keeps only the
        // newest 2 states (1 undo step) — the older states are evicted.
        assertEquals(2, undoDao.forProject("p1").size)

        val restarted = repoWith(store, dao, undoDao)
        restarted.open("p1")
        assertTrue(restarted.activeSession()!!.canUndo)
        restarted.undo()
        assertEquals("e2", restarted.activeSession()!!.project.extras["step"]?.jsonPrimitive?.content)
        assertFalse(restarted.activeSession()!!.canUndo)
    }

    // delete clears the history

    @Test
    fun `delete clears the undo history rows`() = runTest {
        val base = project("p1", "base")
        val (store, dao, undoDao) = seeded(base)
        val repo = repoWith(store, dao, undoDao)
        repo.open("p1")
        repo.edit(renameEdit(base, "e1"))
        repo.saveNow()
        assertTrue(undoDao.forProject("p1").isNotEmpty())

        repo.delete("p1")

        assertTrue(undoDao.forProject("p1").isEmpty())
    }
}
