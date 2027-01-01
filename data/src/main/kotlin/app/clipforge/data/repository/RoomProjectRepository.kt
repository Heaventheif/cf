package app.clipforge.data.repository

import android.content.Context
import app.clipforge.core.model.AutoSaveState
import app.clipforge.core.model.OpenProjectResult
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.ProjectSummary
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectCoverRenderer
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.core.model.serialization.ProjectVersionException
import app.clipforge.data.db.ClipForgeDatabase
import app.clipforge.data.db.MediaRefDao
import app.clipforge.data.db.ProjectDao
import app.clipforge.data.db.UndoHistoryDao
import app.clipforge.data.storage.AtomicProjectStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Test / composition-root seams of [RoomProjectRepository]. Every override is optional; the
 * production composition root supplies the prebuilt database + cover renderer, plain JVM tests
 * supply fakes for the atomic store and the DAOs (no Android/Robolectric).
 */
data class RepositoryOverrides(
    /** The composition root's prebuilt database (Phase 1.2); null in tests with injected DAOs. */
    val database: ClipForgeDatabase? = null,
    val store: AtomicProjectStore? = null,
    val projectDao: ProjectDao? = null,
    val mediaRefDao: MediaRefDao? = null,
    // Test seam: the undo-history DAO (the edit_snapshots table).
    val undoHistoryDao: UndoHistoryDao? = null,
    // Seams: cover rendering (implemented in :media, passed by the composition root; null
    // in JVM tests or when generation is disabled) and the covers directory (injected by tests;
    // filesDir/projects otherwise).
    val coverRenderer: ProjectCoverRenderer? = null,
    val coversDir: File? = null,
)

/**
 * Concrete ProjectRepository: Room index + atomic JSON files. The repository coordinates
 * CRUD/listing/recovery and delegates to:
 * - [ActiveProjectSessionCoordinator]: active session pair, undo/redo application, autosave;
 * - [ProjectPersistenceCoordinator]: per-project write serialization + ordered persist funnel;
 * - [ProjectRecoveryManager], [ProjectUndoHistoryStorage],
 *   [ProjectMediaReferenceManager], [ProjectCoverManager].
 * Test seam: [overrides] accepts fakes for the atomic store and the DAOs (plain JUnit, no
 * Android/Robolectric); the public constructor builds the real Room database as before.
 */
class RoomProjectRepository(
    context: Context?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** Test / composition-root overrides (database, fakes, cover renderer). */
    overrides: RepositoryOverrides = RepositoryOverrides(),
    /** Diagnostics sink. The default swallows the "not mocked" throw of plain JVM tests. */
    private val logger: (String, Throwable?) -> Unit = { message, error ->
        runCatching { android.util.Log.w("ClipForgeRepo", message, error) }
    },
    /** Dispatcher for blocking file I/O; tests inject a TestDispatcher for determinism. */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ProjectRepository {

    private val appContext: Context? = context?.applicationContext

    // Test seam unaffected: a null context with injected DAOs never touches this database.
    // Phase 1.2: the composition root injects the ONE prebuilt database — no process-global
    // provider lookup anymore.
    private val db: ClipForgeDatabase? = overrides.database
        ?: context?.let { app.clipforge.data.db.ClipForgeDatabase.build(it) }

    private val store: AtomicProjectStore = overrides.store ?: AtomicProjectStore(
        appContext!!.getFileStreamPath("projects").apply { mkdirs() }
    )

    private val projectDao: ProjectDao = overrides.projectDao ?: db!!.projectDao()
    private val mediaRefDao: MediaRefDao = overrides.mediaRefDao ?: db!!.mediaRefDao()

    // undo/redo history persistence (edit_snapshots). Nullable on purpose — the JVM repository
    // tests that predate 3.6 inject only the project/media DAOs; with no undo DAO the feature is a
    // silent no-op (never a crash).
    private val undoHistoryDao: UndoHistoryDao? = overrides.undoHistoryDao ?: db?.undoHistoryDao()
    private val coverRenderer: ProjectCoverRenderer? = overrides.coverRenderer
    private val injectedCoversDir: File? = overrides.coversDir

    private val recovery = ProjectRecoveryManager(projectDao, store, ioDispatcher)

    /** Frees persisted URI grants of media no project references any more. */
    private val grantReleaser = PersistedGrantReleaser(
        appContext = appContext,
        logger = logger,
        allProjectIds = { projectDao.observeAll().first().map { it.id }.toSet() },
        urisOfProject = { id -> mediaRefDao.forProject(id).mapTo(HashSet()) { it.uri } },
    )

    private val mediaReferences = ProjectMediaReferenceManager(
        mediaRefDao = mediaRefDao,
        appContext = appContext,
        logger = logger,
        grantReleaser = grantReleaser,
    )

    /**
     * Owns the per-project write locks and the persist funnel. Lazy because the cover and
     * undo-history managers receive the locks this coordinator owns; the providers break the
     * initialization cycle.
     */
    private val persistence: ProjectPersistenceCoordinator by lazy {
        ProjectPersistenceCoordinator(
            store = store,
            projectDao = projectDao,
            ioDispatcher = ioDispatcher,
            covers = { covers },
            mediaReferences = { mediaReferences },
            undoHistory = { undoHistory },
        )
    }

    /** Persisted undo-history storage (bounded snapshots), serialized by [persistence]. */
    private val undoHistory: ProjectUndoHistoryStorage by lazy {
        ProjectUndoHistoryStorage(
            undoHistoryDao = undoHistoryDao,
            db = db,
            activeSessionFor = { pid -> sessions.sessionFor(pid) },
            mutexFor = { pid -> persistence.mutexFor(pid) },
            logger = logger,
        )
    }

    private val covers: ProjectCoverManager by lazy {
        ProjectCoverManager(
            coverRenderer = coverRenderer,
            coversDir = injectedCoversDir ?: appContext?.let { ProjectCovers.coversDir(it.filesDir) },
            scope = scope,
            projectDao = projectDao,
            mutexFor = { pid -> persistence.mutexFor(pid) },
            mutexHeldByCurrentStack = persistence.mutexHeldByCurrentStack,
            ioDispatcher = ioDispatcher,
        )
    }

    /**
     * Single owner of the active editing session (immutable projectId/session pair),
     * undo/redo application and the autosave pipeline; persistence goes through [persistence].
     */
    private val sessions = ActiveProjectSessionCoordinator(
        scope = scope,
        saveProject = { project -> persistence.save(project) },
    )

    // Autosave state exposed to the UI (silent indicator).
    override val autosaveState: StateFlow<AutoSaveState> = sessions.autosaveState

    /**
     * DEFECT #9: the ON_STOP / onCleared flush on the repository's own long-lived scope.
     * Bounded backoff retries live inside SessionAutosaveCoordinator.flushForStop.
     */
    override fun flushPendingEdits() = sessions.flushPendingEdits()

    // CRUD

    override suspend fun create(name: String): EditorProject {
        val now = System.currentTimeMillis()
        val project = EditorProject(
            metadata = ProjectMetadata(
                projectId = UUID.randomUUID().toString(),
                name = name,
                createdAt = now,
                updatedAt = now,
            ),
        )
        persistence.persist(project)
        return project
    }

    /**
     * Create a project whose initial state was ALREADY BUILT in memory (Home's instant creation
     * assembles the first clip + canvas on a standalone EditingSession first, so the creation
     * steps never reach the Undo stack — the user must not be able to "undo" into an empty
     * project).
     */
    override suspend fun createInitial(project: EditorProject): EditorProject {
        // DEFECT #10 (createInitial coverage): flushing the OUTGOING project (A) inside
        // openSession() threw straight through createInitial with a raw IOException while A's
        // unsaved data was already considered "switched away". Flush A in its OWN error path
        // first: on failure, throw the SAVE failure (A's session + unsaved data stay intact
        // — session/coordinator were never moved), so the caller surfaces "save failed", not
        // "creation failed" and not silent loss.
        // ONE read of the active pair: a concurrent delete() clearing it between the null
        // check and the flush must not tear the decision.
        val outgoing = sessions.current()
        if (outgoing != null && sessions.hasPendingWork()) {
            try {
                sessions.saveNow()
            } catch (flushFailure: Exception) {
                logger("Pending changes of ${outgoing.projectId} could not be flushed before creating", flushFailure)
                throw flushFailure
            }
        }
        // Written FIRST, before any session state moves (the file is the source of truth — same
        // ordering as create() followed by open()). persistUndoHistory() is still a no-op for this id
        // while the session belongs to another project (or none), so no undo rows are ever written for
        // the setup state itself.
        persistence.persist(project)
        // Then bind the coordinator handle and swap the session — PAIRED inside the coordinator's
        // critical section: the handle install and the active pair publish as ONE indivisible
        // update, so no edit()/autosave can observe the pair torn. activate() also flushes the
        // outgoing session's pending edits first, with the session still pointing there, so
        // nothing is lost.
        sessions.activate(project.metadata.projectId, project)
        // The new session's undo snapshots were never written (and must not
        // be): reset so the next save writes rows for USER edits only. Guarded by the
        // NEW project's mutex: a concurrent persist() of this id must not observe the
        // reset half-applied (tracker cleared, revision still stale — or the reverse).
        persistence.withProjectMutex(project.metadata.projectId) {
            undoHistory.resetForNewSession()
        }
        return project
    }

    override suspend fun open(projectId: String): OpenProjectResult {
        // Same-project reopen with a live session: flush the pending debounce (it holds unsaved edits)
        // and return the ACTIVE session — newer than disk when an autosave was pending — instead
        // of discarding it and the whole undo history. ONE read of the immutable pair: the old
        // two-field read could see a session whose project id belonged to a concurrent swap (and
        // `session!!` NPE'd when delete() cleared it between the check and the dereference).
        val current = sessions.current()
        if (current?.projectId == projectId) {
            // Flush ONLY when the debounce actually holds something: an unconditional saveNow would
            // rewrite a CLEAN session's file (and re-stamp its updatedAt) on every same-project reopen.
            if (sessions.hasPendingWork()) {
                try {
                    sessions.saveNow()
                } catch (flushFailure: Exception) {
                    // DEFECT #10 (same-project variant): the session and its unsaved edits STAY
                    // (still the active session — success returns it below, newer than disk).
                    logger("Pending changes could not be flushed", flushFailure)
                }
            }
            return OpenProjectResult.Success(current.session.project)
        }
        if (current != null && sessions.hasPendingWork()) {
            // DEFECT #10: flushing the OUTGOING project (A) is its OWN error path. A failing
            // flush must keep A's session + unsaved data in memory and surface a DISTINCT
            // SaveFailed(A) result — it must NOT fall into the generic catch below, which
            // reported B as Corrupted while B's file is perfectly fine.
            val outgoingId = current.projectId
            val flushError = try {
                sessions.saveNow()
                null
            } catch (flushFailure: Exception) {
                // The pending state is restored by saveNow; the unsaved edits stay in the
                // session — reachable until the user resolves the save.
                flushFailure
            }
            if (flushError != null) {
                // Injected logger: this path is JVM-unit-tested and android.util.Log is not
                // mocked in plain JUnit and would crash the test JVM.
                logger("Pending changes of $outgoingId could not be flushed before switching", flushError)
                return OpenProjectResult.SaveFailed(outgoingId)
            }
        }
        // Read + validate the NEW project BEFORE any session state switches.
        val entity = projectDao.get(projectId) ?: return OpenProjectResult.NotFound(projectId)
        // File read (blocking I/O) must hop to IO: open() is called from viewModelScope (Main) —
        // StrictMode flags this and cloud-sourced content URIs make it an ANR risk.
        val content = withContext(ioDispatcher) { store.read(projectId) }
            ?: return OpenProjectResult.Corrupted(projectId)
        return try {
            val project = ProjectSerialization.deserializeFile(content)
            // Validated: NOW swap the coordinator handle and the session — PAIRED inside
            // the coordinator's critical section, never torn apart.
            sessions.activate(projectId, project)
            // Restore the persisted undo history ONLY when its newest snapshot still matches this exact
            // file revision (see restoreUndoHistory); anything else is silently discarded.
            undoHistory.restoreUndoHistory(projectId, project)
            OpenProjectResult.Success(project)
        } catch (e: ProjectVersionException) {
            // A NEWER-schema MAIN file is reported as-is — NEVER silently replaced by an older
            // backup (the user's newer data must stay visible as "needs a newer app", not be
            // reverted). store.read() already preferred the main file when both are decodable;
            // a main that is newer-schema but a backup that is older WOULD decode in read() —
            // so distinguish here: only when the MAIN file itself decodes-but-is-newer do we
            // surface NewerSchema; an undecodable main with an older backup is Corrupted path.
            OpenProjectResult.NewerSchema(e.fileVersion)
        } catch (e: Exception) {
            // CrashRecovery path: try the .bak explicitly before giving up. store.inspect does disk I/O —
            // hop to IO like the read above it (open() runs on the caller's dispatcher).
            val bak = withContext(ioDispatcher) { store.inspect(projectId) }
            if (bak.content != null) {
                runCatching {
                    val project = ProjectSerialization.deserializeFile(bak.content)
                    sessions.activate(projectId, project)
                    undoHistory.restoreUndoHistory(projectId, project)
                    OpenProjectResult.Success(project)
                }.getOrElse { OpenProjectResult.Corrupted(projectId) }
            } else {
                OpenProjectResult.Corrupted(projectId)
            }
        }
    }

    override suspend fun save(project: EditorProject) {
        persistence.save(project)
    }

    /**
     * P3.12: READ-ONLY load — no session flush/swap (open() does all of that), no undo-history
     * restore, no cover regeneration. Reads the atomic file under the SAME per-project monitor
     * as write() so a concurrent autosave's rotation can never be observed half-done.
     */
    override suspend fun loadSnapshot(projectId: String): EditorProject? {
        val content = withContext(ioDispatcher) { store.read(projectId) }
            ?: return null
        return try {
            ProjectSerialization.deserializeFile(content)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null   // unreadable/newer-schema file: not archivable from this caller's view
        }
    }

    override suspend fun delete(projectId: String) {
        // Refused before anything is deleted: the cover and the imported media tree are paths
        // built from the id, and an id that could not name a store file must never reach them.
        require(AtomicProjectStore.isSafeProjectId(projectId)) { "Unsafe project id." }
        // RE-ENTRANCY (the mid-render delete): a cover render's user hook can fire delete
        // while the render body holds this project's non-reentrant mutex — a plain
        // withProjectMutex would suspend forever. The set only ever holds ids whose render
        // is in flight ON THIS CALL STACK, so this branch is the re-entrant case and the
        // idempotent cleanup runs unlocked; every other caller takes the lock normally.
        if (projectId in persistence.mutexHeldByCurrentStack) {
            deleteLocked(projectId)
        } else {
            persistence.withProjectMutex(projectId) {
                deleteLocked(projectId)
            }
        }
    }

    private suspend fun deleteLocked(projectId: String) {
        // Capture BEFORE discarding the session below: only deleting the ACTIVE project may
        // reset the repository-wide undo tracking state.
        val wasActive = sessions.current()?.projectId == projectId
        // A pending autosave for a DELETED project is discarded first (the session-pinned task would
        // be a no-op anyway after the session is cleared, but discarding avoids a save racing the file
        // deletion). ONE atomic clear of the pair.
        if (sessions.current()?.projectId == projectId) {
            // PAIRED with the handle clear inside the coordinator's critical section —
            // the active pair and the coordinator's id never disagree.
            sessions.discard(projectId)
        }
        // P3.12: delete() holds the same per-project mutex persist() does — an in-flight
        // autosave of THIS project now WAITS for delete to finish first (or finished before
        // it), never re-inserting the row afterwards.
        projectDao.delete(projectId)
        // Captured before the rows go: the project's media URIs decide which persisted
        // grants this delete may release (none of them once the rows are gone). Skipped
        // without a Context (JVM tests): there is no grant to release there.
        val projectUris = if (appContext != null) mediaRefDao.forProject(projectId).map { it.uri } else emptyList()
        mediaRefDao.deleteForProject(projectId)
        // The project no longer references its media: free the persisted URI grants the
        // imports took (kept while another project still uses the same file).
        grantReleaser.releaseUnused(projectUris, projectId)
        // The undo history dies with the project. The Room FK (ON DELETE CASCADE) already drops the
        // rows in production; the explicit clear is for the fake-DAO tests and for installs where the
        // DAO write raced the delete — never a crash either way.
        try {
            undoHistoryDao?.clearForProject(projectId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        // In-memory undo persistence state for THIS project dies with it. Without this
        // clear a same-id future project (tests, restored archives reusing an id) would
        // compute incremental diffs against seq mappings from the DELETED history, and
        // persistedUndoRevision would tell restoreUndoHistory a stale chain matches.
        // Reset repository-wide undo tracking ONLY when the ACTIVE project is deleted:
        // deleting an inactive project runs under THAT project's mutex and used to race
        // the active project's persistUndoHistory (shared IdentityHashMaps). persistLocks
        // keeps its entry: removing it let a coroutine that already captured the old Mutex
        // race a newly created one for the same project id.
        if (wasActive) {
            undoHistory.resetAll()
        }
        // The cover regeneration guard dies with the project too (a same-id future
        // project would otherwise wrongly skip rendering a fresh cover).
        covers.onProjectDeleted(projectId)
        // File deletions (main + .bak, cover jpg, imported/ tree). Kept SYNCHRONOUS:
        // delete() is a rare, user-initiated call already serialized under this
        // project's mutex, and its completion contract ("the files are gone when it
        // returns") is what the mid-render-race cleanup above relies on.
        store.delete(projectId)   // main + .bak under the store's per-project monitor
        covers.deleteCoverFile(projectId)
        // app-owned media imported from an archive (files under imported/<projectId>/) is
        // exclusive to THIS project by construction (a fresh UUID per import), so the
        // whole tree goes.
        appContext?.let { ctx ->
            runCatching {
                File(ctx.filesDir, "imported/$projectId").deleteRecursively()
            }
        }
    }

    /**
     * fix: rename must be consistent EVERYWHERE — the DB row, the serialized project file, and the
     * ACTIVE session. P3.12: the whole rename runs under the project's persist mutex — it can no
     * longer interleave with a concurrent autosave of the same project.
     */
    override suspend fun rename(projectId: String, name: String) =
        persistence.withProjectMutex(projectId) {
            if (name.isBlank()) return@withProjectMutex
            // Cancel the pending autosave FIRST (a stale task must not re-write the previous
            // name between the session rename and the file save).
            val activeSession = sessions.sessionFor(projectId)
            if (activeSession != null) {
                val renamed = activeSession.project.copy(
                    metadata = activeSession.project.metadata.copy(name = name),
                )
                // Re-stamp through the session so subsequent edits/autosaves carry the new name.
                activeSession.replaceProjectPreservingHistory(renamed)
                // The mutex is HELD here — the non-re-entrant saveAssumingMutexHeld keeps the
                // save callback from deadlocking on the same mutex.
                sessions.saveNow { project -> persistence.saveAssumingMutexHeld(project) }
            } else {
                val entity = projectDao.get(projectId) ?: return@withProjectMutex
                // The file read is disk I/O — off the caller thread.
                val content = withContext(ioDispatcher) { store.read(projectId) }
                if (content != null) {
                    runCatching {
                        val project = ProjectSerialization.deserializeFile(content)
                        // DEADLOCK FIX (review :data #1): this branch runs INSIDE the
                        // withProjectMutex held by rename() — save() would re-enter the
                        // non-reentrant mutex and hang forever. Persist without re-taking it.
                        persistence.saveAssumingMutexHeld(
                            project.copy(metadata = project.metadata.copy(name = name)),
                        )
                    }.onFailure {
                        // File unreadable: still fix the listing; open() will run
                        // its own corrupted-project recovery path.
                        projectDao.rename(projectId, name, System.currentTimeMillis())
                    }
                } else {
                    projectDao.rename(projectId, name, System.currentTimeMillis())
                }
                // entity is non-null by the early return above (keeps compiler happy).
                require(entity.id == projectId)
            }
        }

    override fun observeSummaries(): Flow<List<ProjectSummary>> =
        projectDao.observeAll().map { entities ->
            // Pass through the canvas/fps/duration columns Room has stored since v2 — Home renders them in
            // each row. (Plain .map — the old manual flow { collect { emit } } wrapper was
            // boilerplate with identical semantics.)
            entities.map {
                ProjectSummary(
                    id = it.id,
                    name = it.name,
                    createdAt = it.createdAt,
                    updatedAt = it.updatedAt,
                    thumbnailPath = it.thumbnailPath,
                    schemaVersion = it.schemaVersion,
                    width = it.width,
                    height = it.height,
                    fps = it.fps,
                    durationMs = it.durationMs,
                )
            }
        }

    // Session management

    override fun activeSession(): EditingSession? = sessions.activeSession()

    /** Id of the project the active session belongs to, or null. */
    override fun activeSessionProjectId(): String? = sessions.activeSessionProjectId()

    /** Applies an edit within the session, marks dirty, schedules autosave. */
    override fun edit(command: EditingCommand): EditorProject? = sessions.edit(command)

    override fun undo(): EditorProject? = sessions.undo()

    override fun redo(): EditorProject? = sessions.redo()

    // AutoSave: debounced, session-pinned — a task for project A can never save B's data.

    fun scheduleAutosave(debounceMs: Long = DEFAULT_DEBOUNCE_MS) =
        sessions.scheduleAutosave(debounceMs)

    /** Immediate save — called before heavy operations and before export/background. */
    override suspend fun saveNow() = sessions.saveNow()

    // Crash recovery

    suspend fun recoverAfterCrash() = recovery.recoverAfterCrash()

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 1_500L

        /** P3.12: SQLite's default host-parameter ceiling (999) minus headroom. */
        const val SQLITE_IN_CLAUSE_LIMIT = 900

        // persisted-undo bounds. 51 stored states = 50 undo steps (one row per step's result + the
        // base state before the oldest surviving step); the 51st step evicts the oldest row(s).
        const val MAX_UNDO_SNAPSHOT_STATES = 51
        const val MAX_UNDO_SNAPSHOT_TOTAL_CHARS = 2_000_000
    }
}
