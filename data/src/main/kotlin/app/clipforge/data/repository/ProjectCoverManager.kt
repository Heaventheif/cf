package app.clipforge.data.repository

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectCoverRenderer
import app.clipforge.core.model.project.firstVisualClip
import app.clipforge.data.db.ProjectDao
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * ProjectCoverManager: cover-path lookup, asynchronous cover regeneration and the
 * cover-source bookkeeping owned by the project repository.
 */
internal class ProjectCoverManager(
    private val coverRenderer: ProjectCoverRenderer?,
    private val coversDir: File?,
    private val scope: CoroutineScope,
    private val projectDao: ProjectDao,
    private val mutexFor: (String) -> Mutex,
    private val mutexHeldByCurrentStack: MutableSet<String>,
    private val ioDispatcher: CoroutineDispatcher,
) {

    /** Projects whose latest persisted state has no visual clip. */
    private val coverless = ConcurrentHashMap.newKeySet<String>()

    /** projectId → source URI the current cover jpg was rendered from. */
    private val coverSources = ConcurrentHashMap<String, String>()

    /** Forgets the cover source when the project is deleted. */
    fun onProjectDeleted(projectId: String) {
        coverSources.remove(projectId)
    }

    /** Deletes the cover jpg of a deleted project. */
    fun deleteCoverFile(projectId: String) {
        coversDir?.let { dir ->
            runCatching { ProjectCovers.coverFile(dir, projectId).delete() }
        }
    }

    /** The absolute path of the cover jpg when it exists, else null (disk check on IO). */
    suspend fun coverPathIfPresent(projectId: String): String? =
        coversDir?.let { dir ->
            kotlinx.coroutines.withContext(ioDispatcher) {
                ProjectCovers.coverFile(dir, projectId).takeIf { it.exists() }?.absolutePath
            }
        }

    /**
     * Regenerate the cover jpg when the FIRST visual clip (see core-model's firstVisualClip
     * selection) changed since the last render, or when no jpg exists yet.
     */
    fun maybeRegenerateCover(project: EditorProject) {
        val renderer = coverRenderer ?: return
        val dir = coversDir ?: return
        val pid = project.metadata.projectId
        val target = ProjectCovers.coverFile(dir, pid)
        val cover = firstVisualClip(project)
        if (cover == null) {
            // NO visual clips remain (deleted/undone away): the old cover jpg and the Room
            // thumbnailPath column must not keep advertising a frame that no longer exists.
            // The old code returned early and left BOTH stale forever.
            if (coverSources.remove(pid) != null || target.exists()) {
                coverless.add(pid)
                scope.launch {
                    mutexFor(pid).withLock {
                        // Skip when visual media came back meanwhile: keep the newer cover.
                        if (pid in coverless) {
                            coverSources.remove(pid)
                            runCatching { target.delete() }
                            runCatching {
                                if (projectDao.get(pid) != null) projectDao.updateThumbnail(pid, null)
                            }
                        }
                    }
                }
            }
            return
        }
        coverless.remove(pid)
        // Cover key = source URI + IN-POINT: a trim-in change moves the covered frame —
        // keying on the URI alone kept serving the stale pre-trim picture forever.
        val coverKey = "${cover.sourceUri}|${cover.sourceInUs}"
        if (coverSources[pid] == coverKey && target.exists()) return
        scope.launch {
            // Phase 4: the check-then-update TOCTOU against delete(pid) is closed by running
            // the WHOLE regenerate under the same per-project mutex delete() holds — a
            // concurrent delete now waits, then the get(pid) below observes the deletion.
            mutexFor(pid).withLock {
                // RE-ENTRANCY REGISTRATION: renderer.render runs USER code that may call
                // delete(pid) back (the mid-render hook) — delete() consults this set to
                // avoid deadlocking on the non-reentrant mutex this block holds.
                mutexHeldByCurrentStack.add(pid)
                try {
                    runCatching {
                        if (renderer.render(target, cover, ProjectCovers.WIDTH_PX)) {
                            coverSources[pid] = coverKey
                            if (projectDao.get(pid) != null) {
                                // Room re-emits observeAll() → the Home row gets the path
                                // without waiting for the next full save.
                                projectDao.updateThumbnail(pid, target.absolutePath)
                            } else {
                                coverSources.remove(pid)
                                runCatching { target.delete() }
                            }
                        }
                    } // Failure (false or thrown): silent, nothing recorded — the
                      // next persist() retries, the placeholder stays meanwhile.
                } finally {
                    mutexHeldByCurrentStack.remove(pid)
                }
            }
        }
    }
}
