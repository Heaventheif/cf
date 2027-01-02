package app.clipforge.data.repository

import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.data.db.MediaRefDao
import app.clipforge.data.db.MediaRefEntity
import app.clipforge.data.db.ProjectDao
import app.clipforge.data.db.ProjectEntity
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Session-swap race coverage, made deterministic with a gated store.
 *
 * The active session is ONE immutable ActiveSession published through a single @Volatile
 * reference. These tests pause `open()` at a controlled point (after reading the project file,
 * before the session swap) and run `delete()` / undo / redo while it is paused, then release it.
 * At every step activeSession() and activeSessionProjectId() must agree (both null, or a
 * matching project id) and no operation may throw. No wall-clock polling is used.
 */
class RoomProjectRepositorySessionRaceTest {

    private class FakeProjectDao : ProjectDao {
        private val rows = linkedMapOf<String, ProjectEntity>()
        private val all = MutableStateFlow<List<ProjectEntity>>(emptyList())
        private val lock = Any()
        override suspend fun upsert(project: ProjectEntity) = synchronized(lock) {
            rows[project.id] = project
            all.value = rows.values.sortedByDescending { it.updatedAt }
        }
        override fun observeAll(): Flow<List<ProjectEntity>> = all
        override suspend fun get(id: String): ProjectEntity? = synchronized(lock) { rows[id] }
        override suspend fun delete(id: String) = synchronized(lock) {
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
     * Real file store with a one-shot gate: when armed for [projectId], read() captures the
     * content, signals that it entered, and blocks until released — the controlled window
     * between open()'s read and its session swap.
     */
    private class GatedStore(dir: File) : AtomicProjectStore(dir) {
        private val lock = Any()
        private var target: String? = null
        private var gate: CountDownLatch? = null
        private var entered: CountDownLatch? = null

        fun arm(projectId: String) = synchronized(lock) {
            target = projectId
            gate = CountDownLatch(1)
            entered = CountDownLatch(1)
        }

        fun awaitEntered(): Boolean {
            val latch = synchronized(lock) { entered } ?: return false
            return latch.await(5, TimeUnit.SECONDS)
        }

        fun release() {
            synchronized(lock) { gate }?.countDown()
        }

        fun disarm() = synchronized(lock) { target = null }

        override fun read(projectId: String): String? {
            val content = super.read(projectId)
            val pair = synchronized(lock) {
                if (projectId == target) gate to entered else null
            }
            pair?.let { (g, e) ->
                e!!.countDown()
                assertTrue("gated read was not released", g!!.await(10, TimeUnit.SECONDS))
            }
            return content
        }
    }

    private fun tempStoreDir(): File {
        val dir = File.createTempFile("clipforge-race", null)
        dir.delete()
        dir.mkdirs()
        return dir
    }

    private fun project(id: String, name: String) = EditorProject(
        metadata = ProjectMetadata(projectId = id, name = name, createdAt = 1L, updatedAt = 1L),
    )

    private fun assertPair(repo: RoomProjectRepository, expectedId: String?, step: String) {
        val session = repo.activeSession()
        val pid = repo.activeSessionProjectId()
        assertEquals("$step: project id", expectedId, pid)
        if (expectedId == null) {
            assertNull("$step: session must be null with a null id", session)
        } else {
            assertNotNull("$step: session must exist for id $expectedId", session)
            assertEquals(
                "$step: session must belong to the active project id",
                expectedId,
                session!!.project.metadata.projectId,
            )
        }
    }

    private fun withRepo(block: suspend (RoomProjectRepository, GatedStore, CoroutineScope) -> Unit) =
        runBlocking {
            val store = GatedStore(tempStoreDir())
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val repo = RoomProjectRepository(
                context = null,
                scope = scope,
                overrides = RepositoryOverrides(
                    store = store,
                    projectDao = FakeProjectDao(),
                    mediaRefDao = FakeMediaRefDao()
                ),
            )
            try {
                repo.save(project("p-a", "seed-a"))
                repo.save(project("p-b", "seed-b"))
                block(repo, store, scope)
            } finally {
                store.disarm()
                store.release()
                scope.cancel()
            }
        }

    @Test
    fun `delete of the active project while another open is paused leaves a consistent pair`() =
        withRepo { repo, store, scope ->
            assertTrue(repo.open("p-a") is OpenProjectResult.Success)
            assertPair(repo, "p-a", "after opening p-a")

            // open(p-b) reads the file, then pauses BEFORE swapping the session.
            store.arm("p-b")
            val opening = scope.async { repo.open("p-b") }
            assertTrue("open(p-b) never reached the gated read", store.awaitEntered())

            // Delete the CURRENTLY ACTIVE project while open(p-b) is paused in the window.
            repo.delete("p-a")
            assertPair(repo, null, "after deleting the active project")

            // Release open(p-b): it completes the swap on its own and publishes p-b.
            store.release()
            val result = opening.await()
            assertTrue("open(p-b) should still succeed: $result", result is OpenProjectResult.Success)
            assertPair(repo, "p-b", "after open(p-b) resumed")
        }

    @Test
    fun `deleting the project being opened while open is paused never mixes the pair`() =
        withRepo { repo, store, scope ->
            assertTrue(repo.open("p-a") is OpenProjectResult.Success)
            assertPair(repo, "p-a", "initial open")

            // open(p-b) already read p-b's content, but pauses before publishing it.
            store.arm("p-b")
            val opening = scope.async { repo.open("p-b") }
            assertTrue("open(p-b) never reached the gated read", store.awaitEntered())

            // Delete p-b (not the active project) and exercise undo/redo on the active session
            // while the paused open holds stale content.
            repo.delete("p-b")
            assertPair(repo, "p-a", "after deleting the paused target")
            repo.undo()
            repo.redo()
            assertPair(repo, "p-a", "after undo/redo on the active session")

            // Resuming publishes the already-read p-b session: the pair must still be atomic
            // (p-b id with p-b's session), never p-a's session under p-b's id or vice versa.
            store.release()
            val result = opening.await()
            assertTrue("open(p-b) should succeed from the content it already read: $result",
                result is OpenProjectResult.Success)
            assertPair(repo, "p-b", "after the stale open resumed")

            repo.undo()
            repo.redo()
            assertPair(repo, "p-b", "after undo/redo on the resumed session")
        }

    @Test
    fun `paused open keeps the previous session until the swap and then replaces it whole`() =
        withRepo { repo, store, scope ->
            assertTrue(repo.open("p-a") is OpenProjectResult.Success)
            val firstSession = repo.activeSession()
            assertPair(repo, "p-a", "after first open")

            store.arm("p-b")
            val opening = scope.async { repo.open("p-b") }
            assertTrue("open(p-b) never reached the gated read", store.awaitEntered())

            // Before the swap the old session is still fully visible (no partial update).
            assertPair(repo, "p-a", "while open(p-b) is paused")
            assertTrue("old session object must still be active", repo.activeSession() === firstSession)

            store.release()
            assertTrue(opening.await() is OpenProjectResult.Success)
            assertPair(repo, "p-b", "after the swap")
            assertTrue("swap must publish a fresh session", repo.activeSession() !== firstSession)

            // Reopening the active project returns the existing session without a disk read.
            val activeAfterSwap = repo.activeSession()
            val reopened = repo.open("p-b")
            assertTrue(reopened is OpenProjectResult.Success)
            assertTrue("same-project reopen must keep the live session", repo.activeSession() === activeAfterSwap)
            assertPair(repo, "p-b", "after reopening the active project")
        }

    @Test
    fun `deleting then reopening the active project after a paused delete is safe`() =
        withRepo { repo, _, _ ->
            assertTrue(repo.open("p-a") is OpenProjectResult.Success)
            repo.delete("p-a")
            assertPair(repo, null, "after deleting the active project")
            val reopened = repo.open("p-a")
            assertTrue("a deleted project must report NotFound: $reopened",
                reopened is OpenProjectResult.NotFound)
            assertPair(repo, null, "after reopen of a deleted project")
            // Undo/redo with no active session stay harmless no-ops.
            repo.undo()
            repo.redo()
            assertPair(repo, null, "after undo/redo with no session")
        }
}
