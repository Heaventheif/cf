package app.clipforge.data.repository

import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.command.AddImageClipCommand
import app.clipforge.core.model.command.AddVideoClipCommand
import app.clipforge.core.model.command.InitialProjectSetup
import app.clipforge.core.model.command.SetCanvasSizeCommand
import app.clipforge.core.model.command.SnapshotCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.db.MediaRefDao
import app.clipforge.data.db.MediaRefEntity
import app.clipforge.data.db.ProjectDao
import app.clipforge.data.db.ProjectEntity
import app.clipforge.data.db.UndoHistoryDao
import app.clipforge.data.db.entity.EditSnapshotEntity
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * Undoable initial project setup, with fakes for the store and the DAOs (no Android, no
 * Robolectric, plain JUnit). the FIRST USER edit is undoable — exactly one entry, undo returns
 * to the created state (never an empty project), also across "restart";
 */
class RoomProjectRepositoryInitialSetupTest {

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

    /** Where FakeStore actually writes — must stay EMPTY on failed creations. */
    private lateinit var storeRoot: File

    private fun videoSource(pid: String) = VideoSource(
        id = "src-${pid.take(8)}",
        uri = "content://media/video1",
        displayName = "video1.mp4",
        durationUs = 9_000_000L,
        width = 1080,
        height = 1920,
        fps = 30.0,
        rotationDegrees = 0,
        hasAudio = true,
        mimeType = "video/mp4",
    )

    private fun imageSource(pid: String) = ImageSource(
        id = "img-${pid.take(8)}",
        uri = "content://media/pic1",
        displayName = "pic1.jpg",
        width = 4000,
        height = 3000,
        mimeType = "image/jpeg",
    )

    /** The Home "import first video" creation, on the standalone session. */
    private fun newVideoProject(name: String = "Movie", pid: String = "videopro"): EditorProject =
        InitialProjectSetup(newProjectId = { pid }, clock = { 100L })
            .build(name) { fresh -> listOf(AddVideoClipCommand(videoSource(fresh.metadata.projectId))) }

    /** The Home "image canvas" creation (clip + canvas), on the standalone session. */
    private fun newImageProject(name: String = "Photo", pid: String = "imagepro"): EditorProject =
        InitialProjectSetup(newProjectId = { pid }, clock = { 100L })
            .build(name) { fresh ->
                // Canvas = the image, long side capped at 1920 — Home's rule.
                val scale = minOf(1f, 1920f / maxOf(4000, 3000))
                listOf(
                    AddImageClipCommand(imageSource(fresh.metadata.projectId)),
                    SetCanvasSizeCommand((4000 * scale).toInt(), (3000 * scale).toInt()),
                )
            }

    private fun TestScope.repoWith(
        store: AtomicProjectStore,
        dao: FakeProjectDao = FakeProjectDao(),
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

    /** Fresh (store, dao, undoDao) triple — nothing persisted yet. */
    private fun freshFakes(): Triple<FakeStore, FakeProjectDao, FakeUndoHistoryDao> {
        val root = File(createTempDirectory(), "store-root")
        storeRoot = File(root, "real")
        return Triple(FakeStore(root), FakeProjectDao(), FakeUndoHistoryDao())
    }

    private fun createTempDirectory(): File {
        val f = File.createTempFile("clipforge-initial", null)
        f.delete()
        f.mkdirs()
        return f
    }

    // creation: EMPTY history, fully persisted state

    @Test
    fun `video creation - session starts with EMPTY history and the state is persisted`() = runTest {
        val (store, dao, undoDao) = freshFakes()
        val repo = repoWith(store, dao, undoDao)
        val created = newVideoProject()

        repo.createInitial(created)

        // The opened session's history is EMPTY — the creation steps must not
        // be undoable into an empty project.
        assertEquals("videopro", repo.activeSessionProjectId())
        assertFalse(repo.activeSession()!!.canUndo)
        assertFalse(repo.activeSession()!!.canRedo)

        val onDisk = ProjectSerialization.deserializeFile(store.read("videopro")!!)
        assertEquals(1, onDisk.timeline.videoTracks.single().clips.size)
        assertEquals("src-videopro", onDisk.mediaSources.videos.single().id)
        assertEquals(1080, onDisk.canvas.width)
        assertEquals(1920, onDisk.canvas.height)
        val row = dao.get("videopro")
        assertNotNull("project must be visible in the Home list", row)
        assertEquals("Movie", row!!.name)

        // No undo snapshots were written for the setup state itself.
        assertTrue(undoDao.forProject("videopro").isEmpty())
    }

    @Test
    fun `image creation - clip plus canvas commands land in the project, not on the stack`() = runTest {
        val (store, dao, undoDao) = freshFakes()
        val repo = repoWith(store, dao, undoDao)
        val created = newImageProject()

        repo.createInitial(created)

        assertFalse(repo.activeSession()!!.canUndo)
        val onDisk = ProjectSerialization.deserializeFile(store.read("imagepro")!!)
        assertEquals("img-imagepro", onDisk.mediaSources.images.single().id)
        assertEquals(1, onDisk.timeline.videoTracks.single().clips.size)
        assertTrue("canvas must be chosen from the image", onDisk.canvasChosen)
        assertEquals(1920, onDisk.canvas.width)
        assertEquals(1440, onDisk.canvas.height)
        assertTrue(undoDao.forProject("imagepro").isEmpty())
    }

    // the FIRST user edit is undoable

    @Test
    fun `first user edit is undoable - one entry, undo returns to the created state`() = runTest {
        val (store, dao, undoDao) = freshFakes()
        val repo = repoWith(store, dao, undoDao)
        val created = newVideoProject()
        repo.createInitial(created)

        // Before any user edit: nothing to undo.
        assertFalse(repo.activeSession()!!.canUndo)

        // The user's FIRST edit (a rename here — any command would do).
        repo.edit(
            SnapshotCommand(
                "user edit",
                before = created,
                after = created.copy(metadata = created.metadata.copy(name = "user edit")),
            ),
        )

        // Exactly ONE undo entry — the creation is not underneath it.
        assertTrue(repo.activeSession()!!.canUndo)
        repo.saveNow()
        assertEquals(2, undoDao.forProject("videopro").size)   // created + user edit

        // One undo returns to the CREATED state — never an empty project.
        repo.undo()
        val session = repo.activeSession()!!
        assertEquals("Movie", session.project.metadata.name)
        assertEquals(1, session.project.timeline.videoTracks.single().clips.size)
        assertFalse(session.canUndo)
        // A second undo is a no-op, not a crash into emptiness.
        repo.undo()
        assertEquals(1, repo.activeSession()!!.project.timeline.videoTracks.single().clips.size)

        // "Restart": the persisted history contains the USER edit only.
        val restarted = repoWith(store, dao, undoDao)
        assertTrue(restarted.open("videopro") is OpenProjectResult.Success)
        assertTrue("the user's first edit survived the restart", restarted.activeSession()!!.canUndo)
        restarted.undo()
        // WP1: the persisted chain restores STRUCTURE only. The pre-restart name ("user
        // edit") survives the undo, but the created project's timeline (1 clip) is back.
        assertEquals("user edit", restarted.activeSession()!!.project.metadata.name)
        assertEquals(1, restarted.activeSession()!!.project.timeline.videoTracks.single().clips.size)
        assertFalse(restarted.activeSession()!!.canUndo)
    }

    // failure midway persists NOTHING

    @Test
    fun `creation failure midway persists nothing`() = runTest {
        val (store, dao, undoDao) = freshFakes()
        val repo = repoWith(store, dao, undoDao)
        val setup = InitialProjectSetup()

        try {
            val project = setup.build("boom") { fresh ->
                // First command fine, the second creation step fails midway
                // (the shape of a probe/read failure between the steps).
                listOf(AddVideoClipCommand(videoSource(fresh.metadata.projectId)))
                    .also { throw IllegalStateException("creation failed midway") }
            }
            repo.createInitial(project)
            fail("the midway failure must propagate")
        } catch (expected: IllegalStateException) {
            assertEquals("creation failed midway", expected.message)
        }

        // NOTHING was persisted: no Room row (project invisible in Home),
        assertTrue(dao.upserts.isEmpty())
        // no project file on disk,
        assertTrue("no project file may exist", storeRoot.listFiles().isNullOrEmpty())
        // no undo snapshots.
        assertTrue(undoDao.rows.isEmpty())
        assertEquals(null, repo.activeSessionProjectId())
    }

    @Test
    fun `persistence failure inside createInitial leaves no Room row and nothing bound`() = runTest {
        val (store, dao, undoDao) = freshFakes()
        val repo = repoWith(store, dao, undoDao)
        val created = newVideoProject()
        store.failWrites = true

        var threw = false
        try {
            repo.createInitial(created)
        } catch (e: IOException) {
            threw = true
        }
        assertTrue("the store failure must propagate", threw)

        // No Room row → the half-created project never shows up in Home.
        assertTrue(dao.upserts.isEmpty())
        assertEquals(null, repo.activeSessionProjectId())
        assertTrue(undoDao.rows.isEmpty())
    }

    // reopen / restart keep the creation off the stack

    @Test
    fun `reopen and restart of a freshly created project keep the history empty`() = runTest {
        val (store, dao, undoDao) = freshFakes()
        val repo = repoWith(store, dao, undoDao)
        val created = newVideoProject()
        repo.createInitial(created)

        // Same-project reopen (the editor reuses the session after Home
        // navigates to it): still an empty history.
        val reopened = repo.open("videopro")
        assertTrue(reopened is OpenProjectResult.Success)
        assertFalse(repo.activeSession()!!.canUndo)

        // A "restart" (fresh repository over the same fakes) — no persisted undo state to restore, so
        // undoing into an empty project is impossible even after the app was killed.
        val restarted = repoWith(store, dao, undoDao)
        assertTrue(restarted.open("videopro") is OpenProjectResult.Success)
        assertFalse(restarted.activeSession()!!.canUndo)
        // And the created state is intact.
        assertEquals(1, restarted.activeSession()!!.project.timeline.videoTracks.single().clips.size)
    }
}
