package app.clipforge.feature.export

import android.content.ContentValues
import android.content.ContentResolver
import android.net.Uri
import android.provider.MediaStore
import android.os.Environment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Transaction-like MediaStore publisher. The copy is not an atomic filesystem move: the
 * destination row remains pending until the copied bytes are verified.
 */
internal class MediaStorePublisher(
    private val operations: Operations,
    private val onCleanupFailure: (String) -> Unit = {},
) {
    /** Last publish failure (null after a success) — surfaced to the user instead of a generic message. */
    @Volatile
    var lastFailure: Throwable? = null
        private set

    interface Operations {
        suspend fun insert(displayName: String, mimeType: String = "video/mp4", relativeDir: String = Environment.DIRECTORY_MOVIES + "/ClipForge"): String?
        suspend fun copy(tempFile: File, destinationUri: String): Long
        suspend fun verify(destinationUri: String, expectedBytes: Long): Boolean
        suspend fun commit(destinationUri: String): Boolean
        suspend fun delete(destinationUri: String): Boolean
    }

    suspend fun publish(tempFile: File, displayName: String, mimeType: String = "video/mp4", relativeDir: String = Environment.DIRECTORY_MOVIES + "/ClipForge"): String? {
        var destinationUri: String? = null
        var committed = false
        lastFailure = null
        try {
            if (!tempFile.isFile || tempFile.length() <= 0L) {
                throw IOException("Temporary export is missing or empty.")
            }
            val expectedBytes = tempFile.length()
            destinationUri = withContext(NonCancellable) { operations.insert(displayName, mimeType, relativeDir) }
            currentCoroutineContext().ensureActive()
            if (destinationUri == null) {
                lastFailure = IOException("MediaStore refused to create the output file (insert returned null).")
                return null
            }
            if (!isValidContentUri(destinationUri)) {
                throw IOException("MediaStore returned an invalid URI.")
            }

            val copiedBytes = operations.copy(tempFile, destinationUri)
            currentCoroutineContext().ensureActive()
            if (copiedBytes <= 0L || copiedBytes != expectedBytes) {
                throw IOException("MediaStore copy size did not match the temporary export.")
            }
            if (!operations.verify(destinationUri, copiedBytes)) {
                throw IOException("Published output could not be read back or had an invalid size.")
            }
            currentCoroutineContext().ensureActive()
            // Do not let cancellation interrupt the commit acknowledgement: if
            // the provider has already published the row, cleanup must not delete it.
            val commitSucceeded = withContext(NonCancellable) { operations.commit(destinationUri) }
            if (commitSucceeded) committed = true
            currentCoroutineContext().ensureActive()
            if (!commitSucceeded) {
                throw IOException("MediaStore did not publish the pending output row.")
            }

            // Mark success immediately after the pending-state update is verified;
            // unrelated later cleanup must never delete a published video.
            return destinationUri
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastFailure = e
            runCatching { android.util.Log.e("ClipForgeExport", "MediaStore publish failed", e) }
            currentCoroutineContext().ensureActive()
            return null
        } finally {
            val failedUri = destinationUri
            if (failedUri != null && !committed) {
                val deleted = runCatching {
                    withContext(NonCancellable) { operations.delete(failedUri) }
                }.getOrDefault(false)
                if (!deleted) runCatching { onCleanupFailure(failedUri) }
            }
        }
    }
}

/** Pure-Kotlin content-URI check: "content://" scheme + non-blank authority. */
internal fun isValidContentUri(uri: String): Boolean {
    val schemeEnd = uri.indexOf("://")
    if (schemeEnd <= 0) return false
    val scheme = uri.substring(0, schemeEnd)
    if (!scheme.equals("content", ignoreCase = true)) return false
    val rest = uri.substring(schemeEnd + 3)
    val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
    val authority = if (authorityEnd < 0) rest else rest.substring(0, authorityEnd)
    return authority.isNotBlank()
}

/** Android ContentResolver adapter used by the repository and by no policy code. */
internal class ContentResolverMediaStoreOperations(
    private val resolver: ContentResolver,
) : MediaStorePublisher.Operations {
    override suspend fun insert(displayName: String, mimeType: String, relativeDir: String): String? = withContext(Dispatchers.IO) {
        // Use the generic MediaColumns constants: they are the SAME underlying column names as the
        // Video.* aliases, but inserting into the AUDIO collection with Video.* constant STRINGS is
        // rejected outright on some OEM MediaStore providers (realme/Oplus ColorOS: insert returns
        // null / throws IllegalArgumentException) — the WAV audio-only export then failed with
        // "MediaStore refused to create the output file".
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = if (mimeType.startsWith("audio/")) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        resolver.insert(collection, values)?.toString()
    }

    override suspend fun copy(tempFile: File, destinationUri: String): Long = withContext(Dispatchers.IO) {
        var copied = 0L
        tempFile.inputStream().use { input ->
            val output = resolver.openOutputStream(Uri.parse(destinationUri), "w")
                ?: throw IOException("MediaStore returned no output stream.")
            output.use { out ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        out.write(buffer, 0, read)
                        copied += read
                    }
                }
                out.flush()
            }
        }
        copied
    }

    override suspend fun verify(destinationUri: String, expectedBytes: Long): Boolean = withContext(Dispatchers.IO) {
        val uri = Uri.parse(destinationUri)
        // A row that is still IS_PENDING very often reports SIZE = 0 (the provider only refreshes it
        // after the pending flag is cleared) — that is NOT a failed copy.
        val reportedSize = runCatching {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
        }.getOrNull()
        if (reportedSize != null && reportedSize > 0L && reportedSize != expectedBytes) {
            return@withContext false
        }
        // The file's real length (fstat) catches truncation without re-reading gigabytes.
        val statSize = runCatching {
            resolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        }.getOrNull()
        if (statSize != null && statSize >= 0L) return@withContext statSize == expectedBytes
        // Length unknown (pipe-backed provider): read back. Best-effort, some providers refuse to reopen a pending row for reading.
        val readBack = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                }
                total
            }
        }
        val failure = readBack.exceptionOrNull()
        if (failure is CancellationException) throw failure
        val total = readBack.getOrNull() ?: return@withContext true
        total == expectedBytes
    }

    override suspend fun commit(destinationUri: String): Boolean = withContext(Dispatchers.IO) {
        // MediaColumns (not the Video aliases) — the pending flag lives on the shared column name;
        // updating an AUDIO row (WAV export) through the video-aliased ContentValues is rejected by
        // the same OEM providers, leaving the row IS_PENDING forever (invisible file).
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(Uri.parse(destinationUri), values, null, null) > 0
    }

    override suspend fun delete(destinationUri: String): Boolean = withContext(Dispatchers.IO) {
        resolver.delete(Uri.parse(destinationUri), null, null) > 0
    }

    private companion object {
        const val COPY_BUFFER_BYTES = 64 * 1024
    }
}
