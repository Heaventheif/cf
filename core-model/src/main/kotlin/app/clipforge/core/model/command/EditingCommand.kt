package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject

/**
 * Every user edit is an EditingCommand: pure functions project -> project, invertible for
 * undo. Commands never touch I/O.
 */
interface EditingCommand {
    /** Human-readable description for debugging (not a UI string). */
    val description: String

    /** Apply the edit to the project. */
    fun execute(project: EditorProject): EditorProject

    /** Inverse of execute — used for undo. */
    fun undo(project: EditorProject): EditorProject

    /** Return null (default) to never coalesce. */
    val coalesceKey: String? get() = null
}

/** Source of the unique stamp inside Add*Command clip ids. */
fun interface IdGenerator {
    /** Next unique stamp (only compared/stored as a string suffix). */
    fun nextStamp(): Long

    companion object {
        /**
         * Production generator — nanoTime, but STRICTLY monotonic: two calls in quick succession never
         * return the same value even when the clock's granularity is coarser than the call spacing
         * (the raw nanoTime could, which made ids of two imports of the same file collide).
         */
        val NANO_TIME: IdGenerator = run {
            val last = java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE)
            IdGenerator {
                val now = System.nanoTime()
                last.updateAndGet { prev -> maxOf(prev + 1L, now) }
            }
        }

        /** Deterministic generator for tests: `from`, `from + 1`, `from + 2`, … */
        fun counting(from: Long = 0L): IdGenerator {
            var n = from
            return IdGenerator { n++ }
        }
    }
}

/** Wrapper carrying pre/post snapshots — the safest universal undo mechanism. */
data class SnapshotCommand(
    override val description: String,
    override val coalesceKey: String? = null,
    private val before: EditorProject,
    private val after: EditorProject,
) : EditingCommand {
    override fun execute(project: EditorProject): EditorProject = after
    override fun undo(project: EditorProject): EditorProject = before
}

/**
 * The undo entry REBUILT from persisted states after a restart (restoreUndoStack). Unlike
 * [SnapshotCommand] — whose before/after are intentional full states — the persisted chain
 * only records STRUCTURE: undo must restore [before]'s timeline but keep the CURRENT
 * metadata (a rename after restart) and the CURRENT entry of every source id present in
 * both (a relink after restart), exactly like in-memory snapshot commands.
 */
private class RestoredSnapshotCommand(
    private val before: EditorProject,
    private val after: EditorProject,
) : EditingCommand {
    override val description = RESTORED_UNDO_LABEL
    override fun execute(project: EditorProject): EditorProject = after
    override fun undo(project: EditorProject): EditorProject = project.restoreFrom(before)
}

/**
 * Undo/redo history with a memory cap and coalescing of continuous gestures (drag, slider).
 * Not a visible History panel (product decision #65).
 */
class CommandHistory(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val undoStack = ArrayDeque<EditingCommand>()
    private val redoStack = ArrayDeque<EditingCommand>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val size: Int get() = undoStack.size

    /** Push an executed command; drops redo history. Coalesces same-key commands. */
    fun push(command: EditingCommand) {
        val top = undoStack.lastOrNull()
        if (top != null && top.coalesceKey != null && top.coalesceKey == command.coalesceKey) {
            // Keep the *first* command of the gesture (its undo restores the pre-gesture state) but adopt
            // the latest execution result: replace with a merged snapshot command.
            val merged = MergedDragCommand(top, command)
            undoStack.removeLast()
            undoStack.addLast(merged)
        } else {
            undoStack.addLast(command)
        }
        if (undoStack.size > maxEntries) undoStack.removeFirst()
        redoStack.clear()
    }

    /**
     * Wraps a gesture: undo semantics come from the FIRST command (before the drag), execute
     * semantics from the LAST (final position).
     */
    private class MergedDragCommand(
        private val first: EditingCommand,
        private val last: EditingCommand,
    ) : EditingCommand {
        override val description = last.description
        override val coalesceKey = last.coalesceKey
        override fun execute(project: EditorProject) = last.execute(project)
        override fun undo(project: EditorProject) = first.undo(project)
    }

    fun undo(project: EditorProject): EditorProject {
        val cmd = undoStack.removeLastOrNull() ?: return project
        val result = cmd.undo(project)
        redoStack.addLast(cmd)
        return result
    }

    fun redo(project: EditorProject): EditorProject {
        val cmd = redoStack.removeLastOrNull() ?: return project
        val result = cmd.execute(project)
        undoStack.addLast(cmd)
        return result
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }

    /**
     * The undo chain WITHOUT consuming anything: the states the undo stack passes through, oldest
     * → newest, ending at [current]. Pure function; [EditingSession] synchronizes the (project,
     * stack) pair it must be consistent with.
     */
    fun undoStateChain(current: EditorProject): List<EditorProject> {
        val stack = undoStack.toList()
        val states = ArrayList<EditorProject>(stack.size + 1)
        var p = current
        states.add(p)
        for (i in stack.indices.reversed()) {
            p = stack[i].undo(p)
            states.add(p)
        }
        states.reverse()
        return states
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 100
    }
}

/**
 * Session state: current project + undo/redo history in one place. ViewModels drive edits
 * through [apply].
 */
class EditingSession(initialProject: EditorProject) {
    // @Volatile: the repository's autosave reads `project` on IO while edits arrive on Main.
    @Volatile
    var project: EditorProject = initialProject
        private set
    private val history = CommandHistory()

    // Edits arrive on the caller's thread (Main) while the autosave persistence reads the
    // (project, undo stack) pair on IO — every mutation and the snapshot read below run under one
    // lock so a save can never observe a torn (project, stack) combination.
    private val lock = Any()
    private var revisionCounter = 0L

    val canUndo: Boolean get() = synchronized(lock) { history.canUndo }
    val canRedo: Boolean get() = synchronized(lock) { history.canRedo }

    /**
     * Monotonic revision of the undo-relevant state (stack + current project). Bumped by every
     * apply/undo/redo/reset/silent swap; the repository uses it to skip rewriting unchanged undo
     * snapshots.
     */
    val revision: Long get() = synchronized(lock) { revisionCounter }

    /** Apply a command and record it (execute + push). */
    fun apply(command: EditingCommand): EditorProject = synchronized(lock) {
        project = command.execute(project)
        history.push(command)
        revisionCounter++
        project
    }

    fun undo(): EditorProject = synchronized(lock) {
        // Only a REAL state change moves the revision: an empty-stack undo() (UI double-tap
        // racing disabled buttons) returned the same project but bumped the revision, so
        // persistence rewrote identical undo snapshots and observers saw phantom changes.
        if (!history.canUndo) return project
        project = history.undo(project)
        revisionCounter++
        project
    }

    fun redo(): EditorProject = synchronized(lock) {
        if (!history.canRedo) return project
        project = history.redo(project)
        revisionCounter++
        project
    }

    fun reset(project: EditorProject) = synchronized(lock) {
        this.project = project
        history.clear()
        revisionCounter++
    }

    /**
     * Swaps the underlying project WITHOUT touching the history and WITHOUT recording a new
     * history entry — used when the project is mutated outside the user's editing (e.g. rename():
     * the session must carry the new name so autosave persists it, but the user's undo/redo stack
     * must survive).
     */
    fun replaceProjectPreservingHistory(project: EditorProject) = synchronized(lock) {
        this.project = project
        // The NEWEST undo state (the current project) changed even though the stack did not — the
        // persisted snapshot window must be rewritten so the revision hash keeps following the file.
        revisionCounter++
    }

    /**
     * One CONSISTENT (revision, undo-chain) read for persistence: the chain of states the undo
     * stack passes through, oldest → newest, ending at the CURRENT project, plus the revision it
     * was taken at.
     */
    fun undoSnapshot(): UndoHistorySnapshot = synchronized(lock) {
        UndoHistorySnapshot(revisionCounter, history.undoStateChain(project))
    }

    /**
     * Rebuild the undo stack from PERSISTED states (oldest → newest; the LAST element is the
     * session's current state — the caller guarantees it matches via the revision hash, so the
     * session keeps its own file-loaded project).
     */
    fun restoreUndoStack(states: List<EditorProject>): Unit = synchronized(lock) {
        if (states.size < 2) return
        for (i in 1 until states.size) {
            history.push(RestoredSnapshotCommand(before = states[i - 1], after = states[i]))
        }
        revisionCounter++
    }
}

/** Persisted undo snapshot payload: (revision, chain of states). */
data class UndoHistorySnapshot(
    val revision: Long,
    val states: List<EditorProject>,
)

/** Label used for restored undo entries (per-command labels are not persisted). */
const val RESTORED_UNDO_LABEL = "edit"
