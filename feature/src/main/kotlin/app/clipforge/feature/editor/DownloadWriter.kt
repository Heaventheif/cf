package app.clipforge.feature.editor

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.net.HttpURLConnection
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Writes a response body into the media folder: identifies the content from its first bytes,
 * applies the size budget of that family, streams under a `.part` name with cancellation and a cap
 * on the bytes read, and moves the file into place only once it is complete.
 */
internal object DownloadWriter {
    private const val PART_SUFFIX = ".part"

    /** Free space is re-checked between chunks after this many bytes. */
    private const val SPACE_CHECK_BYTES = 16L * 1024 * 1024

    /** Streams [connection]'s body into [dir]. The caller disconnects [connection]. */
    suspend fun write(connection: HttpURLConnection, dir: File): DownloadedMedia =
        write(
            input = connection.inputStream,
            headerMime = connection.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty(),
            announcedBytes = connection.contentLengthLong,
            disposition = connection.getHeaderField("Content-Disposition"),
            dir = dir,
        )

    /**
     * Streams [input] into [dir] and closes it. [announcedBytes] is the Content-Length (-1 when
     * the server did not send one); [disposition] is the Content-Disposition header.
     */
    suspend fun write(
        input: InputStream,
        headerMime: String,
        announcedBytes: Long,
        disposition: String?,
        dir: File,
    ): DownloadedMedia {
        val stream = PushbackInputStream(input, MediaSniffer.HEAD_BYTES)
        try {
            val head = ByteArray(MediaSniffer.HEAD_BYTES)
            var headLength = 0
            while (headLength < head.size) {
                val n = stream.read(head, headLength, head.size - headLength)
                if (n < 0) break
                headLength += n
            }
            val look = MediaSniffer.look(head, headLength)
            if (look.isText) DownloadFailures.notMedia()
            if (headLength == 0) DownloadFailures.emptyFile()
            // The sniffed bytes are the start of the file: they go back so the copy begins at
            // byte 0, or every download would arrive without its header.
            stream.unread(head, 0, headLength)
            val mime = MediaDownloader.chooseMime(headerMime, look.mime)
            val cap = DownloadPolicy.maxBytesFor(mime)
            // A server that announces more than the budget, or more than the device can hold, is
            // refused before a single byte reaches app storage.
            DownloadPolicy.checkBudget(announcedBytes = announcedBytes, cap = cap, dir = dir)
            val name = DownloadPolicy.fileName(disposition, mime)
            // The random middle keeps two downloads that start in the same millisecond apart.
            val file = File(dir, "${System.currentTimeMillis()}-${UUID.randomUUID()}-$name")
            val part = File(dir, file.name + PART_SUFFIX)
            var complete = false
            try {
                part.outputStream().use { copyCapped(stream, it, cap, dir) }
                complete = true
            } finally {
                if (!complete) part.delete()
            }
            if (!part.renameTo(file)) {
                part.delete()
                throw MediaDownloadException(
                    MediaDownloadException.Kind.BAD_RESPONSE,
                    "The downloaded file could not be moved into place.",
                )
            }
            return DownloadedMedia(file, mime)
        } finally {
            stream.close()
        }
    }

    /**
     * Streams [input] to [output] while checking for cancellation between chunks and stopping at
     * [cap] bytes. The cap is enforced on the bytes actually read, so a server that under-reports
     * Content-Length cannot fill the disk either; the free space of [dir] is re-checked while the
     * stream runs, so a disk that fills up from another writer stops the download with a reason
     * instead of an I/O error.
     */
    private suspend fun copyCapped(input: InputStream, output: OutputStream, cap: Long, dir: File) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        var sinceSpaceCheck = 0L
        var read = input.read(buffer)
        while (read >= 0) {
            coroutineContext.ensureActive()
            total += read
            if (total > cap) DownloadFailures.tooLarge(cap)
            sinceSpaceCheck += read
            if (sinceSpaceCheck >= SPACE_CHECK_BYTES) {
                sinceSpaceCheck = 0
                DownloadPolicy.checkFreeSpace(dir)
            }
            output.write(buffer, 0, read)
            read = input.read(buffer)
        }
    }

    /** Deletes `.part` files an earlier interrupted download left behind in [dir]. */
    fun purgeStalePartials(dir: File) {
        dir.listFiles { f -> f.isFile && f.name.endsWith(PART_SUFFIX) }?.forEach { it.delete() }
    }
}
