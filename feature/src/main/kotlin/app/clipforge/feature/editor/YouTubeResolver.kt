package app.clipforge.feature.editor

import java.net.MalformedURLException
import java.net.URL
import org.json.JSONException

/**
 * The YouTube route of the link import: a page link is resolved through the resolver's formats
 * list, and the preferred muxed MP4 becomes the media URL.
 */
internal object YouTubeResolver {
    private val YOUTUBE_HOSTS = setOf("youtu.be", "youtube.com")

    fun isYouTubeLink(link: String): Boolean {
        val host = SafeHttp.hostOf(link)
        return host in YOUTUBE_HOSTS || host.endsWith(".youtube.com")
    }

    /**
     * The media URL of the preferred muxed MP4 (with sound) of [link]. The URL comes from a remote
     * response, so it is followed only when it is a public HTTPS address: a tampered or
     * misconfigured answer can neither downgrade to HTTP nor point the import at the device or a
     * private network.
     */
    fun mediaUrlFor(link: String): String {
        val connection =
            SafeHttp.openFollowingRedirects(
                ResolverService.request(ResolverService.YOUTUBE_FORMATS_PATH, link),
                RedirectPolicy.SAME_ORIGIN,
            )
        val body =
            try {
                ResponseBodies.readLimited(connection.inputStream, ResolverService.MAX_FORMATS_BODY_BYTES)
            } finally {
                connection.disconnect()
            }
        val url = parseMediaUrl(body)
        val target = toUrl(url)
        if (!RedirectPolicy.PUBLIC_HTTPS.allows(SafeHttp.base(), target)) refusedMediaAddress()
        return target.toString()
    }

    private fun parseMediaUrl(body: String): String =
        try {
            ResolverResponse.bestMp4Url(body)
        } catch (e: JSONException) {
            throw MediaDownloadException(
                MediaDownloadException.Kind.BAD_RESPONSE,
                "The download service sent an unexpected answer.",
                e,
            )
        } catch (e: IllegalArgumentException) {
            throw MediaDownloadException(
                MediaDownloadException.Kind.NOT_MEDIA,
                "No downloadable MP4 format is available for this link.",
                e,
            )
        }

    private fun toUrl(url: String): URL =
        try {
            URL(SafeHttp.base(), url)
        } catch (e: MalformedURLException) {
            throw MediaDownloadException(
                MediaDownloadException.Kind.BAD_RESPONSE,
                "The download service sent an invalid media address.",
                e,
            )
        }

    private fun refusedMediaAddress(): Nothing =
        throw MediaDownloadException(
            MediaDownloadException.Kind.UNSAFE_REDIRECT,
            "Refused a non-HTTPS or non-public media URL from the download service.",
        )
}
