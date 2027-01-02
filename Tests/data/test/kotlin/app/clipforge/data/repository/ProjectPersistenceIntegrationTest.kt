package app.clipforge.data.repository

import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.command.SnapshotCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.db.MediaRefDao
import app.clipforge.data.db.MediaRefEntity
import app.clipforge.data.db.ProjectDao
import app.clipforge.data.db.ProjectEntity
import app.clipforge.data.db.UndoHistoryDao
import app.clipforge.data.db.entity.EditSnapshotEntity
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Phase 5 integration coverage: persistence coordination (file -> Room -> media refs ->
 * undo snapshots), crash recovery collaborating with the normal open/save path, the
 * per-project persistence lock, and the active-session/autosave coordinator.
 */
class ProjectPersistenceIntegrationTest {

    // Fakes ---------------------------------------------------------------

    private class FakeProjectDao : ProjectDao {
        val rows = linkedMapOf<String, ProjectEntity>()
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
        val rows = mutableMapOf<Pair<String, String>, MediaRefEntity>()
        override suspend fun upsertAll(refs: List<MediaRefEntity>) {
            rows += refs.associateBy { it.projectId to it.uri }
        }
        override suspend fun upsert(ref: MediaRefEntity) {
            rows[ref.projectId to ref.uri] = ref
        }
        override suspend fun forProject(projectId: String): List<MediaRefEntity> =
            rows.values.filter { it.projectId == projectId }
        override suspend fun deleteForProject(projectId: String) {
            rows.keys.removeAll { it.first == projectId }
        }
        override suspend fun deleteExcept(projectId: String, keep: List<String>) {
            rows.keys.removeAll { it.first == projectId && it.second !in keep }
        }
        override suspend fun deleteUris(projectId: String, uris: List<String>) {
            rows.keys.removeAll { it.first == projectId && it.second in uris }
        }
    }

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

    private val video = VideoSource(
        id = "src-1",
        uri = "content://media/external/video/1",
        displayName = "clip.mp4",
        durationUs = 5_000_000L,
        width = 1920,
        height = 1080,
        fps = 30.0,
    )

    private fun project(id: String, name: String = "p-$id", withVideo: Boolean = false) = EditorProject(
        metadata = ProjectMetadata(projectId = id, name = name, createdAt = 1L, updatedAt = 1L),
        mediaSources = if (withVideo) MediaSources(videos = listOf(video)) else MediaSources(),
    )

    private fun entity(p: EditorProject) = ProjectEntity(
        id = p.metadata.projectId,
        name = p.metadata.name,
        createdAt = p.metadata.createdAt,
        updatedAt = p.metadata.updatedAt,
        thumbnailPath = null,
        jsonPath = "/tmp/${p.metadata.projectId}.json",
        schemaVersion = p.metadata.schemaVersion,
    )

    private fun tempStore(): AtomicProjectStore {
        val dir = File.createTempFile("clipforge-persist", null)
        dir.delete()
        dir.mkdirs()
        return AtomicProjectStore(dir)
    }

    private fun TestScope.repoWith(
        store: AtomicProjectStore,
        dao: FakeProjectDao,
        mediaDao: FakeMediaRefDao,
        undoDao: FakeUndoHistoryDao,
    ): RoomProjectRepository = RoomProjectRepository(
        context = null,
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        overrides = RepositoryOverrides(
            store = store,
            projectDao = dao,
            mediaRefDao = mediaDao,
            undoHistoryDao = undoDao,
        ),
    )

    // Persistence funnel integration

    @Test
    fun `save writes file room row media refs and undo snapshots through one funnel`() = runTest {
        val store = tempStore()
        val dao = FakeProjectDao()
        val mediaDao = FakeMediaRefDao()
        val undoDao = FakeUndoHistoryDao()
        val repo = repoWith(store, dao, mediaDao, undoDao)

        val base = project("p1", "base", withVideo = true)
        repo.createInitial(base)
        val edited = base.copy(
            metadata = base.metadata.copy(name = "edited"),
            extras = mapOf("step" to kotlinx.serialization.json.JsonPrimitive("s1")),
        )
        repo.edit(SnapshotCommand("rename", before = base, after = edited))
        repo.saveNow()

        // Atomic file
        assertEquals("edited", ProjectSerialization.deserializeFile(store.read("p1")!!).metadata.name)
        // Room row
        val row = dao.rows["p1"]
        assertNotNull("Room row must be upserted", row)
        assertEquals("edited", row!!.name)
        assertTrue(row.jsonPath.endsWith("p1.json"))
        // Media reference index
        assertEquals(video.uri, mediaDao.forProject("p1").single().uri)
        // Persisted undo snapshots (base + edited)
        assertEquals(2, undoDao.forProject("p1").size)
    }

    // Recovery + normal save path integration

    @Test
    fun `recovery repairs corrupt main reindexes orphan and recovered project persists edits`() = runTest {
        val store = tempStore()
        val dao = FakeProjectDao()
        val mediaDao = FakeMediaRefDao()
        val undoDao = FakeUndoHistoryDao()

        // Known project: good main + .bak, then corrupt only the main.
        val known = project("known-1", "Known Good")
        store.write("known-1", ProjectSerialization.serializeFile(known))
        store.projectFile("known-1").writeText("{\"metadata\":{}}")
        dao.upsert(entity(known.copy(metadata = known.metadata.copy(name = "stale-row"))))

        // Orphan: fully written file whose Room row was lost by the crash.
        val orphan = project("orphan-1", "Orphan Project", withVideo = true)
        store.write("orphan-1", ProjectSerialization.serializeFile(orphan))

        val repo = repoWith(store, dao, mediaDao, undoDao)
        repo.recoverAfterCrash()

        // Main repaired from the .bak and still openable through the normal path.
        assertTrue(ProjectSerialization.deserializeFile(store.read("known-1")!!).metadata.name == "Known Good")
        val knownOpen = repo.open("known-1")
        assertTrue("repaired project must open: $knownOpen", knownOpen is OpenProjectResult.Success)
        assertEquals("Known Good", (knownOpen as OpenProjectResult.Success).project.metadata.name)

        // Orphan re-indexed, opened, edited and persisted through the normal funnel.
        assertNotNull("orphan must be re-indexed", dao.rows["orphan-1"])
        val orphanOpen = repo.open("orphan-1")
        assertTrue("recovered orphan must open: $orphanOpen", orphanOpen is OpenProjectResult.Success)
        val edited = orphan.copy(
            metadata = orphan.metadata.copy(name = "Orphan Edited"),
            extras = mapOf("step" to kotlinx.serialization.json.JsonPrimitive("s1")),
        )
        repo.edit(SnapshotCommand("rename", before = orphan, after = edited))
        repo.saveNow()

        assertEquals("Orphan Edited", dao.rows["orphan-1"]!!.name)
        assertEquals("Orphan Edited", ProjectSerialization.deserializeFile(store.read("orphan-1")!!).metadata.name)
        assertEquals(video.uri, mediaDao.forProject("orphan-1").single().uri)
        assertEquals(2, undoDao.forProject("orphan-1").size)
    }

    // Persistence lock ownership

    @Test
    fun `persistence lock serializes the same project and lets different projects overlap`() = runTest {
        val store = tempStore()
        val coordinator = ProjectPersistenceCoordinator(
            store = store,
            projectDao = FakeProjectDao(),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            covers = { error("cover manager must not be used by the lock test") },
            mediaReferences = { error("media ref manager must not be used by the lock test") },
            undoHistory = { error("undo storage must not be used by the lock test") },
        )

        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val sameProjectSecond = CompletableDeferred<Unit>()
        val otherProject = CompletableDeferred<Unit>()

        val first = launch {
            coordinator.withProjectMutex("p-same") {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        val second = launch {
            coordinator.withProjectMutex("p-same") { sameProjectSecond.complete(Unit) }
        }
        val other = launch {
            coordinator.withProjectMutex("p-other") { otherProject.complete(Unit) }
        }
        runCurrent()

        assertFalse("same-project operation must wait for the held lock", sameProjectSecond.isCompleted)
        assertTrue("a different project must not be blocked", otherProject.isCompleted)

        release.complete(Unit)
        first.join()
        second.join()
        other.join()
        assertTrue(sameProjectSecond.isCompleted)
    }

    // Active session + autosave coordinator

    @Test
    fun `session coordinator autosaves edits flushes on switch and discards without saving`() = runTest {
        val saves = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val coordinator = ActiveProjectSessionCoordinator(
            scope = scope,
            saveProject = { project -> saves += "${project.metadata.projectId}:${project.metadata.name}" },
            defaultDebounceMs = 0L,
        )
        try {

        val p1 = project("p1", "a")
        coordinator.activate("p1", p1)
        assertEquals("p1", coordinator.activeSessionProjectId())

        val p1b = p1.copy(metadata = p1.metadata.copy(name = "b"))
        coordinator.edit(SnapshotCommand("rename", before = p1, after = p1b))
        advanceUntilIdle()
        assertEquals(listOf("p1:b"), saves)

        // Pending edit on p1 must be flushed before activating p2.
        val p1c = p1b.copy(metadata = p1b.metadata.copy(name = "c"))
        coordinator.edit(SnapshotCommand("rename", before = p1b, after = p1c))
        coordinator.activate("p2", project("p2", "x"))
        assertEquals("p2", coordinator.activeSessionProjectId())
        assertEquals(listOf("p1:b", "p1:c"), saves)

        // Discarding the active session drops it without saving pending edits.
        val p2 = project("p2", "x")
        coordinator.edit(SnapshotCommand("rename", before = p2, after = p2.copy(metadata = p2.metadata.copy(name = "y"))))
        coordinator.discard("p2")
        assertNull(coordinator.activeSession())
        assertEquals(2, saves.size)
        } finally {
            scope.cancel()
        }
    }
}
