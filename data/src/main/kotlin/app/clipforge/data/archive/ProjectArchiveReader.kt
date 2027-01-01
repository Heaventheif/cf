package app.clipforge.data.archive

import app.clipforge.data.archive.ProjectArchiveIO.ArchiveContents
import app.clipforge.data.archive.ProjectArchiveIO.ArchiveException
import app.clipforge.data.archive.ProjectArchiveIO.BoundedEntry
import app.clipforge.data.archive.ProjectArchiveIO.Limits
import app.clipforge.data.archive.ProjectArchiveIO.MEDIA_PREFIX
import app.clipforge.data.archive.ProjectArchiveIO.MediaFile
import app.clipforge.data.archive.ProjectArchiveIO.PROJECT_ENTRY
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * The reading half of [ProjectArchiveIO]: one validated pass over an archive's entries, shared by
 * the buffering [read] (whole entries in memory, JVM tests) and by [readStreaming] (media copied
 * straight to its destination, the Android import).
 */
internal object ProjectArchiveReader {
    /** Receives the accepted entries of one pass over an archive. */
    private interface EntryVisitor {
        fun onProject(json: String)

        /** Copies the entry out and returns the number of bytes it wrote. */
        fun onMedia(name: String, entry: BoundedEntry): Long
    }

    /** Mutable state of one pass: the names seen, the bytes counted, the project JSON once read. */
    private class PassState {
        val seen = HashSet<String>()
        var totalBytes = 0L
        var projectJson: String? = null
    }

    /**
     * One pass over the entries of [zip]: every name is validated against the layout rules, the
     * entry-count and total-size limits are enforced, and each accepted entry is handed to
     * [visitor]. Returns the project JSON, or null when the archive has none.
     */
    private fun walk(zip: ZipInputStream, limits: Limits, visitor: EntryVisitor): String? {
        val state = PassState()
        try {
            // EVERY entry counts toward maxEntryCount — including DIRECTORY entries (they occupy
            // central-directory space like any other) and duplicates (rejected by the name check).
            var entryCount = 0
            var entry = zip.nextEntry
            while (entry != null) {
                entryCount++
                if (entryCount > limits.maxEntryCount) entryCountExceeded(limits)
                if (!entry.isDirectory) handle(entry, zip, limits, state, visitor)
                entry = zip.nextEntry
            }
        } catch (e: ZipException) {
            // An encrypted, truncated or otherwise undecodable entry: one clear reason instead
            // of the ZIP stream's own wording.
            throw ArchiveException("The archive is damaged or uses an unsupported ZIP feature.", e)
        } catch (e: EOFException) {
            throw ArchiveException("The archive is damaged: it ends before its last entry.", e)
        }
        return state.projectJson
    }

    private fun handle(
        entry: ZipEntry,
        zip: ZipInputStream,
        limits: Limits,
        state: PassState,
        visitor: EntryVisitor,
    ) {
        // Checked before the layout routing so that a control character in ANY name (also one
        // that mimics project.json) is reported as what it is.
        if (entry.name.any { it.isISOControl() }) {
            throw ArchiveException("Archive entry name contains a control character: ${ProjectArchiveIO.shown(entry.name)}")
        }
        when {
            entry.isDirectory -> Unit // tolerated but ignored (our writer never makes them)
            entry.name == PROJECT_ENTRY -> handleProject(zip, limits, state, visitor)
            entry.name.startsWith(MEDIA_PREFIX) -> handleMedia(entry, zip, limits, state, visitor)
            else ->
                throw ArchiveException(
                    "Unexpected archive entry: ${ProjectArchiveIO.shown(entry.name)}"
                )
        }
    }

    private fun handleProject(
        zip: ZipInputStream,
        limits: Limits,
        state: PassState,
        visitor: EntryVisitor,
    ) {
        ProjectArchiveIO.validateEntryName(PROJECT_ENTRY, state.seen)
        val bytes = ProjectArchiveIO.readBounded(zip, limits.maxProjectJsonBytes, "project.json")
        val json = bytes.toString(Charsets.UTF_8)
        state.projectJson = json
        state.totalBytes += bytes.size
        visitor.onProject(json)
    }

    private fun handleMedia(
        entry: ZipEntry,
        zip: ZipInputStream,
        limits: Limits,
        state: PassState,
        visitor: EntryVisitor,
    ) {
        ProjectArchiveIO.validateEntryName(entry.name, state.seen)
        val name = entry.name.removePrefix(MEDIA_PREFIX)
        if (name.isEmpty() || name.contains('/')) {
            throw ArchiveException("Unsafe media entry name: ${ProjectArchiveIO.shown(entry.name)}")
        }
        // The total-size limit is enforced BEFORE the visitor writes: the entry's own cap is the
        // SMALLER of the per-entry limit and the REMAINING total budget — an archive that would
        // exceed maxTotalBytes never lands those bytes on disk first.
        val remainingTotal = limits.maxTotalBytes - state.totalBytes
        if (remainingTotal <= 0L) totalSizeExceeded()
        val bounded =
            BoundedEntry(
                zip,
                minOf(limits.maxEntryBytes, remainingTotal),
                "media entry '${ProjectArchiveIO.shown(name.take(40))}'",
            )
        val written = visitor.onMedia(name, bounded)
        if (state.totalBytes + written > limits.maxTotalBytes) totalSizeExceeded()
        state.totalBytes += written
    }

    private fun entryCountExceeded(limits: Limits): Nothing =
        throw ArchiveException("Archive has more than ${limits.maxEntryCount} entries.")

    private fun totalSizeExceeded(): Nothing =
        throw ArchiveException("Archive exceeds the total size limit.")

    /**
     * Media entries are handed to [mediaSink] ONE AT A TIME and copied straight to their
     * destination — a video of any supported size never lands on the heap (buffering whole entries
     * used to throw OutOfMemoryError, which is an Error and escaped every `catch (e: Exception)`).
     *
     * [onProjectJson] receives the project JSON as soon as it has been read, so a caller can refuse
     * an invalid project before any later media entry is extracted. Our writer puts `project.json`
     * first; an archive that lists it last is still validated before it is used.
     */
    fun readStreaming(
        input: InputStream,
        limits: Limits,
        onProjectJson: (String) -> Unit,
        mediaSink: (name: String, entry: BoundedEntry) -> Long,
    ): String {
        val zip = ZipInputStream(input.buffered())
        val projectJson = zip.use { z ->
            walk(
                z,
                limits,
                object : EntryVisitor {
                    override fun onProject(json: String) = onProjectJson(json)

                    override fun onMedia(name: String, entry: BoundedEntry): Long =
                        mediaSink(name, entry)
                },
            )
        }
        return projectJson ?: throw ArchiveException("Archive has no project.json")
    }

    /** Reads an archive: the project JSON and every media entry's bytes. */
    fun read(input: InputStream, limits: Limits): ArchiveContents {
        val zip = ZipInputStream(input.buffered())
        val media = mutableListOf<MediaFile>()
        val projectJson = zip.use { z ->
            walk(
                z,
                limits,
                object : EntryVisitor {
                    override fun onProject(json: String) = Unit

                    override fun onMedia(name: String, entry: BoundedEntry): Long {
                        val out = ByteArrayOutputStream()
                        val written = entry.copyTo(out)
                        media += MediaFile(name, out.toByteArray())
                        return written
                    }
                },
            )
        }
        return ArchiveContents(
            projectJson ?: throw ArchiveException("Archive has no project.json"),
            media,
        )
    }
}
