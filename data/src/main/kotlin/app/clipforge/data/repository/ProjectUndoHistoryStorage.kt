package app.clipforge.data.repository

import androidx.room.withTransaction
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.db.ClipForgeDatabase
import app.clipforge.data.db.UndoHistoryDao
import app.clipforge.data.db.entity.EditSnapshotEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * ProjectUndoHistoryStorage: bounded persisted undo-history snapshots (restore + incremental
 * persist) kept separate from the Room/archive repository.
 */
internal class ProjectUndoHistoryStorage(
    private val undoHistoryDao: UndoHistoryDao?,
    private val db: ClipForgeDatabase?,
    private val activeSessionFor: (String) -> EditingSession?,
    private val mutexFor: (String) -> Mutex,
    private val logger: (String, Throwable?) -> Unit,
) {

    @Volatile private var persistedUndoRevision = -1L
    private val undoTracker = PersistedUndoTracker()
    private val undoJsonCache = IdentityBoundedCache<EditorProject, String>(
        RoomProjectRepository.MAX_UNDO_SNAPSHOT_STATES * 2,
    )

    /** One bounded-window state with its serialized JSON (built newest-first, then reversed). */
    private data class Windowed(val state: EditorProject, val json: String)

    /** Reset the in-memory undo persistence state for a fresh session (createInitial). */
    fun resetForNewSession() {
        persistedUndoRevision = -1L
        undoTracker.reset()
        // The serialized-JSON cache is keyed by project identity: after a switch the previous
        // project's entries are unreachable but kept the previous project alive until full.
        undoJsonCache.clear()
    }

    /** Drop all in-memory undo state when the active project is deleted. */
    fun resetAll() {
        undoTracker.reset()
        undoJsonCache.clear()
        persistedUndoRevision = -1L
    }

    // Persisted undo history (bounded snapshots)

    /**
     * SHA-256 of the project content with the volatile `metadata.updatedAt` ZEROED. A pure re-save
     * re-stamps updatedAt and must NOT invalidate the history; every real content change (any
     * field but the stamp) does.
     */
    private fun revisionHash(project: EditorProject): String {
        val normalized = project.copy(metadata = project.metadata.copy(updatedAt = 0L))
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(ProjectSerialization.serialize(normalized).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Restore the persisted undo history into the freshly opened session, ONLY when the newest
     * snapshot's revision hash matches the project just loaded from the file (the file was never
     * written after the last snapshot).
     */
    suspend fun restoreUndoHistory(projectId: String, project: EditorProject) {
        // The reset/restore below mutates the SAME tracker+revision fields persistUndoHistory
        // reads — both must be serialized under the project's persist mutex, or a concurrent
        // autosave (early in open()) interleaves with the restore and leaves the tracker
        // holding rows for a chain the revision no longer describes. The DAO reads/rows
        // stay inside the lock too: the map must reflect exactly what the restore wrote.
        mutexFor(projectId).withLock {
            restoreUndoHistoryLocked(projectId, project)
        }
    }

    private suspend fun restoreUndoHistoryLocked(projectId: String, project: EditorProject) {
        persistedUndoRevision = -1L
        undoTracker.reset()
        val dao = undoHistoryDao ?: return
        var restoredRows: List<EditSnapshotEntity>? = null
        val states = try {
            val rows = dao.newest(projectId, RoomProjectRepository.MAX_UNDO_SNAPSHOT_STATES)
            if (rows.size < 2) null else {
                // Ascending seq (oldest first). deserialize() migrates old row schemas and THROWS on a newer
                // one — the whole history is then discarded below, never crashed on.
                val chain = rows.asReversed().map { ProjectSerialization.deserialize(it.layersJson) }
                if (revisionHash(chain.last()) != revisionHash(project)) null else {
                    restoredRows = rows
                    chain
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null   // unparseable row etc.: silent discard
        }
        if (states == null) {
            // The mismatched/unrestorable chain is discarded; a clear failure is logged, not
            // swallowed silently (P4.20) — the rows simply get retried at the next open().
            try {
                dao.clearForProject(projectId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                logger("Stale undo history for $projectId could not be cleared (retry at next open)", e)
            }
            return
        }
        // ONE read of the pair: the session this history is restored into must be the same
        // one whose project was just deserialized above.
        activeSessionFor(projectId)?.restoreUndoStack(states)
        // Rows are already exactly this chain: the next unchanged save skips.
        persistedUndoRevision = activeSessionFor(projectId)?.revision ?: -1L
        // Phase 4: rebuild the incremental-persistence identity map. The restored chain is
        // [states[0] .. states[M-2], currentProjectInstance] — chain position M-1 is the
        // CURRENT project instance, which corresponds BY VALUE to the newest row (the
        // revision-hash gate above just guaranteed the equality).
        restoredRows?.let { rows ->
            // ASCENDING-seq insertion: rows come newest-FIRST from dao.newest(), but the
            // tracker's `order` deque (and forgetAfter's early break / keepNewest's
            // removeFirst eviction) assumes entries were recorded oldest-first. Recording
            // in dao order (descending seq) left stale rows behind / evicted the wrong end
            // after a restart + undo + edit. asReversed() restores the ascending invariant.
            rows.asReversed().forEachIndexed { idx, row ->
                val chainIndex = idx                       // oldest-first == chain order
                val state = if (chainIndex == rows.size - 1) project else states[chainIndex]
                undoTracker.record(state, row.seq)
            }
        }
    }

    /**
     * Write the session's undo chain as bounded snapshots, together with the project file
     * persist() has just written: the NEWEST snapshot always holds the file's revision (that is
     * what restore's hash gate checks).
     *
     * Persistence-order contract: the revision is marked persisted ONLY AFTER every row is
     * committed. A failing DB operation leaves [persistedUndoRevision] untouched, so the next
     * save retries (the DB is never left holding a partial chain that memory believes is
     * persisted), and the tracker is reset so the retry performs a clean full rewrite.
     *
     * Phase 4 — INCREMENTAL writes: the chain only mutates at the TAIL (edits append states,
     * undo truncates them) and the bounded window prunes at the HEAD, so the already-persisted
     * states form ONE contiguous run inside the window. The common autosave therefore writes
     * ONLY the newly appended states, drops the un-chained tail rows (deleteAfter) and prunes
     * the head (pruneOlderThan) — instead of clear + up-to-51 re-INSERTs (~2 MB) per save.
     * Non-contiguous diffs fall back to the original full rewrite.
     */
    suspend fun persistUndoHistory(projectId: String) {
        val dao = undoHistoryDao ?: return
        // ONE read of the immutable pair: the session AND its project id must agree (the
        // old two-field check could pass for a session already swapped to another project).
        val s = activeSessionFor(projectId) ?: return   // not this session's save
        try {
            val snapshot = s.undoSnapshot()
            if (snapshot.revision == persistedUndoRevision) return
            val chain = snapshot.states
            if (chain.size < 2) {
                // P4.20: the user undid back to the ROOT state — no restorable steps remain,
                // but stale rows for the deeper states must not linger in edit_snapshots.
                clearHistory(dao, projectId, snapshot.revision)
                return
            }
            val window = windowedChain(chain).reversed()   // → oldest-first
            if (window.size < 2) {
                // The char cap trimmed the window below the restorable minimum (restore's
                // gate needs ≥2 rows). A single-row chain can never be restored — clear the
                // table instead of writing an unrestorable row and leaving older stale
                // snapshots behind it.
                clearHistory(dao, projectId, snapshot.revision)
                return
            }
            val persistedRun = longestPersistedRun(window)
            val incremental = persistedRun != null &&
                undoTracker.seqsIncreaseInOrder(
                    window.subList(persistedRun.first, persistedRun.last + 1).map { it.state },
                )
            if (incremental) {
                val runEnd = persistedRun!!.last
                val runEndSeq = undoTracker.seqOf(window[runEnd].state)!!
                runTrackerTransaction { writeIncremental(dao, projectId, window, runEnd, runEndSeq) }
            } else {
                runTrackerTransaction { writeFull(dao, projectId, window) }
            }
            // Mark persisted only now: any DB failure above leaves the field where it was,
            // so the revision stays "dirty" and the next save retries.
            persistedUndoRevision = snapshot.revision
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Cancellation mid-transaction: the tracker was already reset by the inner
            // catch (or the transaction never ran) — a clean full rewrite follows.
            throw e   // cancellation must propagate (structured concurrency)
        } catch (e: Exception) {
            // P4.20: never SILENTLY swallow a database failure. The revision deliberately
            // stays un-persisted so the next save retries (above), and the failure is logged
            // for diagnosis. The tracker is RESET here (not just on the transaction paths):
            // a failure BEFORE the transaction (serialization, dao.nextSeq, …) could have
            // left partially-updated seq mappings — a clean full rewrite on the next save
            // must start from an empty tracker.
            undoTracker.reset()
            logger("Undo history for $projectId could not be persisted (retry on next save)", e)
        }
    }

    /**
     * Drops every undo row of the project and marks [revision] persisted. The revision is
     * marked persisted ONLY when the clear SUCCEEDS: a swallowed clear failure would leave
     * stale rows on disk forever (the next saves see "already persisted" and never retry),
     * and restoreUndoHistory's hash gate would then resurrect a history the user already
     * rewound past.
     */
    private suspend fun clearHistory(dao: UndoHistoryDao, projectId: String, revision: Long) {
        dao.clearForProject(projectId)
        undoTracker.reset()
        persistedUndoRevision = revision
    }

    /**
     * Builds the bounded newest-first window from [chain]: same caps as before (count + total
     * chars). The identity cache serializes ONLY states not seen before — the undo chain holds
     * the SAME EditorProject instances across saves (see P3.13). Consecutive duplicate
     * instances are collapsed (a NO-OP command leaves the chain holding the SAME instance
     * twice; persisting it twice wastes budget).
     */
    private fun windowedChain(chain: List<EditorProject>): List<Windowed> {
        val window = ArrayList<Windowed>(RoomProjectRepository.MAX_UNDO_SNAPSHOT_STATES)   // newest-first
        var totalChars = 0
        var lastAddedIdentity: EditorProject? = null
        var full = false
        var i = chain.lastIndex
        while (i >= 0 && !full && window.size < RoomProjectRepository.MAX_UNDO_SNAPSHOT_STATES) {
            val state = chain[i]
            if (state !== lastAddedIdentity) {
                lastAddedIdentity = state
                val json = undoJsonCache.getOrPut(state) { ProjectSerialization.serialize(state) }
                val fits = if (window.isEmpty()) {
                    json.length <= RoomProjectRepository.MAX_UNDO_SNAPSHOT_TOTAL_CHARS
                } else {
                    totalChars + json.length <= RoomProjectRepository.MAX_UNDO_SNAPSHOT_TOTAL_CHARS
                }
                if (fits) {
                    window.add(Windowed(state, json))
                    totalChars += json.length
                } else if (window.isNotEmpty()) {
                    full = true                 // size cap: drop this OLDEST state and stop
                }
            }
            i--
        }
        return window
    }

    /** Longest contiguous run of already-persisted states inside [window], or null. */
    private fun longestPersistedRun(window: List<Windowed>): IntRange? {
        var best: IntRange? = null
        var i = 0
        while (i < window.size) {
            if (undoTracker.seqOf(window[i].state) != null) {
                var j = i
                while (j + 1 < window.size && undoTracker.seqOf(window[j + 1].state) != null) j++
                if (best == null || j - i > best.last - best.first) best = i..j
                i = j + 1
            } else {
                i++
            }
        }
        return best
    }

    /**
     * Runs [block] in a database transaction when [db] exists. The tracker is mutated IN
     * PLACE inside the transaction; when the DB rolls the transaction back (an insert
     * throwing mid-loop), the in-memory seq mappings would claim rows that no longer exist
     * and every later incremental diff would be computed against ghosts. A failed
     * transaction resets the tracker so the next save performs a CLEAN full rewrite instead.
     */
    private suspend fun runTrackerTransaction(block: suspend () -> Unit) {
        try {
            if (db != null) {
                db.withTransaction { block() }
            } else {
                block()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            undoTracker.reset()
            throw e
        } catch (e: Exception) {
            undoTracker.reset()
            throw e
        }
    }

    /** Incremental write: tail delete + append + head prune of the bounded window. */
    private suspend fun writeIncremental(
        dao: UndoHistoryDao,
        projectId: String,
        window: List<Windowed>,
        runEnd: Int,
        runEndSeq: Long,
    ) {
        // Tail: rows NEWER than the run's end state left the chain (undo dropped
        // them / the current state was silently replaced) — delete them.
        dao.deleteAfter(projectId, runEndSeq)
        undoTracker.forgetAfter(runEndSeq)
        // Append ONLY the states after the run (new edits + the current state).
        var seq = dao.nextSeq(projectId)
        val now = System.currentTimeMillis()
        for (k in (runEnd + 1) until window.size) {
            dao.insert(
                EditSnapshotEntity(
                    projectId = projectId,
                    seq = seq,
                    actionLabel = app.clipforge.core.model.command.RESTORED_UNDO_LABEL,
                    layersJson = window[k].json,
                    createdAt = now,
                )
            )
            undoTracker.record(window[k].state, seq)
            seq++
        }
        // Head: keep only the bounded newest window — WINDOW-SIZED, not the
        // 51-state cap: when the char cap shrank the window below 51, pruning
        // to 51 let the oversized older rows accumulate back up to 51 in SQLite.
        dao.pruneOlderThan(projectId, window.size)
        undoTracker.keepNewest(window.size)
    }

    /** Full rewrite (fresh session, post-restore mismatch, or a non-contiguous diff). */
    private suspend fun writeFull(dao: UndoHistoryDao, projectId: String, window: List<Windowed>) {
        dao.clearForProject(projectId)
        undoTracker.reset()
        var seq = dao.nextSeq(projectId)
        val now = System.currentTimeMillis()
        for (w in window) {
            dao.insert(
                EditSnapshotEntity(
                    projectId = projectId,
                    seq = seq,
                    actionLabel = app.clipforge.core.model.command.RESTORED_UNDO_LABEL,
                    layersJson = w.json,
                    createdAt = now,
                )
            )
            undoTracker.record(w.state, seq)
            seq++
        }
    }
}
