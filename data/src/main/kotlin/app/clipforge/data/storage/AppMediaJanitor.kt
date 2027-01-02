package app.clipforge.data.storage

import app.clipforge.core.model.command.SetClipLutCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.data.repository.ProjectCovers
import java.io.File
import kotlinx.serialization.json.contentOrNull

/**
 * Deletes app-owned media that no saved project references any more: stickers and drawings
 * (`files/stickers`), imported 3D LUTs (`files/luts`) and export scratch left in the cache
 * (`cacheDir/export_*`). A file must be BOTH unreferenced and older than [minAgeMs] before it
 * goes, so a sticker that was just imported and is not autosaved yet survives a sweep.
 *
 * Pure file logic over the store directory [ProjectCovers.DIR_NAME]; the settings screen runs it
 * off the main thread.
 */
class AppMediaJanitor(
    private val filesDir: File,
    private val cacheDir: File,
    private val minAgeMs: Long = DEFAULT_MIN_AGE_MS,
    private val now: Long = System.currentTimeMillis(),
) : app.clipforge.core.model.MediaJanitorPort {
    data class Report(val deletedFiles: Int, val freedBytes: Long) {
        operator fun plus(other: Report) = Report(deletedFiles + other.deletedFiles, freedBytes + other.freedBytes)
    }

    override fun sweepOrphans(): Long = sweep().freedBytes

    fun sweep(): Report {
        val report = Report(0, 0)
        // Null: a project file could not be read, so nothing can be called unreferenced.
        val referenced = referencedPaths()
            ?: return report + sweepDir(cacheDir, emptySet()) { file -> !file.name.startsWith("export_") }
        return listOf(File(filesDir, "stickers"), File(filesDir, "luts")).fold(report) { acc, dir ->
            acc + sweepDir(dir, referenced)
        } + sweepDir(cacheDir, emptySet()) { file -> !file.name.startsWith("export_") }
    }

    /**
     * Every file path a saved project names: media sources and the LUT files of its clips, or
     * null when one project file does not decode (its media may still be recoverable).
     */
    internal fun referencedPaths(): Set<String>? {
        val paths = mutableSetOf<String>()
        val files = storeDir().listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty()
        for (file in files) {
            val project = runCatching { ProjectSerialization.deserializeFile(file.readText()) }.getOrNull()
                ?: return null
            paths += sourcePaths(project)
            paths += lutPaths(project)
        }
        return paths
    }

    /** Canonical paths of the project's `file://` media sources; other schemes name nothing here. */
    private fun sourcePaths(project: EditorProject): List<String> =
        (project.mediaSources.videos.map { it.uri } +
            project.mediaSources.images.map { it.uri } +
            project.mediaSources.audio.map { it.uri })
            .mapNotNull(::canonicalFileUriPath)

    /** Canonical paths of the LUT files the project's clips name by a plain stored id. */
    private fun lutPaths(project: EditorProject): List<String> =
        allClips(project)
            .mapNotNull { clip -> clip.extras[SetClipLutCommand.EXTRA_KEY] as? kotlinx.serialization.json.JsonPrimitive }
            .mapNotNull { lut -> lut.contentOrNull }
            .filter(SetClipLutCommand::isStoredLutId)
            .mapNotNull { id -> runCatching { File(File(filesDir, "luts"), "$id.cube").canonicalPath }.getOrNull() }

    private fun allClips(project: EditorProject): List<app.clipforge.core.model.project.Clip> =
        project.timeline.videoTracks.flatMap { it.clips } +
            project.timeline.audioTracks.flatMap { it.clips } +
            project.timeline.overlayTracks.flatMap { it.clips } +
            project.timeline.textTracks.flatMap { it.clips } +
            project.timeline.subtitleTracks.flatMap { it.clips }

    /** Deletes the unreferenced, old enough files of [dir]; [keep] names the files a sweep never touches. */
    private fun sweepDir(dir: File, referenced: Set<String>, keep: (File) -> Boolean = { false }): Report {
        if (!dir.isDirectory) return Report(0, 0)
        var deleted = 0
        var freed = 0L
        val files = dir.listFiles().orEmpty().filter { it.isFile }
        for (file in files) {
            if (!isOrphan(file, referenced, keep)) continue
            val length = file.length()
            if (file.delete()) {
                deleted++
                freed += length
            }
        }
        return Report(deleted, freed)
    }

    /** True when [file] may go: not kept, named by no project, and older than the minimum age. */
    private fun isOrphan(file: File, referenced: Set<String>, keep: (File) -> Boolean): Boolean {
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return false
        val stale = now - file.lastModified() >= minAgeMs
        return !keep(file) && canonical !in referenced && stale
    }

    private fun storeDir(): File = File(filesDir, ProjectCovers.DIR_NAME)

    private fun canonicalFileUriPath(uri: String): String? {
        if (!uri.startsWith("file://", ignoreCase = true)) return null
        return runCatching { File(android.net.Uri.parse(uri).path!!).canonicalPath }.getOrNull()
    }

    companion object {
        /** An hour: longer than any autosave debounce, shorter than "the user forgot about it". */
        const val DEFAULT_MIN_AGE_MS = 60L * 60 * 1000
    }
}
