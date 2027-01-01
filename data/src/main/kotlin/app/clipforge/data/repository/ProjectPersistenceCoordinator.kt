package app.clipforge.data.repository

import app.clipforge.core.model.export.AutoFPS
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectSchemaVersion
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.db.ProjectDao
import app.clipforge.data.db.ProjectEntity
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * ProjectPersistenceCoordinator: owns per-project write serialization and the ordered
 * persist funnel — atomic file, Room row, media references, persisted undo snapshots,
 * then fire-and-forget cover regeneration.
 *
 * P3.12: every mutating repository operation on the SAME project id runs inside that
 * project's Mutex (an in-flight autosave racing delete could re-insert a deleted row;
 * cover regeneration could resurrect a deleted jpg). Different projects persist
 * concurrently.
 */
internal class ProjectPersistenceCoordinator(
    private val store: AtomicProjectStore,
    private val projectDao: ProjectDao,
    private val ioDispatcher: CoroutineDispatcher,
    private val covers: () -> ProjectCoverManager,
    private val mediaReferences: () -> ProjectMediaReferenceManager,
    private val undoHistory: () -> ProjectUndoHistoryStorage,
) {

    private val persistLocks = ConcurrentHashMap<String, Mutex>()

    /**
     * The project ids whose persist mutex is held SOMEWHERE on the current coroutine's call
     * stack. Registered ONLY around maybeRegenerateCover's render body — the one caller that
     * can invoke USER code (the renderer) while holding the lock, which can re-enter delete()
     * (the render-completes-after-delete orphan-jpg contract). delete() consults this instead
     * of taking the lock so the non-reentrant Mutex cannot deadlock it.
     * Mutated only while the lock is held (single mutator per project).
     */
    val mutexHeldByCurrentStack: MutableSet<String> =
        java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** The per-project mutex (created on demand, one per project id). */
    fun mutexFor(projectId: String): Mutex =
        persistLocks.computeIfAbsent(projectId) { Mutex() }

    /** Runs [block] holding [projectId]'s persist mutex. */
    suspend fun <T> withProjectMutex(projectId: String, block: suspend () -> T): T =
        mutexFor(projectId).withLock { block() }

    /** Stamped persistence (updatedAt + current schema version). */
    suspend fun save(project: EditorProject) {
        persist(stamped(project))
    }

    /**
     * [save] for a caller that ALREADY HOLDS the project's persist mutex (rename does).
     * kotlinx Mutexes are not re-entrant: calling [save] from inside the held section would
     * deadlock on the same mutex.
     */
    suspend fun saveAssumingMutexHeld(project: EditorProject) {
        persistLocked(stamped(project))
    }

    /** Persist funnel guarded by the project's mutex. */
    suspend fun persist(project: EditorProject) {
        withProjectMutex(project.metadata.projectId) {
            persistLocked(project)
        }
    }

    /** The persist funnel, already inside the per-project mutex. */
    suspend fun persistLocked(project: EditorProject) {
        // The atomic FILE is written FIRST, the Room row SECOND. Serialization of the
        // WHOLE project (JSON) is CPU work that grows with the project: it moved off the
        // caller's (Main) thread too — review BUG 8.
        withContext(ioDispatcher) {
            val serialized = ProjectSerialization.serializeFile(project)
            // P3.13: validated=true — serializeFile just produced this string (decodable by
            // construction), so write() skips its full re-parse.
            store.write(project.metadata.projectId, serialized, validated = true)
        }
        val coversManager = covers()
        projectDao.upsert(
            ProjectEntity(
                id = project.metadata.projectId,
                name = project.metadata.name,
                createdAt = project.metadata.createdAt,
                updatedAt = project.metadata.updatedAt,
                // The REAL path once the jpg exists (rendered asynchronously on the first save
                // with visual media); null until then — the Home list shows the placeholder.
                thumbnailPath = coversManager.coverPathIfPresent(project.metadata.projectId),
                jsonPath = store.projectFile(project.metadata.projectId).absolutePath,
                schemaVersion = project.metadata.schemaVersion,
                // v2 denormalized columns: canvas/fps/duration for the projects list + editor
                // header WITHOUT loading the JSON. Phase 4: fps comes from the shared AutoFPS
                // policy (aligned with EditorScreen / ExportScreen), not the first video's raw
                // probe rate.
                width = project.canvas.width,
                height = project.canvas.height,
                fps = AutoFPS.resolve(project).fps.fpsDouble,
                durationMs = project.timeline.renderedDurationUs / 1_000,
                lastEditedAt = project.metadata.updatedAt,
            )
        )
        mediaReferences().sync(project)
        // The bounded undo-history snapshots FOLLOW the project file: written in the same
        // persist() run (the single funnel every autosave / create / rename goes through),
        // after the file and the Room row.
        undoHistory().persistUndoHistory(project.metadata.projectId)
        // fire-and-forget cover (re)generation — NEVER blocks the save; a failure is silent
        // and the placeholder simply stays.
        coversManager.maybeRegenerateCover(project)
    }

    private fun stamped(project: EditorProject): EditorProject = project.copy(
        metadata = project.metadata.copy(
            updatedAt = System.currentTimeMillis(),
            schemaVersion = ProjectSchemaVersion.CURRENT,
        ),
    )
}
