package app.clipforge.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.command.SnapshotCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.db.ClipForgeDatabase
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Phase 0 critical-data-safety regression: a REAL Room database (in-memory, Robolectric)
 * proves that re-saving a project whose revision did not change no longer wipes the
 * edit_snapshots rows.
 *
 * Root cause being guarded against: ProjectDao.upsert used OnConflictStrategy.REPLACE,
 * which SQLite implements as DELETE + INSERT; the DELETE fired edit_snapshots'
 * ON DELETE CASCADE, and persistUndoHistory's unchanged-revision early-return then skipped
 * rewriting the (now gone) rows — every export/startup saveNow() silently erased the
 * persisted undo history.
 */
@RunWith(RobolectricTestRunner::class)
class RoomProjectRepositoryUpsertCascadeTest {

    private lateinit var db: ClipForgeDatabase
    private lateinit var store: AtomicProjectStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ClipForgeDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dir = File.createTempFile("clipforge-upsert-cascade", null)
        assertTrue(dir.delete())
        assertTrue(dir.mkdirs())
        store = AtomicProjectStore(dir)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun project(id: String) = EditorProject(
        metadata = ProjectMetadata(projectId = id, name = "p-$id", createdAt = 1L, updatedAt = 1L),
    )

    private fun renameEdit(p: EditorProject, name: String) = SnapshotCommand(
        "rename to $name",
        before = p,
        after = p.copy(
            metadata = p.metadata.copy(name = name),
            extras = mapOf("step" to kotlinx.serialization.json.JsonPrimitive(name)),
        ),
    )

    /** DAO level: upserting an existing project row must NOT cascade-delete its snapshots. */
    @Test
    fun daoUpsertOnExistingProjectKeepsEditSnapshotRows() = runBlocking {
        val dao = db.projectDao()
        val entity = app.clipforge.data.db.ProjectEntity(
            id = "p1", name = "p1", createdAt = 1L, updatedAt = 1L,
            thumbnailPath = null, jsonPath = "/tmp/p1.json", schemaVersion = 4,
        )
        dao.upsert(entity)
        repeat(3) { i ->
            db.undoHistoryDao().insert(
                app.clipforge.data.db.entity.EditSnapshotEntity(
                    projectId = "p1", seq = (i + 1).toLong(), actionLabel = "step",
                    layersJson = ProjectSerialization.serialize(project("p1")),
                    createdAt = 1L,
                )
            )
        }
        assertEquals(3, db.undoHistoryDao().newest("p1", 100).size)

        // Re-save with a NEW updatedAt stamp — the unchanged-revision saveNow() pattern.
        dao.upsert(entity.copy(name = "p1-renamed", updatedAt = 2L))

        // REPLACE semantics would have deleted the projects row (firing the cascade);
        // @Upsert UPDATEs in place and the history survives.
        assertEquals("upsert must not cascade-wipe edit_snapshots", 3, db.undoHistoryDao().newest("p1", 100).size)
        assertEquals("p1-renamed", dao.get("p1")!!.name)
    }

    /** Repository level: saveNow() twice on an unchanged revision preserves all rows. */
    @Test
    fun saveNowTwiceOnUnchangedRevisionPreservesUndoHistory() = runBlocking {
        val repo = RoomProjectRepository(
            context = null,
            scope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined),
            overrides = RepositoryOverrides(
                store = store,
                projectDao = db.projectDao(),
                mediaRefDao = db.mediaRefDao(),
                undoHistoryDao = db.undoHistoryDao()
            ),
        )
        val base = project("p1")
        store.write("p1", ProjectSerialization.serializeFile(base))
        db.projectDao().upsert(
            app.clipforge.data.db.ProjectEntity(
                id = "p1", name = "p1", createdAt = 1L, updatedAt = 1L,
                thumbnailPath = null, jsonPath = "/tmp/p1.json", schemaVersion = 4,
            )
        )
        assertTrue(repo.open("p1") is OpenProjectResult.Success)

        var current = base
        repeat(2) { i ->
            val next = current.copy(
                metadata = current.metadata.copy(name = "e${i + 1}"),
                extras = mapOf("step" to kotlinx.serialization.json.JsonPrimitive("e${i + 1}")),
            )
            repo.edit(renameEdit(current, "e${i + 1}"))
            current = next
        }
        repo.saveNow()
        assertEquals(3, db.undoHistoryDao().newest("p1", 100).size)

        // The unchanged-revision re-save (exactly what runExport()/startup flush do).
        repo.saveNow()

        // With REPLACE upserts this was 0 (cascade wipe + early-return skip).
        assertEquals(
            "unchanged-revision saveNow() must preserve edit_snapshots",
            3,
            db.undoHistoryDao().newest("p1", 100).size,
        )
        assertTrue("undo still works after the re-save", repo.activeSession()!!.canUndo)
    }
}
