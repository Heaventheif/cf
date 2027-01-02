package app.clipforge.feature.editor

/**
 * Narrow playback contract for editor controllers: the live playhead, seeks, frame duration
 * and preview refresh. [PlaybackCoordinator] is the production implementation.
 */
interface EditorPlaybackAccess {

    /** The live playhead position in microseconds. */
    fun currentPositionUs(): Long

    /** Seeks the playhead to [positionUs] (clamped to the timeline). */
    fun seekTo(positionUs: Long)

    /** One frame duration at the active project frame rate, in microseconds. */
    fun frameDurationUs(): Long

    /** Pushes the current project to the preview and refreshes preview flags. */
    fun reloadPreview()

    /** Starts the single playback polling loop when it is not running. */
    fun ensurePolling()
}
