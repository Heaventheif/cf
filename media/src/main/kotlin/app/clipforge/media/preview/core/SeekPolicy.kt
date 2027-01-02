package app.clipforge.media.preview.core

/**
 * SeekPolicy — decides what one decoder must do for a newly requested source time. It must
 * only happen when really needed forward moves that stay inside the current decode window just
 * keep decoding and discard frames before the target (no flush);
 */
object SeekPolicy {
    enum class Mode { SCRUB, EXACT }

    sealed interface Action {
        /** The frame already shown (or pending) answers this request. */
        data object Reuse : Action
        /** Keep decoding forward; discard decoded frames older than the target. */
        data object ContinueForward : Action
        /** Flush the codec and seek the extractor to the sync sample before the target. */
        data class FlushSeek(val mode: Mode) : Action
    }

    fun decide(
        targetUs: Long,
        /** pts of the frame currently on screen, or -1 if none. */
        renderedPtsUs: Long,
        /** Highest pts decoded/pending (the decode frontier), or -1 if unknown. */
        frontierPtsUs: Long,
        frameDurUs: Long,
        mode: Mode,
        maxContinueUs: Long = 1_000_000L,
    ): Action {
        val half = (frameDurUs / 2).coerceAtLeast(1L)
        if (renderedPtsUs < 0 && frontierPtsUs < 0) {
            // Nothing decoded yet: a fresh decoder positioned at its in-point decodes forward.
            return Action.ContinueForward
        }
        // Same frame.
        if (renderedPtsUs >= 0 && targetUs >= renderedPtsUs - half && targetUs < renderedPtsUs + frameDurUs - half) {
            return Action.Reuse
        }
        val reference = maxOf(renderedPtsUs, frontierPtsUs)
        // Backward (before what is on screen) → only a flush can get there.
        if (renderedPtsUs >= 0 && targetUs < renderedPtsUs - half) {
            return Action.FlushSeek(mode)
        }
        // Forward: continue when the target is within the decode window, else seek.
        return if (targetUs - reference <= maxContinueUs) Action.ContinueForward else Action.FlushSeek(mode)
    }
}

/**
 * Coalesces seek requests: at most ONE seek is in flight per consumer; while it runs only the
 * LATEST newer target is remembered (intermediate scrub positions are dropped, never queued).
 */
class SeekCoalescer {
    private var inFlight = false
    private var pending: Long? = null
    private var generationCounter = 0L

    /** Monotonic id of the latest accepted request (stale results are discarded by comparing). */
    val generation: Long @Synchronized get() = generationCounter

    @Synchronized
    fun request(target: Long): Long? {
        generationCounter++
        return if (!inFlight) { inFlight = true; target } else { pending = target; null }
    }

    /** The running seek finished; returns the next (latest) target to run, or null if idle. */
    @Synchronized
    fun complete(): Long? {
        val next = pending
        pending = null
        if (next == null) inFlight = false
        return next
    }

    /** True when a coalesced target is waiting for the running seek to finish. */
    @Synchronized
    fun hasPending(): Boolean = pending != null

    @Synchronized
    fun reset() { inFlight = false; pending = null; generationCounter++ }
}
