package app.clipforge.core.model.command

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * SessionAutosaveCoordinator (P0 defects 3.3 / 4.1 / 4.2): the pure, JVM-testable core of
 * RoomProjectRepository's session + autosave handling.
 */
class SessionAutosaveCoordinator(
    private val scope: CoroutineScope,
    private val defaultDebounceMs: Long = 1_500L,
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    /** Identity of the one active editing session. */
    class SessionHandle(val projectId: String) {
        // Identity comparison is intentional: a NEW open() of the SAME project id gets a NEW handle so
        // a stale task from the previous incarnation cannot write over the freshly loaded state.
    }

    /** One pending/completed autosave task bound to its session. */
    private class Task(val handle: SessionHandle, val job: Job)

    private val lock = Any()
    private var activeSession: SessionHandle? = null
    private var autosaveTask: Task? = null
    private var saveSerial = 0L

    /**
     * P3.12: the in-flight flushForStop job. `onStop()` followed immediately by `onCleared()`
     * launched TWO concurrent flushes — two `save()` calls racing on the same project file. A
     * second flush now JOINS the in-flight job (single save, single retry budget) instead of
     * running its own.
     */
    private var inFlightFlush: Job? = null

    /** States mirrored to the UI's autosave indicator. */
    enum class State { IDLE, PENDING, SAVING, SAVED, ERROR }

private val _state = kotlinx.coroutines.flow.MutableStateFlow(State.IDLE)

/**
 * LIVE state: the repository used to POLL `state` only after ITS OWN calls
 * (scheduleAutosave/saveNow), so the real transitions happening inside the debounce task
 * (PENDING -> SAVING -> SAVED) were never visible to the UI.
 */
val stateFlow: kotlinx.coroutines.flow.StateFlow<State> get() = _state

private var stateField: State = State.IDLE

var state: State
    get() = synchronized(lock) { stateField }
    private set(value) {
        synchronized(lock) {
            stateField = value
            _state.value = value
        }
    }

    /**
     * The number of save operations issued. Monotonic; tests use it to verify ordering (a
     * flush-then-rename must never be overtaken by an older scheduled save).
     */
    val savesIssued: Long get() = synchronized(lock) { saveSerial }

    // Session lifecycle

    /**
     * Opens (or reopens) the session for [projectId], first flushing the outgoing session's
     * pending autosave via [save] (see [openSessionPaired] for the paired-activation
     * variant the repository's session swaps use).
     */
    suspend fun openSession(projectId: String, save: suspend (projectId: String) -> Unit) {
        openSessionPaired(projectId, save, null)
    }

    /**
     * [openSession] with an ATOMIC post-activation hook: [onActivated] runs INSIDE the same
     * critical section that installs the new handle, so a caller whose own state must move
     * together with the coordinator's (e.g. RoomProjectRepository's `active` pair) publishes
     * both as ONE indivisible update — the caller assigning its field AFTER openSession
     * returned left a window where the coordinator already reported the NEW project while
     * the caller's session (read by edit()/autosave callbacks) was still the outgoing one,
     * silently dropping edits applied in that window.
     */
    suspend fun openSessionPaired(
        projectId: String,
        save: suspend (projectId: String) -> Unit,
        onActivated: (() -> Unit)?,
    ) {
        val outgoingSave: String? = synchronized(lock) {
            val outgoing = activeSession
            if (outgoing != null && hasPendingWork()) {
                cancelPendingLocked()
                outgoing.projectId
            } else {
                null
            }
        }
        // Flush outside the lock — save does real I/O.
        if (outgoingSave != null) {
            save(outgoingSave)
            synchronized(lock) { saveSerial++ }
        }
        synchronized(lock) {
            activeSession = SessionHandle(projectId)
            state = State.IDLE
            onActivated?.invoke()
        }
    }

    /**
     * Drops the session for [projectId] WITHOUT saving (delete flow). [onDiscarded] runs
     * inside the critical section, paired with the handle clear (see [openSession]).
     */
    fun discardSession(projectId: String, onDiscarded: (() -> Unit)? = null) {
        synchronized(lock) {
            if (activeSession?.projectId == projectId) {
                cancelPendingLocked()
                activeSession = null
                state = State.IDLE
                onDiscarded?.invoke()
            }
        }
    }

    val activeProjectId: String? get() = synchronized(lock) { activeSession?.projectId }

    fun isActive(handle: SessionHandle): Boolean = synchronized(lock) { activeSession === handle }

    // Autosave

    /**
     * Schedules a debounced save for the ACTIVE session, pinned to its handle. [save] receives the
     * project id when the debounce elapses and the session is still active.
     */
    fun scheduleAutosave(debounceMs: Long = defaultDebounceMs, save: suspend (projectId: String) -> Unit) {
        val handle: SessionHandle
        synchronized(lock) {
            handle = activeSession ?: return
            state = State.PENDING
            cancelPendingLocked()
            // Task assigned INSIDE the lock: writing the field outside let two concurrent scheduleAutosave
            // calls both pass the cancel phase and leak an uncanceled task (double save of an unchanged
            // session).
            autosaveTask = Task(handle, scope.launch {
                delay(debounceMs)
                // THE fix: only this handle's session may be saved by this task.
                // Checked under the lock; the save runs outside it (real I/O).
                if (!isActive(handle)) return@launch
                synchronized(lock) {
                    if (activeSession !== handle) return@launch
                    state = State.SAVING
                }
                try {
                    save(handle.projectId)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A failed autosave (disk full, I/O error) must NEVER crash the process or wedge the indicator
                    // in SAVING forever — the next scheduleAutosave retries.
                    synchronized(lock) {
                        if (activeSession === handle) state = State.PENDING
                    }
                    return@launch
                }
                synchronized(lock) {
                    saveSerial++
                    if (activeSession === handle) state = State.SAVED
                }
            })
        }
    }

    /**
     * Immediate save of the active session (before export / heavy work). Failures PROPAGATE to the
     * caller (it decides whether to continue); the state is reset first so the indicator can never
     * wedge in SAVING.
     */
    suspend fun saveNow(save: suspend (projectId: String) -> Unit) {
        val handle: SessionHandle
        synchronized(lock) {
            handle = activeSession ?: return
            cancelPendingLocked()
            state = State.SAVING
        }
        try {
            save(handle.projectId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            synchronized(lock) { if (activeSession === handle) state = State.PENDING }
            throw e
        } catch (e: Exception) {
            synchronized(lock) { if (activeSession === handle) state = State.PENDING }
            throw e
        }
        synchronized(lock) {
            saveSerial++
            // Guarded like the debounced task: a session opened WHILE this save was in flight owns
            // the indicator now — an unconditional SAVED here erased its PENDING state, and the next
            // project switch then saw "nothing pending" and dropped that session's edits.
            if (activeSession === handle) state = State.SAVED
        }
    }

    /**
     * True when a debounced autosave is pending or mid-flight, OR a previous flush failed
     * and left unsaved edits behind ([State.ERROR]). Omitting ERROR let a project switch
     * (openSessionPaired) or another flush skip saving and silently discard those edits.
     */
    fun hasPendingWork(): Boolean = synchronized(lock) {
        state == State.PENDING || state == State.SAVING || state == State.ERROR
    }

    /**
     * DEFECT #9: flush on ON_STOP, in a scope that OUTLIVES the ViewModel (the caller passes
     * the repository's own scope — the ViewModel's viewModelScope dies with it). Retries a
     * failed save with BOUNDED backoff (attempt n waits [backoffStepMs] * n; at most
     * [maxRetries] attempts in total) and ends in [State.ERROR] — a persistent error state
     * the UI can show — instead of silently dropping the pending edits.
     *
     * Suspend (not fire-and-forget): the ON_STOP hook awaits it in its long-lived scope so
     * process death mid-flush only loses what truly never fit on disk.
     *
     * P3.12: RE-ENTRANCY GUARD — onStop() followed immediately by onCleared() calls this twice
     * in quick succession. A second call while a flush is in flight JOINS that job (one save,
     * one retry budget) instead of racing a second concurrent `save()` on the same project
     * file. The join preserves the caller's await semantics: this call returns when the joined
     * flush completes, and a join failure (the flush failed all retries) is surfaced as if this
     * were the original caller — but WITHOUT double-savings: the join never re-runs [save].
     */
    suspend fun flushForStop(
        maxRetries: Int = 3,
        backoffStepMs: Long = 500L,
        save: suspend (projectId: String) -> Unit,
    ) {
        val joinJob: Job?
        synchronized(lock) {
            val inFlight = inFlightFlush
            if (inFlight != null && inFlight.isActive) {
                joinJob = inFlight
            } else {
                joinJob = null
            }
        }
        if (joinJob != null) {
            // Re-entrant call: await the in-flight flush's completion (its state transitions
            // and saveSerial accounting already happened once).
            joinJob.join()
            return
        }

        val handle: SessionHandle?
        synchronized(lock) {
            handle = activeSession
            if (handle == null || !hasPendingWork()) return
            cancelPendingLocked()
            state = State.SAVING
        }
        // P3.12/P4.20: the retry loop runs as a child job so a re-entrant flushForStop can
        // JOIN it; the outer scope.launch in the repo's flushPendingEdits awaits it via join.
        kotlinx.coroutines.coroutineScope {
            // ATOMIC check-and-register (one lock span): the old shape — check
            // `inFlightFlush`, launch, then register — had a TOCTOU window in which two
            // SIMULTANEOUS callers both saw "none in flight" and both launched their own
            // save loop (two concurrent save() calls on the same project file — exactly the
            // double-save the re-entrancy guard exists to prevent). `launch` only CREATES
            // the child job under the lock; its body runs on the dispatcher as usual.
            var registeredByThisCall: Job? = null
            val registered: Job? = synchronized(lock) {
                val inFlight = inFlightFlush?.takeIf { it.isActive }
                if (inFlight != null) {
                    inFlight
                } else {
                    val job = launch {
                        var attempt = 0
                        val h = handle!!
                        while (true) {
                            try {
                                save(h.projectId)
                                synchronized(lock) {
                                    saveSerial++
                                    if (activeSession === h) state = State.SAVED
                                }
                                return@launch
                            } catch (e: CancellationException) {
                                synchronized(lock) { if (activeSession === h) state = State.PENDING }
                                throw e
                            } catch (_: Exception) {
                                attempt++
                                if (attempt >= maxRetries) {
                                    synchronized(lock) { if (activeSession === h) state = State.ERROR }
                                    return@launch
                                }
                                kotlinx.coroutines.delay(backoffStepMs * attempt)
                            }
                        }
                    }
                    inFlightFlush = job
                    registeredByThisCall = job
                    null
                }
            }
            if (registered != null) {
                // Double-checked registration found a flush armed by another caller between
                // the entry check and here — join THAT one instead of a duplicate.
                registered.join()
                return@coroutineScope
            }
            val flushJob = registeredByThisCall!!
            try {
                flushJob.join()
            } finally {
                synchronized(lock) { if (inFlightFlush === flushJob) inFlightFlush = null }
            }
        }
    }

    private fun cancelPendingLocked() {
        autosaveTask?.job?.cancel()
        autosaveTask = null
    }
}
