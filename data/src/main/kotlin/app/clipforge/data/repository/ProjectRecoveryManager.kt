package app.clipforge.data.repository

import app.clipforge.core.model.export.AutoFPS
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.db.ProjectDao
import app.clipforge.data.db.ProjectEntity
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * ProjectRecoveryManager: crash recovery of the atomic project store and reconciliation
 * of orphaned project files back into the Room index.
 */
internal class ProjectRecoveryManager(
    private val projectDao: ProjectDao,
    private val store: AtomicProjectStore,
    private val ioDispatcher: CoroutineDispatcher,
) {

    /**
     * Called at app start: verifies the .bak integrity of all known projects and restores the
     * latest good state if a main file was left corrupt, then RECONCILES orphaned project
     * files (a file whose Room row was lost by a crash between the atomic file write and the
     * Room upsert inside persist()) back into the Room index.
     */
    suspend fun recoverAfterCrash() {
        // Temp files of writes interrupted by process death. Nothing writes them at app start,
        // and the age guard would keep the files of a write that started anyway.
        kotlinx.coroutines.withContext(ioDispatcher) { store.purgeStaleTempFiles() }
        val entities = projectDao.observeAll().first()
        val knownIds = mutableSetOf<String>()
        for (entity in entities) {
            knownIds += entity.id
            // Recovery touches the store (disk I/O) — run on IO.
            val integrity = kotlinx.coroutines.withContext(ioDispatcher) { store.inspect(entity.id) }
            if (!integrity.mainOk && integrity.backupOk && integrity.content != null) {
                // Main file corrupt (interrupted save): .bak content is the last good state — already
                // served by store.read() fallback. Rewrite it as the main file.
                kotlinx.coroutines.withContext(ioDispatcher) {
                    runCatching { store.write(entity.id, integrity.content) }
                }
            }
        }
        reconcileOrphanedProjectFiles(knownIds)
    }

    /**
     * Re-inserts a Room row for every project file in the store that has NO Room record —
     * the interrupted-creation recovery (persist() writes the FILE first; a crash before the
     * upsert leaves the file orphaned and the project invisible). Conservative by contract:
     * nothing is ever DELETED, existing rows are never overwritten, and the pass is IDEMPOTENT
     * (a second run finds the ids in Room and skips). The row's name/dates come from the file's
     * own metadata — the project id and all content stay exactly as saved.
     */
    private suspend fun reconcileOrphanedProjectFiles(knownIds: Set<String>) {
        // The store owns its directory; the JSON files are the single source of truth for ids.
        val files = kotlinx.coroutines.withContext(ioDispatcher) {
            store.projectFilesInStoreDirectory()
        }
        for (file in files) {
            reconcileOrphanedFile(file, knownIds)
        }
    }

    /** Re-inserts the Room row for ONE orphaned project file, skipping every known/unreadable one. */
    private suspend fun reconcileOrphanedFile(file: java.io.File, knownIds: Set<String>) {
        val id = file.nameWithoutExtension
        if (id in knownIds) return   // already indexed — never touch an existing record
        // Read through the SAME fallback logic open() uses (main → .bak): a partially
        // written orphan with a decodable .bak still recovers its last good state.
        val content = kotlinx.coroutines.withContext(ioDispatcher) {
            runCatching { store.read(id) }.getOrNull()
        } ?: return   // undecodable/missing: leave the file untouched (never delete user data)
        // Row only — the FILE is already correct (it was fully written before the crash);
        // persisting the whole project again would re-stamp updatedAt.
        // Decode through a NULLABLE result instead of try/catch: every skip reason below
        // leaves the file untouched (conservative recovery, no user data deleted), and no
        // exception is silently swallowed.
        val project = kotlin.runCatching {
            ProjectSerialization.deserializeFile(content)
        }.getOrNull() ?: return
        // The row must describe THIS file. A payload whose project id is not the file's name
        // belongs to some other record; re-indexing it here would point that record at this file.
        if (project.metadata.projectId != id) return
        // A newer-schema file (ProjectVersionException) is deliberately skipped too: a newer
        // app must see it as-is — recovery must not guess at its row shape.
        runCatching {
            projectDao.upsert(
                ProjectEntity(
                    id = project.metadata.projectId,
                    name = project.metadata.name,
                    createdAt = project.metadata.createdAt,
                    updatedAt = project.metadata.updatedAt,
                    thumbnailPath = null,
                    jsonPath = store.projectFile(project.metadata.projectId).absolutePath,
                    schemaVersion = project.metadata.schemaVersion,
                    width = project.canvas.width,
                    height = project.canvas.height,
                    // Phase 4: the SAME AutoFPS policy the Editor/Export screens use — Home
                    // summaries can no longer disagree with the editing frame rate.
                    fps = AutoFPS.resolve(project).fps.fpsDouble,
                    durationMs = project.timeline.renderedDurationUs / 1_000,
                    lastEditedAt = project.metadata.updatedAt,
                )
            )
        }
    }
}
