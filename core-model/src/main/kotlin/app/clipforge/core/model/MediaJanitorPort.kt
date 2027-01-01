package app.clipforge.core.model

/**
 * Deletes app-owned media that no saved project references any more (stickers, drawings,
 * imported LUTs, finished export scratch). Implemented by the data layer; the settings screen
 * calls it off the main thread.
 */
fun interface MediaJanitorPort {
    /** Runs one sweep; returns the bytes freed. */
    fun sweepOrphans(): Long
}
