package app.clipforge.feature.editor

import java.io.IOException

/**
 * The owner's resolver backend and the transport limits shared by every link-import request. One
 * place for the base URL, the endpoints, the timeouts and the body caps, so no request is built
 * elsewhere and a limit cannot drift between call sites.
 */
internal object ResolverService {
    const val BASE_URL = "https://yy-two-ruddy.vercel.app"
    const val RESOLVE_PATH = "/api/v1/download"
    const val YOUTUBE_FORMATS_PATH = "/api/v1/youtube/formats"
    const val USER_AGENT = "ClipForge/3.2 (Android)"

    const val CONNECT_TIMEOUT_MS = 20_000
    const val READ_TIMEOUT_MS = 60_000
    const val MAX_REDIRECTS = 5

    /** A formats list is small JSON; an answer above this is not a formats list. */
    const val MAX_FORMATS_BODY_BYTES = 1L * 1024 * 1024

    /** Only the start of an error body is read, for the server's own reason. */
    const val MAX_ERROR_BODY_BYTES = 8L * 1024

    /** `BASE_URL + path + ?url=<encoded link>`: the one way a resolver request is built. */
    fun request(path: String, link: String): String = "$BASE_URL$path?url=${SafeHttp.encode(link)}"
}

/**
 * Why a link import failed. [message] is one short line that is safe to show to the user: it never
 * contains the link, a media URL or a JSON parser dump.
 *
 * [Kind.UNSAFE_REDIRECT] and [Kind.UNSAFE_ADDRESS] are refusals: the link is never handed to the
 * resolver service afterwards ([MediaDownloader]).
 */
internal class MediaDownloadException(
    val kind: Kind,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause) {
    enum class Kind {
        NOT_HTTPS,
        UNSAFE_REDIRECT,
        UNSAFE_ADDRESS,
        REDIRECT_LOOP,
        TOO_MANY_REDIRECTS,
        UNREACHABLE,
        SERVICE_UNAVAILABLE,
        SERVICE_REJECTED,
        BAD_RESPONSE,
        NOT_MEDIA,
        EMPTY_FILE,
        TOO_LARGE,
        NO_SPACE,
    }
}
