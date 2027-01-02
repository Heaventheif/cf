package app.clipforge.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CancellationException

/**
 * Releases the persisted read grants of `content://` URIs that no project references any more.
 *
 * Android keeps a per-app cap on persisted URI permission grants. A grant that is taken at
 * import time and never released is a slot lost for the lifetime of the install; once the cap
 * is reached every new `takePersistableUriPermission` fails, the media imports for the current
 * session only, and every project reopens on the missing-media screen.
 */
internal class PersistedGrantReleaser(
    private val appContext: Context?,
    private val logger: (String, Throwable?) -> Unit,
    /** Ids of every stored project; a grant another project still needs is kept. */
    private val allProjectIds: suspend () -> Set<String>,
    /** The URIs one project references. */
    private val urisOfProject: suspend (String) -> Set<String>,
) {

    /**
     * Releases the grants of [uris] that [ownerProjectId] stopped referencing. A URI another
     * project still uses, or one the app holds no grant for, is left alone. Every failure is
     * logged and swallowed: a stale grant is harmless compared to a failed delete or save.
     */
    suspend fun releaseUnused(uris: Collection<String>, ownerProjectId: String) {
        val ctx = appContext ?: return
        val candidates = uris.filter { it.startsWith("content://", ignoreCase = true) }.distinct()
        if (candidates.isEmpty()) return
        val held = heldGrants(ctx) ?: return
        val otherProjects = otherProjectIds(ownerProjectId) ?: return
        val stillUsed = candidates.filter { uri -> uri in held && isUsedElsewhere(uri, otherProjects) }.toSet()
        for (uri in candidates) {
            if (uri in stillUsed) continue
            release(ctx, uri)
        }
    }

    /** The URIs the app holds a persisted grant for; null when the lookup failed. */
    private fun heldGrants(ctx: Context): Set<String>? = runCatching {
        ctx.contentResolver.persistedUriPermissions.mapTo(HashSet()) { it.uri.toString() }
    }.getOrElse { error ->
        rethrowIfCancellation(error)
        logger("persisted URI grant lookup failed", error)
        null
    }

    private suspend fun otherProjectIds(ownerProjectId: String): Set<String>? = runCatching {
        allProjectIds() - ownerProjectId
    }.getOrElse { error ->
        rethrowIfCancellation(error)
        logger("project list for grant release failed", error)
        null
    }

    /** Unknown ownership (a failed lookup) counts as used: keeping a grant never breaks a project. */
    private suspend fun isUsedElsewhere(uri: String, otherProjects: Set<String>): Boolean = runCatching {
        otherProjects.any { id -> uri in urisOfProject(id) }
    }.getOrElse { error ->
        rethrowIfCancellation(error)
        logger("media reference lookup for grant release failed", error)
        true
    }

    private fun release(ctx: Context, uri: String) {
        runCatching {
            ctx.contentResolver.releasePersistableUriPermission(
                Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }.onFailure { error ->
            rethrowIfCancellation(error)
            // The URI itself stays out of the log; the exception type is the useful part.
            logger("persisted URI grant release failed (${error.javaClass.simpleName})", error)
        }
    }
}

private fun rethrowIfCancellation(error: Throwable) {
    if (error is CancellationException) throw error
}
