package app.clipforge.core.model.export

/**
 * Normalized result of ANY export backend (moved from :media's ExportEngine so the export
 * CONTRACT types — settings, results, expectations — live in the pure model module while
 * Media3/OpenGL/Codec implementations stay inside :media).
 */
sealed class BackendResult {
    object Success : BackendResult()

    /** Video finished and kept, but the audio track could not be attached. */
    data class AudioWarning(val reason: String) : BackendResult()

    data class Failure(val reason: String, val cause: Throwable? = null) : BackendResult()
}
