package app.clipforge.data.repository

import app.clipforge.core.model.command.AddAudioClipCommand
import app.clipforge.core.model.command.AddVideoClipCommand
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.VideoSource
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

/**
 * Media_refs persistence semantics: the same media URI can be referenced by
 * MULTIPLE projects (the old `uri`-only primary key silently moved a reference from one project
 * to the other); persistedPermission/status are no longer hardcoded lies; removed sources drop
 * their rows. Uses the JVM fakes — no Android, no Robolectric.
 */
class RoomProjectRepositoryMediaRefTest {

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
        override suspend fun rename(id: String, name: String, updatedAt: Long) = Unit
        override suspend fun updateThumbnail(id: String, path: String?) = Unit
        override suspend fun updateCanvas(id: String, width: Int, height: Int, fps: Double, updatedAt: Long) = Unit
        override suspend fun updateDuration(id: String, durationMs: Long, lastEditedAt: Long) = Unit
        override fun observeDuration(id: String): Flow<Long?> = all.map { list ->
            list.firstOrNull { it.id == id }?.durationMs
        }
    }

    /** Mirrors the v4 SQL semantics: key (projectId, uri); the persist diff deletes removed URIs. */
    private class FakeMediaRefDao : MediaRefDao {
        val rows = mutableMapOf<Pair<String, String>, MediaRefEntity>()
        val deletedFor = mutableListOf<String>()
        val deleteExceptCalls = mutableListOf<Pair<String, List<String>>>()
        val deleteUrisCalls = mutableListOf<Pair<String, List<String>>>()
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
            deleteExceptCalls += projectId to keep
            rows.keys.removeAll { it.first == projectId && it.second !in keep }
        }
        override suspend fun deleteUris(projectId: String, uris: List<String>) {
            deleteUrisCalls += projectId to uris
            rows.keys.removeAll { it.first == projectId && it.second in uris }
        }
    }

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

    private fun store(): AtomicProjectStore {
        val dir = File.createTempFile("clipforge-media-ref", null)
        dir.delete()
        dir.mkdirs()
        return AtomicProjectStore(dir)
    }

    private fun project(id: String, vararg videos: VideoSource) = EditorProject(
        metadata = ProjectMetadata(projectId = id, name = "p-$id", createdAt = 1L, updatedAt = 1L),
        mediaSources = app.clipforge.core.model.project.MediaSources(videos = videos.toList()),
    )

    private val sharedVideo = VideoSource(
        id = "src-1", uri = "content://media/external/video/1", displayName = "shared.mp4",
        durationUs = 10_000_000L, width = 1920, height = 1080, fps = 30.0,
    )

    // --- The SAME URI in MULTIPLE projects ---

    @Test
    fun `same media uri persists as two independent references`() = runTest {
        val mediaDao = FakeMediaRefDao()
        val store = store()
        val repo = repoWith(store, mediaDao = mediaDao)

        val a = project("proj-a", sharedVideo)
        val b = project("proj-b", sharedVideo)
        repo.createInitial(a)
        repo.save(b)

        // THE v3 defect: the uri-only primary key made B's row REPLACE A's — a query for
        // project "a" then found NOTHING (its media reference had silently moved).
        val refsA = mediaDao.forProject("proj-a")
        val refsB = mediaDao.forProject("proj-b")
        assertEquals(1, refsA.size)
        assertEquals(1, refsB.size)
        assertEquals("content://media/external/video/1", refsA.single().uri)
        assertEquals("content://media/external/video/1", refsB.single().uri)
        assertEquals(2, mediaDao.rows.size)
    }

    @Test
    fun `video image and audio rows are all persisted`() = runTest {
        val mediaDao = FakeMediaRefDao()
        val repo = repoWith(store(), mediaDao = mediaDao)
        val project = EditorProject(
            metadata = ProjectMetadata(projectId = "p1", name = "p", createdAt = 1L, updatedAt = 1L),
            mediaSources = app.clipforge.core.model.project.MediaSources(
                videos = listOf(sharedVideo),
                images = listOf(
                    app.clipforge.core.model.project.ImageSource(
                        id = "img-1", uri = "content://media/external/images/9",
                        displayName = "photo.jpg", width = 4000, height = 3000,
                    ),
                ),
                audio = listOf(
                    AudioSource(
                        id = "asrc-1", uri = "content://media/external/audio/5",
                        displayName = "voice.m4a", durationUs = 4_000_000L,
                    ),
                ),
            ),
        )
        repo.createInitial(project)
        assertEquals(3, mediaDao.forProject("p1").size)
    }

    // --- Honest persistedPermission / status ---

    @Test
    fun `persistedPermission is derived from the uri scheme not hardcoded false`() = runTest {
        val mediaDao = FakeMediaRefDao()
        val repo = repoWith(store(), mediaDao = mediaDao)
        val withFileUri = sharedVideo.copy(uri = "file:///data/user/0/app/imported/x/media/1.mp4")
        repo.createInitial(project("p1", withFileUri))
        val row = mediaDao.forProject("p1").single()
        assertTrue("file:// must record persistable", row.persistedPermission)
    }

    @Test
    fun `status is UNVERIFIED not blindly OK`() = runTest {
        val mediaDao = FakeMediaRefDao()
        val repo = repoWith(store(), mediaDao = mediaDao)
        repo.createInitial(project("p1", sharedVideo))
        val row = mediaDao.forProject("p1").single()
        assertEquals(MediaRefStatus.UNVERIFIED, row.status)
    }

    @Test
    fun `persistability table for the uri families the app writes`() {
        // Pure table test — no repository needed.
        assertTrue(MediaRefPermissions.isPersistable("file:///data/user/0/x/1.mp4"))
        assertTrue(MediaRefPermissions.isPersistable("content://media/external/video/1"))
        assertTrue(MediaRefPermissions.isPersistable("content://media/external/images/9"))
        // URL-encoded import paths do NOT match the literal /imported/ segment — correctly
        // treated as unpersistable third-party content.
        assertFalse(MediaRefPermissions.isPersistable("content://0@content%3A%2F%2Fimported%2Fx"))
        assertFalse(MediaRefPermissions.isPersistable("https://example.com/video.mp4"))
        assertFalse(MediaRefPermissions.isPersistable("content://other.provider/thing"))
        assertFalse(MediaRefPermissions.isPersistable("content://"))
    }

    // --- Stale reference removal ---

    @Test
    fun `removed sources are pruned on the next persist`() = runTest {
        val mediaDao = FakeMediaRefDao()
        val store = store()
        val repo = repoWith(store, mediaDao = mediaDao)

        val secondVideo = VideoSource(
            id = "src-2", uri = "content://media/external/video/2", displayName = "other.mp4",
            durationUs = 5_000_000L, width = 1280, height = 720, fps = 30.0,
        )
        repo.createInitial(project("p1", sharedVideo, secondVideo))
        assertEquals(2, mediaDao.forProject("p1").size)

        // Simulate the media-sources change: the same project WITHOUT src-2 (what a
        // RemoveSource/undo produces), then persist through save().
        val shrunk = project("p1", sharedVideo)
        repo.save(shrunk)

        val remaining = mediaDao.forProject("p1")
        assertEquals("the stale src-2 row must be gone", 1, remaining.size)
        assertEquals("content://media/external/video/1", remaining.single().uri)
        // The persist DIFF now deletes removed URIs exactly (chunk-safe for >900 sources —
        // the old per-batch deleteExcept wiped every other batch's rows).
        assertTrue(mediaDao.deleteUrisCalls.isNotEmpty())
        assertEquals(
            listOf("content://media/external/video/2"),
            mediaDao.deleteUrisCalls.single().second,
        )
    }

    @Test
    fun `delete project clears its media refs`() = runTest {
        val mediaDao = FakeMediaRefDao()
        val store = store()
        val repo = repoWith(store, mediaDao = mediaDao)
        repo.createInitial(project("p1", sharedVideo))
        repo.delete("p1")
        assertTrue(mediaDao.deletedFor.contains("p1"))
        assertEquals(0, mediaDao.forProject("p1").size)
    }

    // --- Reference integrity with the session (commands still work) ---

    @Test
    fun `add clip command keeps uri reference and row in sync`() = runTest {
        val mediaDao = FakeMediaRefDao()
        val repo = repoWith(store(), mediaDao = mediaDao)
        repo.createInitial(project("p1", sharedVideo))
        val session = repo.activeSession()!!
        session.apply(AddVideoClipCommand(sharedVideo))
        repo.save(session.project)
        val row = mediaDao.forProject("p1").single()
        assertEquals(sharedVideo.uri, row.uri)
        assertEquals(sharedVideo.displayName, row.displayName)
        assertEquals(sharedVideo.durationUs, row.durationUs)
        assertTrue(
            session.project.timeline.videoTracks.any { track ->
                track.clips.any { it.sourceRef == sharedVideo.id }
            },
        )
    }

    @Test
    fun `add audio command persists audio ref`() = runTest {
        val mediaDao = FakeMediaRefDao()
        val repo = repoWith(store(), mediaDao = mediaDao)
        repo.createInitial(project("p1"))
        val session = repo.activeSession()!!
        val audio = AudioSource(
            id = "asrc-9", uri = "content://media/external/audio/9",
            displayName = "v.m4a", durationUs = 3_000_000L,
        )
        session.apply(AddAudioClipCommand(audio))
        repo.save(session.project)
        assertEquals(1, mediaDao.forProject("p1").size)
        assertEquals("content://media/external/audio/9", mediaDao.forProject("p1").single().uri)
    }
}
