package app.clipforge.data.repository

import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * DEFECT #8 (CRITICAL) at the repository level: a main file that is valid JSON containing
 * `metadata` but NOT a decodable project (e.g. `{"metadata":{}}`) must open the BACKUP —
 * the old code fell back to re-reading the same broken main file.
 *
 * Also: a newer-schema main file must report NewerSchema — never silently opened from an
 * older backup.
 */
class RoomProjectRepositoryBackupFallbackTest {

    private companion object {
        const val FORMAT_V3 = "formatVersion" + '"' + ":" + "3"       // current envelope version
        const val FORMAT_V99 = "formatVersion" + '"' + ":" + "99"    // newer than the app supports
    }

    private fun project(id: String, name: String = "p-$id") = EditorProject(
        metadata = ProjectMetadata(projectId = id, name = name, createdAt = 1L, updatedAt = 1L),
    )

    private fun repoWith(store: AtomicProjectStore, dao: FakeProjectDaoForBackup): RoomProjectRepository =
        RoomProjectRepository(
            context = null,
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined,
            ),
            overrides = RepositoryOverrides(
                store = store,
                projectDao = dao,
                mediaRefDao = FakeMediaRefDaoForBackup()
            ),
        )

    @Test
    fun `main undecodable with valid backup opens the backup`() = runTest {
        val dir = kotlin.io.path.createTempDirectory("store").toFile()
        val store = AtomicProjectStore(dir)
        val p1 = project("p1", "original")
        val dao = FakeProjectDaoForBackup()
        kotlinx.coroutines.runBlocking { dao.upsert(entityFor(p1)) }
        // Seed a good file + backup.
        store.write("p1", ProjectSerialization.serializeFile(p1))
        val repo = repoWith(store, dao)

        // Destroy ONLY the main file the way a partial/interrupted write would.
        store.projectFile("p1").writeText("{\"metadata\":{}}")

        val opened = repo.open("p1")
        assertTrue("backup must open, got $opened", opened is OpenProjectResult.Success)
        assertEquals("original", (opened as OpenProjectResult.Success).project.metadata.name)
    }

    @Test
    fun `newer schema main reports NewerSchema not the older backup`() = runTest {
        val dir = kotlin.io.path.createTempDirectory("store").toFile()
        val store = AtomicProjectStore(dir)
        val p1 = project("p1", "older")
        val dao = FakeProjectDaoForBackup()
        kotlinx.coroutines.runBlocking { dao.upsert(entityFor(p1)) }
        // Backup + main both start as the older good content.
        store.write("p1", ProjectSerialization.serializeFile(p1))
        val repo = repoWith(store, dao)

        // Now write a NEWER-schema main: envelope formatVersion 99 > CURRENT (the version
        // the file deserializer actually gates on).
        val newerJson = ProjectSerialization.serializeFile(project("p1", "newer"))
        store.projectFile("p1").writeText(newerJson.replace(FORMAT_V3, FORMAT_V99))

        val opened = repo.open("p1")
        // The backup (older, decodable) must NOT win over the newer main: the store read
        // prefers main; main decode raises ProjectVersionException → NewerSchema.
        assertTrue("newer-schema main must surface, got $opened", opened is OpenProjectResult.NewerSchema)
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

    // Minimal fakes (same interfaces as the integrity test's, trimmed to what open() touches).

    private class FakeProjectDaoForBackup : app.clipforge.data.db.ProjectDao {
        private val rows = mutableMapOf<String, app.clipforge.data.db.ProjectEntity>()
        private val all = MutableStateFlow<List<app.clipforge.data.db.ProjectEntity>>(emptyList())
        override suspend fun upsert(project: app.clipforge.data.db.ProjectEntity) {
            rows[project.id] = project
            all.value = rows.values.toList()
        }
        override fun observeAll(): Flow<List<app.clipforge.data.db.ProjectEntity>> = all
        override suspend fun get(id: String): app.clipforge.data.db.ProjectEntity? = rows[id]
        override suspend fun delete(id: String) {
            rows.remove(id); all.value = rows.values.toList()
        }
        override suspend fun rename(id: String, name: String, updatedAt: Long) {
            rows[id]?.let { rows[id] = it.copy(name = name, updatedAt = updatedAt) }
        }
        override suspend fun updateThumbnail(id: String, path: String?) = Unit
        override suspend fun updateCanvas(id: String, width: Int, height: Int, fps: Double, updatedAt: Long) = Unit
        override suspend fun updateDuration(id: String, durationMs: Long, lastEditedAt: Long) = Unit
        override fun observeDuration(id: String): Flow<Long?> = all.map { list ->
            list.firstOrNull { it.id == id }?.durationMs
        }
    }

    private class FakeMediaRefDaoForBackup : app.clipforge.data.db.MediaRefDao {
        override suspend fun upsertAll(refs: List<app.clipforge.data.db.MediaRefEntity>) = Unit
        override suspend fun upsert(ref: app.clipforge.data.db.MediaRefEntity) = Unit
        override suspend fun forProject(projectId: String): List<app.clipforge.data.db.MediaRefEntity> = emptyList()
        override suspend fun deleteForProject(projectId: String) = Unit
        override suspend fun deleteExcept(projectId: String, keep: List<String>) = Unit
        override suspend fun deleteUris(projectId: String, uris: List<String>) = Unit
    }
}
