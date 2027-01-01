package app.clipforge.feature.editor

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.util.Locale

/** A file fetched through the link import. */
internal class DownloadedMedia(val file: File, val mimeType: String)

/**
 * Link import. Two routes, tried in order:
 *
 * 1. DIRECT — the link is an HTTPS URL whose response is a media file: it is streamed from its own
 *    host and nothing leaves the device except the request to that host.
 * 2. EXTERNAL SERVICE — a web page link (a video page, or an HTTPS link whose answer turned out
 *    not to be a media file, or a page that could not be fetched): the link is sent to
 *    [ResolverService], which resolves the media URL. The media panel tells the user this before
 *    they tap Download. Two things never take this route: a link the device refused for safety
 *    (a private-network address, a redirect outside the policy), and a link that names a media
 *    FILE and failed (its address is often signed and private) — both fail as they stand.
 *
 * Every hop of every route is HTTPS-only and inside its [RedirectPolicy] ([SafeHttp]); the bytes
 * actually read are capped per media family ([DownloadPolicy]); the content is identified from its
 * first bytes ([MediaSniffer]), so an error page is never imported as a video; the file lands under
 * a `.part` name and is moved into place only once complete, so an interrupted download never
 * leaves a playable-looking partial file.
 */
internal object MediaDownloader {
    private val LINK = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
    private val TRAILING_PUNCTUATION = ".,;:!?]}'\">".toCharArray().toSet()
    private val MEDIA_FAMILIES = setOf("audio", "video", "image")

    /** A path ending in a media file extension (a query string may follow): a file, not a page. */
    private val MEDIA_FILE = Regex(
        "\\.(mp4|m4v|mov|webm|mkv|3gp|avi|mp3|m4a|aac|wav|ogg|flac|opus|jpg|jpeg|png|gif|webp|bmp)(\\?|#|$)",
        RegexOption.IGNORE_CASE,
    )

    /** True when [link] names a media file rather than a page; such a link is never forwarded. */
    internal fun looksLikeMediaFile(link: String): Boolean = MEDIA_FILE.containsMatchIn(link)

    /** The first http(s) link inside [input]; share sheets often add text around it. */
    fun extractLink(input: String): String? =
        LINK.find(input)?.value?.let(::withoutTrailingPunctuation)

    /**
     * Punctuation that closes the sentence around a link is not part of it; a parenthesis opened
     * inside the link is.
     */
    internal fun withoutTrailingPunctuation(link: String): String {
        var end = link.length
        while (end > 0 && link[end - 1] in TRAILING_PUNCTUATION) end--
        val opens = link.substring(0, end).count { it == '(' }
        while (
            end > 0 && link[end - 1] == ')' && link.substring(0, end).count { it == ')' } > opens
        ) end--
        return link.substring(0, end)
    }

    /** Downloads [link] into [dir]. Blocking I/O: call it off the main thread. */
    suspend fun download(link: String, dir: File): DownloadedMedia {
        dir.mkdirs()
        DownloadWriter.purgeStalePartials(dir)
        // A direct media link needs no third party. A plain-http link skips this step: the
        // cleartext request would expose the link on the network, so it goes to the service.
        // A video page is a page: the service resolves it, the direct route never applies.
        val direct =
            if (SafeHttp.isHttps(link) && !YouTubeResolver.isYouTubeLink(link)) openDirectMedia(link) else null
        if (direct != null) {
            try {
                return DownloadWriter.write(direct, dir)
            } catch (e: MediaDownloadException) {
                // The header promised media but the bytes are not: a page with a wrong
                // Content-Type still belongs to the service route, like any other page.
                if (!isContentFailure(e)) throw e
            } finally {
                direct.disconnect()
            }
        }
        val connection = openThroughService(link)
        try {
            return DownloadWriter.write(connection, dir)
        } finally {
            connection.disconnect()
        }
    }

    private fun isContentFailure(e: MediaDownloadException): Boolean =
        e.kind == MediaDownloadException.Kind.NOT_MEDIA ||
            e.kind == MediaDownloadException.Kind.EMPTY_FILE

    /**
     * The connection for [link] when it answers with a media file; null for anything else. A
     * network failure or an error status of a PAGE on this route is not fatal: the service may
     * still be able to resolve it, so it is only reported when that route fails too. Final, never
     * forwarded: a refusal (the device, a private network, a redirect outside the policy) and a
     * failure of a link that names a media file.
     */
    private fun openDirectMedia(link: String): HttpURLConnection? =
        try {
            val connection = SafeHttp.openFollowingRedirects(link, RedirectPolicy.PUBLIC_HTTPS)
            if (isMediaContentType(connection.contentType)) {
                connection
            } else {
                connection.disconnect()
                null
            }
        } catch (e: MediaDownloadException) {
            val refusal =
                e.kind == MediaDownloadException.Kind.UNSAFE_REDIRECT ||
                    e.kind == MediaDownloadException.Kind.UNSAFE_ADDRESS
            if (refusal || looksLikeMediaFile(link)) throw e
            null
        } catch (e: IOException) {
            if (looksLikeMediaFile(link)) throw e
            null
        }

    /** Resolves a page link through the external service and opens the resolved media. */
    private fun openThroughService(link: String): HttpURLConnection {
        val source =
            if (YouTubeResolver.isYouTubeLink(link)) {
                YouTubeResolver.mediaUrlFor(link)
            } else {
                ResolverService.request(ResolverService.RESOLVE_PATH, link)
            }
        return SafeHttp.openFollowingRedirects(source, RedirectPolicy.PUBLIC_HTTPS)
    }

    /**
     * The family of the download (its size cap and its import path) follows the bytes when they are
     * known; the header stays only when it names the same family, or when the format has no
     * signature the sniffer knows.
     */
    internal fun chooseMime(header: String, sniffed: String?): String {
        if (sniffed == null) return header
        val headerFamily = header.substringBefore('/')
        if (headerFamily !in MEDIA_FAMILIES) return sniffed
        // An ISO-base file without an audio brand sniffs as a generic video/mp4; a server that
        // calls that same container audio/mp4 knows more than the brand does.
        val sameContainer = header.substringAfter('/') == sniffed.substringAfter('/')
        return if (headerFamily == sniffed.substringBefore('/') || (headerFamily == "audio" && sameContainer)) header
        else sniffed
    }

    private fun isMediaContentType(contentType: String?): Boolean {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return false
        return mime.startsWith("video/") || mime.startsWith("audio/") || mime.startsWith("image/")
    }
}
