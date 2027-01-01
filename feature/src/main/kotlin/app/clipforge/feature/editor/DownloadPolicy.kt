package app.clipforge.feature.editor

import java.io.File
import java.net.URLDecoder

/** Size and naming rules of a download: per-family byte caps, the free-space margin, file names. */
internal object DownloadPolicy {
    /** Anything that is not audio or image (video, unknown) takes [MAX_VIDEO_BYTES]. */
    const val MAX_VIDEO_BYTES = 2L * 1024 * 1024 * 1024
    const val MAX_AUDIO_BYTES = 512L * 1024 * 1024
    const val MAX_IMAGE_BYTES = 64L * 1024 * 1024

    /** Storage that must stay free after the download; a download may never fill the disk. */
    const val FREE_SPACE_MARGIN_BYTES = 64L * 1024 * 1024
    private const val MAX_NAME_LENGTH = 60

    fun maxBytesFor(mime: String): Long =
        when {
            mime.startsWith("image/") -> MAX_IMAGE_BYTES
            mime.startsWith("audio/") -> MAX_AUDIO_BYTES
            else -> MAX_VIDEO_BYTES
        }

    /** Refuses a download that exceeds its [cap] or would leave less than the margin on [dir]. */
    fun checkBudget(announcedBytes: Long, cap: Long, dir: File) {
        if (announcedBytes > cap) {
            throw MediaDownloadException(
                MediaDownloadException.Kind.TOO_LARGE,
                "File is too large to import (the limit is ${bytesAsMb(cap)}).",
            )
        }
        val free = dir.usableSpace
        if (free > 0 && announcedBytes > free - FREE_SPACE_MARGIN_BYTES) noSpace()
    }

    /**
     * Refuses to continue once [dir] has less than the margin left. A `usableSpace` of 0 means the
     * file system did not answer, not an empty disk: that case is left to the write itself.
     */
    fun checkFreeSpace(dir: File) {
        val free = dir.usableSpace
        if (free > 0 && free < FREE_SPACE_MARGIN_BYTES) noSpace()
    }

    private fun noSpace(): Nothing =
        throw MediaDownloadException(
            MediaDownloadException.Kind.NO_SPACE,
            "Not enough free storage for this file.",
        )

    /**
     * The file name from the Content-Disposition header (or the MIME type), safe for the file
     * system.
     */
    fun fileName(disposition: String?, mime: String): String {
        val header = disposition.orEmpty()
        val encoded = Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(header)
        val plain = Regex("filename=\"?([^\";]+)", RegexOption.IGNORE_CASE).find(header)
        val raw =
            encoded?.let {
                runCatching { URLDecoder.decode(it.groupValues[1], "UTF-8") }.getOrNull()
            } ?: plain?.groupValues?.get(1) ?: "media.${mime.substringAfter('/', "mp4")}"
        // Keep the tail (the extension) and stay well under the file-system name limit.
        return raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").takeLast(MAX_NAME_LENGTH)
    }

    fun bytesAsMb(bytes: Long): String = "${bytes / (1024L * 1024L)} MB"
}
