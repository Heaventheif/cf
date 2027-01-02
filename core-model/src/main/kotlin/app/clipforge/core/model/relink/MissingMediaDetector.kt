package app.clipforge.core.model.relink

import app.clipforge.core.model.project.EditorProject

/** The kind of media a missing source is — the relink picker needs it. */
enum class MediaKind { VIDEO, IMAGE, AUDIO }

data class MissingSource(
    val sourceRef: String,
    val displayName: String,
    val uri: String,
    val durationUs: Long?,
    /** What kind of file must replace it (picker filter + validation). */
    val kind: MediaKind = MediaKind.VIDEO,
)

/**
 * Pure logic for detecting missing media at project open and proposing relinks (by name, then
 * duration, then size).
 */
object MissingMediaDetector {

    fun detect(
        project: EditorProject,
        exists: (uri: String) -> Boolean,
    ): List<MissingSource> {
        val missing = mutableListOf<MissingSource>()
        project.mediaSources.videos
            .filter { !exists(it.uri) }
            .forEach { missing += MissingSource(it.id, it.displayName, it.uri, it.durationUs, MediaKind.VIDEO) }
        project.mediaSources.images
            .filter { !exists(it.uri) }
            .forEach { missing += MissingSource(it.id, it.displayName, it.uri, null, MediaKind.IMAGE) }
        project.mediaSources.audio
            .filter { !exists(it.uri) }
            .forEach { missing += MissingSource(it.id, it.displayName, it.uri, it.durationUs, MediaKind.AUDIO) }
        return missing
    }

    /** Suggests a replacement for [missing] among [candidates] by name → duration → size. */
    fun suggest(
        missing: MissingSource,
        candidates: List<RelinkCandidate>,
    ): RelinkCandidate? {
        val normalized = missing.displayName.lowercase().replace(" ", "")
        // 1. Exact name match (ignoring case/spaces).
        candidates.firstOrNull { it.displayName.lowercase().replace(" ", "") == normalized }
            ?.let { return it }
        // 2. Duration within 1s.
        if (missing.durationUs != null) {
            candidates.firstOrNull {
                it.durationUs != null && kotlin.math.abs(it.durationUs!! - missing.durationUs) < 1_000_000
            }?.let { return it }
        }
        // 3. Largest candidate as a weak signal (size heuristic without stored size).
        return candidates.maxByOrNull { it.sizeBytes }
    }
}

data class RelinkCandidate(
    val displayName: String,
    val uri: String,
    val durationUs: Long?,
    val sizeBytes: Long,
)
