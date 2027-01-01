package app.clipforge.feature.editor

import java.io.IOException

/** Builds every [MediaDownloadException] of the link import, so no failure message exists twice. */
internal object DownloadFailures {
    fun requireHttps(link: String): String {
        if (!SafeHttp.isHttps(link)) {
            throw MediaDownloadException(
                MediaDownloadException.Kind.NOT_HTTPS,
                "Only HTTPS links can be imported.",
            )
        }
        return link
    }

    fun unreachable(e: IOException): Nothing =
        throw MediaDownloadException(
            MediaDownloadException.Kind.UNREACHABLE,
            "The server could not be reached.",
            e,
        )

    fun unsafeRedirect(message: String, cause: Throwable? = null): Nothing =
        throw MediaDownloadException(MediaDownloadException.Kind.UNSAFE_REDIRECT, message, cause)

    fun unsafeAddress(): Nothing =
        throw MediaDownloadException(
            MediaDownloadException.Kind.UNSAFE_ADDRESS,
            "The link points at this device or a private network, so it was refused.",
        )

    fun badResponse(message: String): Nothing =
        throw MediaDownloadException(MediaDownloadException.Kind.BAD_RESPONSE, message)

    fun redirectLoop(): Nothing =
        throw MediaDownloadException(
            MediaDownloadException.Kind.REDIRECT_LOOP,
            "The server redirected in a circle.",
        )

    fun serviceUnavailable(status: Int): Nothing =
        throw MediaDownloadException(
            MediaDownloadException.Kind.SERVICE_UNAVAILABLE,
            "The server answered with an error (HTTP $status).",
        )

    fun notMedia(): Nothing =
        throw MediaDownloadException(
            MediaDownloadException.Kind.NOT_MEDIA,
            "The link did not return a media file.",
        )

    fun emptyFile(): Nothing =
        throw MediaDownloadException(
            MediaDownloadException.Kind.EMPTY_FILE,
            "The server sent an empty file.",
        )

    fun tooLarge(cap: Long): Nothing =
        throw MediaDownloadException(
            MediaDownloadException.Kind.TOO_LARGE,
            "File is too large to import (the limit is ${DownloadPolicy.bytesAsMb(cap)}).",
        )
}
