package app.clipforge.feature.export

/**
 * ExportLaunchGate (P0 ): the ONE atomic check-and-transition guarding export launches.
 * [tryLaunch] returns true for AT MOST ONE caller per "generation" — simultaneous callers are
 * refused, never queued;
 */
internal class ExportLaunchGate {
    private val lock = Any()
    private var running = false

    /** Attempts to become the one running export. False when one already is. */
    fun tryLaunch(): Boolean = synchronized(lock) {
        if (running) {
            false
        } else {
            running = true
            true
        }
    }

    /** Releases the gate so a new export may launch. */
    fun endLaunching() {
        synchronized(lock) { running = false }
    }

    /** True while an export holds the gate. */
    val isRunning: Boolean get() = synchronized(lock) { running }
}
