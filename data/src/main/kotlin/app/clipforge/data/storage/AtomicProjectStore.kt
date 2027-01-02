package app.clipforge.data.storage

import app.clipforge.core.model.serialization.ProjectSerialization
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap

/**
 * Atomic file writer: write temp → fsync → rename, with a .bak of the previous good file. A
 * crash mid-save can never corrupt the current file beyond recovery from .bak.
 */
open class AtomicProjectStore(private val directory: File) {

    init {
        require(directory.isDirectory || directory.mkdirs()) { "Cannot create ${directory.path}" }
    }

    private val locks = ConcurrentHashMap<String, Any>()

    /**
     * Project ids whose MAIN file was last written by THIS store instance with validated=true
     * (decodable by construction): the .bak rotation below can then skip re-parsing the
     * target — the full JSON deserialize was the dominant cost of every autosave.
     */
    private val validatedMains = ConcurrentHashMap.newKeySet<String>()

    /**
     * True when the id cannot escape the store directory (no separators, NUL, ':' or dot names)
     * and names a visible file (no control characters, no leading dot).
     */
    fun isSafeId(projectId: String): Boolean = isSafeProjectId(projectId)

    /** Rejects ids that could escape the store directory (path traversal / separators / NUL). */
    private fun requireSafeId(projectId: String) {
        require(isSafeId(projectId)) {
            "Project id must not contain path separators or traversal sequences."
        }
    }

    /**
     * Reads [file] as text unless it is larger than [MAX_PROJECT_FILE_BYTES]; an oversized file
     * is not a project this app wrote and is reported as unreadable instead of being loaded.
     */
    private fun readCapped(file: File?): String? {
        if (file == null) return null
        if (file.length() > MAX_PROJECT_FILE_BYTES) return null
        return file.readText()
    }

    open fun projectFile(projectId: String): File = File(directory, "$projectId.json")
    open fun backupFile(projectId: String): File = File(directory, "$projectId.json.bak")

    /**
     * Every project JSON file in the store directory (NOT .bak/tmp files) — the crash-recovery
     * reconciliation scan. Open for tests (the repository fakes delegate it).
     */
    open fun projectFilesInStoreDirectory(): List<File> =
        directory.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?: emptyList()

    /**
     * Atomically writes [content] for [projectId]. On success the previous file becomes the .bak.
     * Open for tests (repository integrity tests fake the store).
     *
     * P3.13: [validated] — true when the caller JUST produced [content] with the project
     * serializer (RoomProjectRepository.persist serializes the EditorProject and hands it
     * straight here). Such content is decodable by construction; the write skips the
     * deserialize-the-whole-JSON validation pass (an autosave was paying a FULL parse on
     * every save). The default false keeps the validating behavior for every other caller
     * (recovery tooling, tests, hand-built content) — the .bak rotation STILL only promotes
     * decodable mains, unvalidated writes included.
     */
    @Throws(IOException::class)
    open fun write(projectId: String, content: String, validated: Boolean = false) {
        // Serialize per project: the tmp→bak→rename sequence below must never
        // interleave with another write of the same project.
        requireSafeId(projectId)
        val monitor = locks.computeIfAbsent(projectId) { Any() }
        synchronized(monitor) {
            val target = projectFile(projectId)
            // Per-call temp file: even under reentrancy/debug failures no two
            // writers ever share a tmp path.
            val tmp = File.createTempFile("$projectId-", ".tmp", directory)
            try {
                // Never touch a source media file: this store owns its directory only.
                tmp.outputStream().use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                    out.flush()
                    out.fd.sync()   // fsync: temp content is durable before rename
                }
                // Validate BEFORE rotating the backup: the .bak must never be replaced with a
                // known-bad copy. A write whose content would not decode (corrupt upstream data,
                // half-serialized state) is refused outright — the main file AND the .bak both
                // keep their current content. A VALIDATED write skips this full parse (the
                // caller just serialized the object — decodable by construction), but only when
                // the content is non-blank (a blank guard is nearly free and still catches the
                // worst corruption).
                if (!validated || content.isBlank()) {
                    if (verdict(content) == FileVerdict.UNDECODABLE) {
                        throw IOException("Refusing to commit: content does not decode as a project file.")
                    }
                }
                if (target.exists()) {
                    // Rotate only a DECodable main file into the .bak: an undecodable main
                    // (an earlier interrupted write, already covered by the .bak fallback in
                    // read()) must not be promoted over the last known-good backup. When THIS
                    // store wrote the target with validated=true (tracked in validatedMains),
                    // the re-parse is redundant — the file is decodable by construction.
                    val targetKnownDecodable = validatedMains.contains(projectId)
                    if (targetKnownDecodable || verdict(readCapped(target)) == FileVerdict.DECODABLE) {
                        // ATOMIC .bak rotation (task 4): the old copyTo(overwrite=true) wrote
                        // the backup IN PLACE — a crash mid-copy left a HALF-WRITTEN .bak just
                        // as the main file was about to rotate away, destroying BOTH recovery
                        // points. The old bytes now go to a staging file, fsynced, then renamed
                        // over the .bak name: at every instant the .bak is either the previous
                        // complete backup or the new complete one — never partial.
                        rotateBackup(target, backupFile(projectId))
                    }
                } else {
                    // First save: the .bak starts as a copy of the good content so a
                    // crash during a *later* save always has a recovery point. Staged
                    // +fsync +rename (never a raw in-place copyTo: a crash mid-copy
                    // would leave a HALF-WRITTEN .bak).
                    stageFirstBackup(tmp, backupFile(projectId))
                }
                if (!tmp.renameTo(target)) {
                    // Cross-device fallback (should not happen within one dir).
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                syncDirectory()
                if (validated && !content.isBlank()) validatedMains.add(projectId) else validatedMains.remove(projectId)
            } finally {
                // A failed write must not litter the store directory.
                if (tmp.exists()) tmp.delete()
            }
        }
    }

    /**
     * Makes the rename durable: the file's data was fsynced, but without this a power loss right
     * after a save can still lose the new directory entry. Best effort by design — a filesystem
     * that refuses to open a directory keeps the atomic rename, only the crash window stays.
     */
    private fun syncDirectory() {
        try {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: IOException) {
        }
    }

    /**
     * Deletes the temp files an interrupted write left in the store directory (process death
     * between `createTempFile` and the rename skips the `finally` that removes them). Only files
     * older than [olderThanMs] go, so a write in progress elsewhere is never touched.
     */
    open fun purgeStaleTempFiles(olderThanMs: Long = STALE_TEMP_MS, now: Long = System.currentTimeMillis()) {
        val cutoff = now - olderThanMs
        directory.listFiles { f -> f.isFile && f.name.endsWith(TEMP_SUFFIX) && f.lastModified() < cutoff }
            ?.forEach { it.delete() }
    }

    /** First-save .bak: stream tmp → `.bak.tmp`, fsync, atomic rename (crash-safe like rotateBackup). */
    private fun stageFirstBackup(source: File, bak: File) {
        val staging = File(bak.parentFile, bak.name + ".tmp")
        try {
            source.inputStream().use { input ->
                staging.outputStream().use { out ->
                    input.copyTo(out)
                    out.flush()
                    out.fd.sync()
                }
            }
            if (!staging.renameTo(bak)) {
                staging.copyTo(bak, overwrite = true)
                staging.delete()
            }
        } finally {
            if (staging.exists()) staging.delete()
        }
    }

    /**
     * Replaces [bak] with the CURRENT bytes of [oldTarget], crash-safely: stream oldTarget →
     * `.bak.tmp` (same directory), fsync, then the atomic rename. A crash anywhere leaves the
     * .bak as EITHER the previous complete file or the new complete one.
     *
     * The failure hook is open for the interrupted-rotation tests: a hook that throws makes
     * the NEXT fsync call fail, simulating a crash mid-rotation without real process death.
     */
    private fun rotateBackup(oldTarget: File, bak: File) {
        val staging = File(bak.parentFile, bak.name + ".tmp")
        try {
            oldTarget.inputStream().use { input ->
                staging.outputStream().use { out ->
                    input.copyTo(out)
                    out.flush()
                    out.fd.sync()   // the staged bytes are durable BEFORE they replace the .bak
                }
            }
            onBackupRotating()
            if (!staging.renameTo(bak)) {
                // Cross-device fallback (should not happen within one dir).
                staging.copyTo(bak, overwrite = true)
                staging.delete()
            }
        } finally {
            if (staging.exists()) staging.delete()
        }
    }

    /** Failure-injection seam for tests: invoked just before the staged .bak is renamed. */
    protected open fun onBackupRotating() {}

    /**
     * Reads the project content; falls back to the .bak when the main file is missing/corrupt
     * (interrupted save). Open for tests.
     *
     * DEFECT #8: "corrupt" now means "fails to decode with the REAL deserializer" — the old
     * `looksValid` accepted any JSON containing "metadata" (e.g. `{"metadata":{}}`), so the
     * fallback re-read the same broken main file and the .bak was never reached.
     *
     * A NEWER-schema main file is NOT "corrupt": its content is returned as-is so the caller
     * (RoomProjectRepository.open) raises NewerSchema — never silently replacing the user's
     * newer data with an older backup.
     */
    open fun read(projectId: String): String? {
        // M10: an unsafe id can never name a file this store wrote — report "no project"
        // instead of building a path that could point outside the store directory.
        if (!isSafeId(projectId)) return null
        // P3.12: read under the SAME per-project monitor as write() — an unguarded read could
        // observe the tmp→bak→rename rotation mid-flight (torn/partial state that decodes wrong
        // or fails). read() racing read() is harmless; read racing WRITE is the defect.
        val monitor = locks.computeIfAbsent(projectId) { Any() }
        return synchronized(monitor) {
            val target = projectFile(projectId)
            if (target.exists()) {
                val text = readCapped(target)
                if (text != null) {
                    when (verdict(text)) {
                        FileVerdict.DECODABLE -> return@synchronized text
                        FileVerdict.NEWER_SCHEMA -> return@synchronized text   // surfaced, not backed-up-over
                        FileVerdict.UNDECODABLE -> Unit          // fall through to the .bak
                    }
                }
            }
            val bak = backupFile(projectId)
            if (bak.exists()) {
                val text = readCapped(bak)
                if (text != null && verdict(text) == FileVerdict.DECODABLE) return@synchronized text
            }
            null
        }
    }

    /** Result of an interrupted-save simulation check. */
    data class Integrity(val mainOk: Boolean, val backupOk: Boolean, val content: String?)

    /**
     * Deletes the project's main file AND its .bak, under the SAME per-project monitor as
     * write()/read()/inspect(): an unguarded file deletion racing a read()/recoverAfterCrash()
     * could observe a half-deleted pair (main gone, .bak still readable) and resurrect the
     * project from the very backup the delete was about to remove.
     */
    open fun delete(projectId: String) {
        requireSafeId(projectId)
        val monitor = locks.computeIfAbsent(projectId) { Any() }
        synchronized(monitor) {
            projectFile(projectId).delete()
            backupFile(projectId).delete()
        }
    }

    open fun inspect(projectId: String): Integrity {
        requireSafeId(projectId)
        return synchronized(locks.computeIfAbsent(projectId) { Any() }) {
            // P3.12: same per-project monitor as write()/read(). Each file is read and parsed
            // ONCE; the content choice mirrors read().
            val main = readCapped(projectFile(projectId).takeIf { it.exists() })
            val bak = readCapped(backupFile(projectId).takeIf { it.exists() })
            val mainVerdict = main?.let { verdict(it) }
            val bakOk = bak?.let { verdict(it) } == FileVerdict.DECODABLE
            val content = when {
                mainVerdict == FileVerdict.DECODABLE || mainVerdict == FileVerdict.NEWER_SCHEMA -> main
                bakOk -> bak
                else -> null
            }
            Integrity(mainVerdict == FileVerdict.DECODABLE, bakOk, content)
        }
    }

    companion object {
        const val TEMP_SUFFIX = ".tmp"

        /** No write of this store lasts anywhere near this; beyond it a temp file is garbage. */
        const val STALE_TEMP_MS = 60L * 60 * 1000

        /** The same ceiling the archive import applies to project JSON; no real project is near it. */
        const val MAX_PROJECT_FILE_BYTES = 64L * 1024 * 1024

        /**
         * The one rule for a project id that may name a file: a non-empty, reasonably short string
         * without path separators, traversal or dot names, NUL, ':' or any control character.
         * Other owners of project-keyed paths (covers, the imported media tree) share it.
         */
        fun isSafeProjectId(projectId: String): Boolean =
            projectId.isNotEmpty() && projectId.length <= 128 &&
                !projectId.contains('/') && !projectId.contains('\\') &&
                !projectId.contains('\u0000') && projectId != "." && projectId != ".." &&
                !projectId.startsWith('.') &&
                projectId.none { it == ':' || it.isISOControl() } // ':' could form a URI-ish path on some filesystems
    }

    private enum class FileVerdict { DECODABLE, NEWER_SCHEMA, UNDECODABLE }

    /**
     * The REAL validity check (defect #8): the content must decode with ProjectSerialization's
     * file deserializer — the same one open() uses. JSON-parseability alone is NOT validity.
     * A newer-schema file gets its own verdict so it is never mistaken for corruption.
     */
    private fun verdict(text: String?): FileVerdict {
        if (text == null || text.isBlank()) return FileVerdict.UNDECODABLE
        return try {
            ProjectSerialization.deserializeFile(text)
            FileVerdict.DECODABLE
        } catch (e: app.clipforge.core.model.serialization.ProjectVersionException) {
            FileVerdict.NEWER_SCHEMA
        } catch (_: Exception) {
            FileVerdict.UNDECODABLE
        }
    }
}

