package app.clipforge.data.archive

import android.content.Context
import app.clipforge.core.model.ProjectArchivePort
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.core.model.serialization.ProjectVersionException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.Normalizer
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Project archive: one .clipforge (zip) file carrying the project
 * JSON plus every media file it references — for moving a project to another
 * device or keeping a self-contained backup.
 *
 * The ZIP layout is plain and stable:
 * ```
 * project.json                 — the serialized EditorProject
 * media/<sourceId>.<ext>       — one entry per media source
 * ```
 *
 * [ProjectArchiveIO] (the zip/extract core) is pure stream I/O — JVM
 * unit-tested. [ProjectArchiver] is the Android glue: it opens the project's
 * content URIs through the ContentResolver and extracts into app storage on
 * import, rewriting the source URIs to the extracted files.
 */
object ProjectArchiveIO {

    const val PROJECT_ENTRY = "project.json"
    const val MEDIA_PREFIX = "media/"
    const val EXTENSION = "clipforge"
    const val MIME_TYPE = "application/zip"

    /** One media file to store in the archive (already opened lazily). */
    class MediaSource(val entryName: String, val open: () -> InputStream)

    /**
     * Extract-limit configuration (import hardening): an archive that exceeds ANY of these is
     * rejected outright instead of exhausting memory or filling the disk.
     */
    data class Limits(
        val maxEntryCount: Int = 2_048,
        val maxEntryBytes: Long = 4L * 1024 * 1024 * 1024,      // 4 GB per entry
        val maxTotalBytes: Long = 8L * 1024 * 1024 * 1024,      // 8 GB overall
        val maxProjectJsonBytes: Long = 64L * 1024 * 1024,      // 64 MB of JSON is absurd
    )

    /** Thrown when an archive violates [Limits] or is malformed/unsafe. */
    class ArchiveException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

    /** Longest accepted entry name: a media id is at most 128 characters plus its extension. */
    internal const val MAX_ENTRY_NAME_LENGTH = 200

    /** Result of reading an archive. */
    class ArchiveContents(val projectJson: String, val media: List<MediaFile>)

    /** One extracted media entry (name + bytes). */
    class MediaFile(val entryName: String, val bytes: ByteArray)

    /**
     * Validates one ZIP entry name against the archive's layout rules: `project.json` or
     * `media/<name>` where `<name>` is a SINGLE path segment (no directories, no absolute paths,
     * no `..` traversal, no drive letters, no backslashes, no NUL/control characters, no
     * duplicates). DIRECTORY entries are counted but not registered in [seen] — a directory named
     * `project.json` does not satisfy the manifest entry.
     */
    internal fun validateEntryName(rawName: String, seen: MutableSet<String>) {
        if (rawName.isEmpty()) throw ArchiveException("Archive entry with empty name.")
        // Control characters never belong in a layout name; a NUL or newline can hide traversal
        // from a reader that stops or wraps there.
        if (rawName.any { it.isISOControl() }) {
            throw ArchiveException("Archive entry name contains a control character: ${shown(rawName)}")
        }
        if (rawName.length > MAX_ENTRY_NAME_LENGTH) {
            throw ArchiveException("Archive entry name is too long: ${shown(rawName)}")
        }
        // Windows separators are never valid in our layout and can hide traversal.
        if ('\\' in rawName) throw ArchiveException("Archive entry name contains a backslash: ${shown(rawName)}")
        val normalized = File(rawName).normalize().path.replace('\\', '/')
        if (normalized != rawName) {
            // Path normalization changed the name: it contained `.`/`..`
            // segments or a leading separator — reject (Zip Slip shapes).
            throw ArchiveException("Unsafe archive entry name: ${shown(rawName)}")
        }
        if (rawName.startsWith("/") || rawName.contains(":")) {
            throw ArchiveException("Unsafe archive entry name: ${shown(rawName)}")
        }
        if (!seen.add(rawName)) {
            throw ArchiveException("Duplicate archive entry: ${shown(rawName)}")
        }
    }

    /** An entry name for an error message: short, and without the characters that were refused. */
    internal fun shown(name: String): String =
        name.map { if (it.isISOControl()) '?' else it }.joinToString("").take(60)

    /** Reads up to [maxBytes] from the current zip entry, refusing larger ones. */
    internal fun readBounded(z: ZipInputStream, maxBytes: Long, what: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 1 shl 20).toInt())
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = z.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw ArchiveException("$what exceeds the ${formatSize(maxBytes)} limit.")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * Human-readable byte size for limit errors: whole MB when the limit is at least 1 MB,
     * KB/bytes otherwise (the old `maxBytes / (1024*1024)` printed "0 MB" for every sub-MB
     * cap — technically true, useless to the user).
     */
    internal fun formatSize(bytes: Long): String {
        val mb = 1024L * 1024L
        return when {
            bytes >= mb -> {
                // Truncated to one decimal: a limit is never shown larger than it is.
                val whole = bytes / mb
                val tenth = (bytes % mb) * 10 / mb
                if (tenth == 0L) "$whole MB" else "$whole.$tenth MB"
            }
            bytes >= 1024L -> "${bytes / 1024L} KB"
            else -> "$bytes bytes"
        }
    }

    /**
     * A size-capped view of the CURRENT zip entry's data. The consumer copies it to its
     * destination (e.g. a file) chunk-by-chunk — the entry is never held in memory as a whole.
     */
    class BoundedEntry internal constructor(
        private val z: ZipInputStream,
        private val maxBytes: Long,
        private val what: String,
    ) {
        /**
         * Copies the entry to [out], throwing when it exceeds the size cap. [checkCancelled] runs
         * between chunks, so a cancelled import stops here instead of extracting the rest.
         */
        fun copyTo(out: OutputStream, checkCancelled: () -> Unit = {}): Long {
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                checkCancelled()
                val n = z.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw ArchiveException("$what exceeds the ${formatSize(maxBytes)} limit.")
                }
                out.write(buf, 0, n)
            }
            return total
        }
    }

    /** Writes the archive. */
    fun write(
        projectJson: String,
        media: List<MediaSource>,
        output: OutputStream,
        skipped: MutableList<String> = mutableListOf(),
    ): Int {
        val zip = ZipOutputStream(output.buffered())
        var written = 0
        zip.use { z ->
            z.putNextEntry(ZipEntry(PROJECT_ENTRY))
            z.write(projectJson.toByteArray(Charsets.UTF_8))
            z.closeEntry()
            val buffer = ByteArray(64 * 1024)
            for (m in media) {
                var entryOpen = false
                try {
                    m.open().use { input ->
                        // Read before opening the entry: an unreadable source is only skipped.
                        var n = input.read(buffer)
                        z.putNextEntry(ZipEntry(MEDIA_PREFIX + m.entryName))
                        entryOpen = true
                        while (n >= 0) {
                            z.write(buffer, 0, n)
                            n = input.read(buffer)
                        }
                        z.closeEntry()
                        entryOpen = false
                    }
                    written++
                } catch (e: Exception) {
                    // A half-written entry cannot be removed from a zip stream: fail the whole
                    // archive instead of shipping truncated media as if it were complete.
                    if (entryOpen) {
                        throw java.io.IOException("Could not copy all of ${m.entryName}; the archive is incomplete.", e)
                    }
                    skipped += m.entryName
                }
            }
        }
        return written
    }

    /** Reads an archive: the project JSON and every media entry's bytes. */
    fun read(input: InputStream, limits: Limits = Limits()): ArchiveContents = ProjectArchiveReader.read(input, limits)

    /**
     * Streaming variant of [read] for the Android import path: media entries are handed to
     * [mediaSink] ONE AT A TIME and copied straight to their destination, so a video of any
     * supported size never lands on the heap. [onProjectJson] receives the project JSON as soon
     * as it has been read, so a caller can refuse an invalid project before any later media
     * entry is extracted. See [ProjectArchiveReader].
     */
    fun readStreaming(
        input: InputStream,
        limits: Limits = Limits(),
        onProjectJson: (String) -> Unit = {},
        mediaSink: (name: String, entry: BoundedEntry) -> Long,
    ): String = ProjectArchiveReader.readStreaming(input, limits, onProjectJson, mediaSink)
}

/**
 * Android glue: archives an open [EditorProject] (media read through the ContentResolver) and
 * imports archives back as NEW projects with fresh ids (the original project is never touched;
 * the archive is never destructive).
 */
class ProjectArchiver(
    private val context: Context,
    /** Usable bytes of app storage; tests override it to simulate a nearly full disk. */
    private val usableSpace: (File) -> Long = { it.usableSpace },
) : app.clipforge.core.model.ProjectArchivePort {

    private companion object {
        const val IMPORTED_DIR = "imported"

        /** Exists while an import extracts; removed before the project is committed. */
        const val STAGING_MARKER = ".importing"

        /** Imports never overlap in this process, so a marker always means an abandoned import. */
        val importLock = Mutex()
    }

    /** Serializes [project] + copies every referenced media file into [output]. */
    override suspend fun archive(project: EditorProject, output: OutputStream): ProjectArchivePort.ArchiveResult =
        withContext(Dispatchers.IO) {
            val skipped = mutableListOf<String>()
            // One entry per source id: a duplicate id would write the same entry name twice and the
            // importer rejects such an archive outright. Ids that are not a plain file name (a
            // hand-edited project) and uris this app may not read are skipped, not opened.
            val sources = mediaEntries(project)
                .distinctBy { it.first }
                .onEach { (id, _, uri) ->
                    if (!isPlainEntryId(id) || !isReadableSourceUri(uri)) skipped += id
                }
                .filter { (id, _, uri) -> isPlainEntryId(id) && isReadableSourceUri(uri) }
            val written = ProjectArchiveIO.write(
                ProjectSerialization.serialize(project),
                sources.map { (id, ext, uri) ->
                    ProjectArchiveIO.MediaSource("$id.$ext") {
                        context.contentResolver.openInputStream(android.net.Uri.parse(uri))
                            ?: throw java.io.IOException("cannot open $uri")
                    }
                },
                output,
                skipped,
            )
            ProjectArchivePort.ArchiveResult(written, skipped)
        }

    /**
     * True for a source uri the archive may read: a content uri (its provider decides) or a file
     * uri inside this app's own storage. A `file://` uri that names anything else — another
     * application's data, a database of this one — belongs to no media source this app created,
     * so it is never copied into an archive that leaves the device.
     */
    private fun isReadableSourceUri(uri: String): Boolean {
        val parsed = runCatching { android.net.Uri.parse(uri) }.getOrNull() ?: return false
        when (parsed.scheme?.lowercase(java.util.Locale.ROOT)) {
            "content", "android.resource" -> return true
            "file" -> Unit
            else -> return false
        }
        val path = parsed.path ?: return false
        val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return false
        return appOwnedRoots().any { root -> file.path == root.path || file.path.startsWith(root.path + File.separator) }
    }

    /** The directories this app writes media into; a readable `file://` source lives in one of them. */
    private fun appOwnedRoots(): List<File> =
        listOfNotNull(context.filesDir, context.cacheDir).mapNotNull { dir ->
            runCatching { dir.canonicalFile }.getOrNull()
        }

    /**
     * Imports an archive as a new project: media bytes are extracted into app-internal storage
     * (a staging tree under `imported/<new id>`) and the sources are RE-LINKED to those files,
     * so the project is immediately editable.
     *
     * Failure, cancellation and process death all leave nothing behind: extraction stops at the
     * next chunk once the coroutine is cancelled, the staging tree is removed on every failure
     * (an `Error` included), and a tree whose import died with the process still carries its
     * marker and is removed by the next import. The repository sees the project only after
     * every byte landed, and that commit itself cannot be cancelled half-way.
     */
    override suspend fun import(
        input: InputStream,
        repository: app.clipforge.core.model.ProjectRepository,
    ): ProjectArchivePort.ImportResult = importLock.withLock {
        withContext(Dispatchers.IO) {
            purgeAbandonedStaging()
            val newId = UUID.randomUUID().toString()
            val importRoot = File(context.filesDir, "$IMPORTED_DIR/$newId")
            val mediaDir = File(importRoot, "media")
            val staging = File(importRoot, STAGING_MARKER)
            val extracted = mutableMapOf<String, String>()   // sourceId → file uri
            val callerContext = currentCoroutineContext()
            var project: EditorProject? = null
            var extractionSucceeded = false
            try {
                // DISK-SPACE GATE: enforce the storage budget WHILE extracting. The budget comes
                // from filesDir (which exists; a not-yet-created mediaDir reports usableSpace = 0).
                // Usable-space math rather than free: reserved blocks are not ours.
                val usable = usableSpace(context.filesDir)
                // An unreadable free-space figure (0) gets the archive format's own total limit,
                // never an unlimited budget.
                val budget = if (usable > 0) usable * 9 / 10 else ProjectArchiveIO.Limits().maxTotalBytes
                val written = longArrayOf(0L)
                mediaDir.mkdirs()
                if (!staging.createNewFile()) {
                    throw java.io.IOException("Could not mark the import as in progress.")
                }
                ProjectArchiveIO.readStreaming(
                    input,
                    mediaSink = { name, entry ->
                        // Names were validated by readStreaming (single segment, no traversal); the
                        // id is compared in NFC so an archive re-packed with decomposed accents
                        // still matches its project. The canonical check is defense in depth.
                        val safeName = nfc(name)
                        val file = File(mediaDir, safeName)
                        if (!file.canonicalFile.startsWith(mediaDir.canonicalFile)) {
                            throw ProjectArchiveIO.ArchiveException("Unsafe media entry name: ${safeName.take(60)}")
                        }
                        // The id must be a plain name (a leading dot could hide a system file), and
                        // one id names one file: a second entry for the same id — composed and
                        // decomposed spellings, or two extensions — would silently replace the
                        // first, so the archive is refused instead.
                        val sourceId = safeName.substringBeforeLast('.')
                        if (!isPlainEntryId(sourceId)) {
                            throw ProjectArchiveIO.ArchiveException("Unsafe media entry name: ${safeName.take(60)}")
                        }
                        if (sourceId in extracted) {
                            throw ProjectArchiveIO.ArchiveException("Duplicate media entry for one source id: ${sourceId.take(60)}")
                        }
                        try {
                            QuotaOutputStream(file.outputStream(), written, budget).use { out ->
                                entry.copyTo(out) { callerContext.ensureActive() }
                            }
                        } catch (e: ProjectArchiveIO.ArchiveException) {
                            runCatching { file.delete() }
                            throw e
                        }
                        // Uri.fromFile: the CANONICAL Android file-URI form ("file:///…") — the same
                        // string ContentResolver/Uri.parse round-trips. File.toURI().toString()
                        // produces "file:/…" (single slash), which scheme checks parsed wrong.
                        extracted[sourceId] = android.net.Uri.fromFile(file).toString()
                        file.length()
                    },
                    onProjectJson = { json -> project = parseProjectJson(json) },
                )
                extractionSucceeded = true
            } finally {
                // Any failure — an Error such as OutOfMemoryError included, not only exceptions —
                // removes the staging tree; a half-extracted project is never left behind.
                if (!extractionSucceeded) importRoot.deleteRecursively()
            }
            val parsed = project
                ?: throw ProjectArchiveIO.ArchiveException("Archive has no project.json")
            val relinked = relink(parsed, newId, extracted)
            val missing = referencedSourceIds(parsed).filterNot { nfc(it) in extracted }
            withContext(NonCancellable) {
                // The marker goes before the commit: once the repository holds the project, this
                // tree is the project's media and must never look abandoned.
                if (!staging.delete()) {
                    importRoot.deleteRecursively()
                    throw java.io.IOException("Could not finalize the import.")
                }
                try {
                    repository.save(relinked)
                } catch (e: Throwable) {
                    importRoot.deleteRecursively()
                    throw e
                }
            }
            ProjectArchivePort.ImportResult(relinked, missing)
        }
    }

    /** The imported copy of [project]: a new id and name, every carried source re-linked to its extracted file. */
    private fun relink(project: EditorProject, newId: String, extracted: Map<String, String>): EditorProject =
        project.copy(
            metadata = project.metadata.copy(
                projectId = newId,
                name = "${project.metadata.name} (imported)",
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            ),
            mediaSources = project.mediaSources.copy(
                videos = project.mediaSources.videos.map { it.copy(uri = importedUri(it.id, extracted)) },
                images = project.mediaSources.images.map { it.copy(uri = importedUri(it.id, extracted)) },
                audio = project.mediaSources.audio.map { it.copy(uri = importedUri(it.id, extracted)) },
            ),
        )

    /**
     * The uri of a source after import. A source the archive carried points at its extracted
     * file. One it did NOT carry is MISSING, whatever its old uri said: a content:// uri from the
     * exporting device cannot resolve here (its provider grant died with that install), and a
     * file:// uri in an archive is only the word of whoever packed it — kept, it would make the
     * project read, and a later archive export copy out, a file this app never imported. Clearing
     * it makes the relink flow (not a silent broken clip, not a foreign file) pick it up.
     */
    private fun importedUri(id: String, extracted: Map<String, String>): String =
        extracted[nfc(id)] ?: ""

    /** OutputStream that fails once the cumulative extraction exceeds [budget] bytes. */
    private class QuotaOutputStream(
        private val delegate: OutputStream,
        private val used: LongArray,
        private val budget: Long,
    ) : OutputStream() {
        private fun charge(n: Int) {
            if (used[0] + n > budget) {
                throw ProjectArchiveIO.ArchiveException(
                    "Not enough storage to import: the archive exceeds the " +
                        "${ProjectArchiveIO.formatSize(budget)} budget.",
                )
            }
            used[0] += n
        }

        override fun write(b: Int) {
            charge(1)
            delegate.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            charge(len)
            delegate.write(b, off, len)
        }

        override fun flush() {
            delegate.flush()
        }

        override fun close() {
            delegate.close()
        }
    }

    /** Decodes the project JSON, or refuses it with one reason a user can act on. */
    private fun parseProjectJson(json: String): EditorProject = try {
        ProjectSerialization.deserialize(json)
    } catch (e: ProjectVersionException) {
        throw ProjectArchiveIO.ArchiveException(
            "The archive was saved by a newer ClipForge version (schema v${e.fileVersion}) and cannot be imported here.",
            e,
        )
    } catch (e: Exception) {
        throw ProjectArchiveIO.ArchiveException("Archive project.json is not a valid ClipForge project.", e)
    }

    /** For app start: removes the media trees of imports that died with the process. */
    suspend fun purgeAbandonedImports() = importLock.withLock { purgeAbandonedStaging() }

    /** Deletes staging trees whose import died with the process; they still carry the marker. Caller holds [importLock]. */
    private fun purgeAbandonedStaging() {
        File(context.filesDir, IMPORTED_DIR)
            .listFiles { dir -> dir.isDirectory && File(dir, STAGING_MARKER).exists() }
            ?.forEach { it.deleteRecursively() }
    }

    private fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

    /** True for an id that is a single plain path segment (letters, digits, `_`, `-`, `.`). */
    private fun isPlainEntryId(id: String): Boolean =
        id.isNotEmpty() && id.length <= 128 && id.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' } &&
            !id.startsWith('.')

    /** (sourceId, extension, uri) for every media source of the project. */
    private fun mediaEntries(project: EditorProject): List<Triple<String, String, String>> {
        val videos = project.mediaSources.videos.map { Triple(it.id, extOf(it.mimeType), it.uri) }
        val images = project.mediaSources.images.map { Triple(it.id, extOf(it.mimeType), it.uri) }
        val audio = project.mediaSources.audio.map { Triple(it.id, extOf(it.mimeType), it.uri) }
        return videos + images + audio
    }

    /** Every source id referenced by clips (for the missing-media report). */
    private fun referencedSourceIds(project: EditorProject): Set<String> {
        val clips = project.timeline.videoTracks.flatMap { it.clips } +
            project.timeline.audioTracks.flatMap { it.clips } +
            project.timeline.overlayTracks.flatMap { it.clips }
        return clips.mapNotNull { it.sourceRef }.toSet()
    }

    private fun extOf(mime: String): String = when (mime) {
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "video/3gpp" -> "3gp"
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "audio/mpeg" -> "mp3"
        "audio/mp4" -> "m4a"
        "audio/wav", "audio/x-wav" -> "wav"
        "audio/ogg" -> "ogg"
        "audio/flac" -> "flac"
        else -> "bin"
    }
}
