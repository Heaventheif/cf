package app.clipforge.data.repository

import app.clipforge.core.model.project.EditorProject

/**
 * Phase 4 incremental undo persistence: which undo-chain states (by IDENTITY — the chain
 * holds the same EditorProject instances across saves) already have an edit_snapshots row,
 * and at which seq. Lets persistUndoHistory append ONLY newly appended states and prune the
 * head/tail instead of clearing + re-inserting up to 51 rows (~2 MB) on every autosave.
 *
 * Not thread-safe by itself — persistUndoHistory runs inside the project's persist mutex.
 * The map is kept in sync with the table through every mutation path: deleteAfter,
 * clearForProject-equivalent resets, prune-evictions and fresh inserts.
 */
internal class PersistedUndoTracker {

    /** state → its row's seq. Identity keys: no equals/hashCode cost, no stale-value hits. */
    private val seqByIdentity = java.util.IdentityHashMap<EditorProject, Long>()

    /** Insertion (= ascending seq) order, for oldest-first eviction. */
    private val order = ArrayDeque<EditorProject>()

    /** The seq of [state]'s row, or null when it has none (never persisted / already gone). */
    fun seqOf(state: EditorProject): Long? = seqByIdentity[state]

    /** Records that [state] now has a row at [seq]. Re-recording the same state is a no-op. */
    fun record(state: EditorProject, seq: Long) {
        if (seqByIdentity.containsKey(state)) return
        seqByIdentity[state] = seq
        order.addLast(state)
        evictOverCapacity()
    }

    /** Forgets every entry with a seq STRICTLY GREATER than [seq] (rows deleted by deleteAfter). */
    fun forgetAfter(seq: Long) {
        // Walk newest-first: Kotlin's ArrayDeque has no descendingIterator; asReversed()
        // iterates the same backing list backwards without copying.
        val it = order.asReversed().iterator()
        while (it.hasNext()) {
            val state = it.next()
            val s = seqByIdentity[state] ?: continue
            if (s > seq) {
                it.remove()
                seqByIdentity.remove(state)
            } else {
                break   // ascending order: nothing older can exceed the bound
            }
        }
    }

    /** Forgets the OLDEST entries until at most [keep] remain (rows dropped by pruneOlderThan). */
    fun keepNewest(keep: Int) {
        while (order.size > keep) {
            val oldest = order.removeFirst()
            seqByIdentity.remove(oldest)
        }
    }

    /** True when the tracked seqs, read in window order, strictly increase. */
    fun seqsIncreaseInOrder(states: List<EditorProject>): Boolean {
        var prev = Long.MIN_VALUE
        for (state in states) {
            val s = seqByIdentity[state] ?: return false
            if (s <= prev) return false
            prev = s
        }
        return true
    }

    fun reset() {
        seqByIdentity.clear()
        order.clear()
    }

    val size: Int get() = order.size

    private fun evictOverCapacity() {
        // The table itself is bounded by the repository's snapshot cap; the tracker keeps a
        // small slack so restore-time head states (possibly never re-matched) age out too.
        val cap = RoomProjectRepository.MAX_UNDO_SNAPSHOT_STATES * 2
        while (order.size > cap) {
            val oldest = order.removeFirst()
            seqByIdentity.remove(oldest)
        }
    }
}
