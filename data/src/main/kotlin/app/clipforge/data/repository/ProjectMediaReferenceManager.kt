package app.clipforge.data.repository

import android.content.Context
import app.clipforge.core.model.project.EditorProject
import app.clipforge.data.db.MediaRefDao
import kotlinx.coroutines.CancellationException

/**
 * ProjectMediaReferenceManager: rebuilds the per-project media_refs index on every
 * persist, keeping rows for removed sources in sync.
 */
internal class ProjectMediaReferenceManager(
    private val mediaRefDao: MediaRefDao,
    private val appContext: Context?,
    private val logger: (String, Throwable?) -> Unit,
    /** Releases the persisted grant of a source this project dropped (null = JVM tests). */
    private val grantReleaser: PersistedGrantReleaser? = null,
) {

    suspend fun sync(project: EditorProject) {
        // media_refs is finally WIRED — every persist rebuilds the per-project media-reference rows
        // (uri, display name, duration), so missing-media metadata queries hit the index instead of
        // parsing the whole project JSON (MediaRefDao.forProject/upsertAll existed but were never
        // called).
        runCatching {
            // Actual persisted SAF grants; null when there is no Context (JVM tests).
            val grants: Set<String>? = appContext?.let { ctx ->
                runCatching {
                    ctx.contentResolver.persistedUriPermissions
                        .filter { it.isReadPermission }
                        .mapTo(HashSet()) { it.uri.toString() }
                }.getOrNull()
            }
            fun row(uri: String, displayName: String, durationUs: Long?) =
                app.clipforge.data.db.MediaRefEntity(
                    uri = uri,
                    projectId = project.metadata.projectId,
                    // Persistability is a property of the URI SCHEME, not of this save: file://
                    // and our extracted imported/ media stay readable across restarts, content://
                    // survives only with a persisted grant. The OLD hardcoded false wrongly marked
                    // every app-owned file as unpersistable.
                    persistedPermission = MediaRefPermissions.isPersisted(uri, grants),
                    probeInfo = null,
                    // Not yet re-probed on this save: the status starts as the unverified default and
                    // is corrected by the relink/missing-media flow (MissingMediaDetector) — never
                    // blindly "OK".
                    status = MediaRefStatus.UNVERIFIED,
                    displayName = displayName,
                    sizeBytes = null,
                    durationUs = durationUs,
                )
            val rows =
                project.mediaSources.videos.map { row(it.uri, it.displayName, it.durationUs) } +
                    project.mediaSources.images.map { row(it.uri, it.displayName, null) } +
                    project.mediaSources.audio.map { row(it.uri, it.displayName, it.durationUs) }
            mediaRefDao.upsertAll(rows)
            // Removed sources must not linger: DIFF-BASED deletion — only the URIs that are in
            // the table but NOT in the project's current media set are dropped. The previous
            // chunked deleteExcept(batch) was catastrophic for >900 sources: every batch's
            // "NOT IN" deleted every OTHER batch's rows, wiping up to the whole reference set.
            // The removed-list is chunked under the SQLITE_MAX_VARIABLE_NUMBER bound.
            val desiredUris = rows.map { it.uri }.toHashSet()
            val existingUris = mediaRefDao.forProject(project.metadata.projectId).map { it.uri }
            val removedUris = existingUris.filterNot { it in desiredUris }
            removedUris
                .chunked(RoomProjectRepository.SQLITE_IN_CLAUSE_LIMIT)
                .forEach { batch -> mediaRefDao.deleteUris(project.metadata.projectId, batch) }
            // A source removed from the project frees its persisted URI grant too (unless
            // another project still references the file).
            grantReleaser?.releaseUnused(removedUris, project.metadata.projectId)
        }.onFailure { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            // The index is rebuilt on the next save; the project file is already safe.
            logger("media_refs update failed for ${project.metadata.projectId}", error)
        }
    }
}
