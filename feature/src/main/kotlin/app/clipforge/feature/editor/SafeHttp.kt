package app.clipforge.feature.editor

import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.MalformedURLException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Locale
import org.json.JSONObject

/** Where a request may be redirected to. */
internal enum class RedirectPolicy {
    /** The resolver's JSON endpoints answer themselves; a hop to another origin is not expected. */
    SAME_ORIGIN,

    /** Media may move to a CDN: any public HTTPS origin is accepted. */
    PUBLIC_HTTPS;

    fun allows(from: URL, to: URL): Boolean {
        if (!to.protocol.equals("https", ignoreCase = true)) return false
        val host = PublicHosts.normalize(to.host)
        if (host.isEmpty() || PublicHosts.isPrivateOrLocal(host)) return false
        if (this == SAME_ORIGIN) {
            return host == PublicHosts.normalize(from.host) &&
                effectivePort(to) == effectivePort(from)
        }
        return true
    }

    private fun effectivePort(url: URL): Int = if (url.port == -1) url.defaultPort else url.port
}

/**
 * Hosts that name the device itself or a private network: never a legitimate request target.
 * Two checks work together: [isPrivateOrLocal] reads the spelling of a host (a literal address or
 * a local name), [isPublicUnicast] reads an address the system resolver returned for a name.
 */
internal object PublicHosts {
    fun normalize(host: String): String = host.lowercase(Locale.ROOT).trimEnd('.')

    /**
     * True for `localhost`, every IPv6 literal, and IPv4 literals in any notation that are not a
     * public unicast address. A numeric host that is not a plain dotted quad (such as `127.1`,
     * `2130706433` or `0177.0.0.1`) counts as private: the network stack may still read it as an
     * address.
     */
    fun isPrivateOrLocal(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".localhost") || host == "localdomain") return true
        if (':' in host || host.startsWith("[") || host.startsWith("0x")) return true
        if (host.isNotEmpty() && host.all { it.isDigit() || it == '.' }) {
            val address = ipv4(host) ?: return true
            return !isPublicIpv4(address, 0)
        }
        return false
    }

    /**
     * The bytes of a plain dotted-quad IPv4 literal (four decimals 0..255, no leading zero), or
     * null for anything else.
     */
    fun ipv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for ((i, part) in parts.withIndex()) {
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
            // A leading zero is refused: some stacks still read `0177` as an octal number.
            if (part.length > 1 && part[0] == '0') return null
            val value = part.toInt()
            if (value > 255) return null
            out[i] = value.toByte()
        }
        return out
    }

    /** True for an address that is neither this device nor a private, link-local or reserved network. */
    fun isPublicUnicast(address: InetAddress): Boolean {
        if (address is Inet6Address) return isPublicIpv6(address.address)
        val bytes = address.address
        return bytes.size == 4 && isPublicIpv4(bytes, 0)
    }

    /**
     * This-network, private, loopback, CGNAT, link-local, IETF-assignment, benchmark, TEST-NET
     * and multicast/reserved blocks are not public.
     */
    private fun isPublicIpv4(b: ByteArray, off: Int): Boolean {
        val first = b[off].toInt() and 0xFF
        val second = b[off + 1].toInt() and 0xFF
        val third = b[off + 2].toInt() and 0xFF
        val notPublic =
            when (first) {
                0, 10, 127 -> true
                100 -> second in 64..127
                169 -> second == 254
                172 -> second in 16..31
                192 -> second == 168 || (second == 0 && (third == 0 || third == 2))
                198 -> second in 18..19 || (second == 51 && third == 100)
                203 -> second == 0 && third == 113
                else -> first >= 224
            }
        return !notPublic
    }

    /** An IPv6 address that is not loopback, unspecified, multicast, link-local, unique-local or site-local. */
    private fun isPublicIpv6(b: ByteArray): Boolean {
        // An IPv4-mapped (`::ffff:a.b.c.d`) or NAT64 (`64:ff9b::a.b.c.d`) address is judged by the
        // IPv4 address it carries.
        val mapped =
            (0 until 10).all { b[it].toInt() == 0 } &&
                (b[10].toInt() and 0xFF) == 0xFF &&
                (b[11].toInt() and 0xFF) == 0xFF
        val nat64 =
            (b[0].toInt() and 0xFF) == 0x00 && (b[1].toInt() and 0xFF) == 0x64 &&
                (b[2].toInt() and 0xFF) == 0xFF && (b[3].toInt() and 0xFF) == 0x9B &&
                (4 until 12).all { b[it].toInt() == 0 }
        if (mapped || nat64) return isPublicIpv4(b, 12)
        val unspecifiedOrLoopback = b.all { it.toInt() == 0 } || (0 until 15).all { b[it].toInt() == 0 } && b[15].toInt() == 1
        val multicast = (b[0].toInt() and 0xFF) == 0xFF
        val linkLocal = (b[0].toInt() and 0xFF) == 0xFE && (b[1].toInt() and 0xC0) == 0x80
        val uniqueLocal = (b[0].toInt() and 0xFE) == 0xFC
        val siteLocal = (b[0].toInt() and 0xFF) == 0xFE && (b[1].toInt() and 0xC0) == 0xC0
        return !(unspecifiedOrLoopback || multicast || linkLocal || uniqueLocal || siteLocal)
    }
}

/** Resolves a host name to its addresses; the default asks the system resolver. */
internal fun interface HostResolver {
    fun resolve(host: String): List<InetAddress>

    companion object {
        val SYSTEM = HostResolver { host -> InetAddress.getAllByName(host).toList() }
    }
}

/**
 * HTTPS-only HTTP transport. The first address and every later hop pass the same [RedirectPolicy],
 * every host is resolved and checked before anything connects, redirects are followed by hand so
 * that every hop stays HTTPS, at most [ResolverService.MAX_REDIRECTS] hops are followed, a hop back
 * to an already-visited address fails at once, and every failure leaves as a
 * [MediaDownloadException] with a message that is safe to show.
 */
internal object SafeHttp {
    fun isHttps(link: String): Boolean = runCatching {
        URL(link).protocol.equals("https", ignoreCase = true)
    }
        .getOrDefault(false)

    fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** The lower-case host of [link], or an empty string when [link] has no usable host. */
    fun hostOf(link: String): String = runCatching {
        URL(link).host.lowercase(Locale.ROOT)
    }
        .getOrDefault("")

    /** The resolver's base as a URL, for resolving a relative media address against it. */
    fun base(): URL = URL(ResolverService.BASE_URL)

    /**
     * Opens [start] and follows its redirects under [redirects]; the caller disconnects the result.
     * [resolver] exists so tests can answer names without the network.
     */
    fun openFollowingRedirects(
        start: String,
        redirects: RedirectPolicy,
        resolver: HostResolver = HostResolver.SYSTEM,
    ): HttpURLConnection {
        var current = DownloadFailures.requireHttps(start)
        val visited = HashSet<String>()
        visit(URL(current), visited, resolver)
        repeat(ResolverService.MAX_REDIRECTS) {
            val connection = connect(current)
            val status =
                try {
                    connection.responseCode
                } catch (e: IOException) {
                    connection.disconnect()
                    DownloadFailures.unreachable(e)
                }
            if (status in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank())
                    DownloadFailures.badResponse("The server redirected without a target.")
                current = nextHop(URL(current), location, redirects, visited, resolver)
            } else {
                if (status !in 200..299) failWithServerReason(connection, status)
                return connection
            }
        }
        throw MediaDownloadException(
            MediaDownloadException.Kind.TOO_MANY_REDIRECTS,
            "Too many redirects.",
        )
    }

    /**
     * Validates one redirect hop and returns its absolute address; refuses anything outside
     * [redirects] or already visited.
     */
    private fun nextHop(
        from: URL,
        location: String,
        redirects: RedirectPolicy,
        visited: MutableSet<String>,
        resolver: HostResolver,
    ): String {
        val target =
            try {
                URL(from, location)
            } catch (e: MalformedURLException) {
                DownloadFailures.unsafeRedirect("The server redirected to an invalid address.", e)
            }
        // A downgrade to plain HTTP is refused before anything is sent to the new address.
        if (!isHttps(target.toString()))
            DownloadFailures.unsafeRedirect("A redirect to an insecure address was refused.")
        if (!redirects.allows(from, target))
            DownloadFailures.unsafeRedirect("A redirect left the allowed servers.")
        visit(target, visited, resolver)
        return target.toString()
    }

    /**
     * Runs the address checks every requested URL passes before a connection opens: the host rule
     * on the spelling, the same rule on every resolved address, and the visited set (keyed so that
     * two spellings of one address are the same hop).
     */
    private fun visit(target: URL, visited: MutableSet<String>, resolver: HostResolver) {
        val host = PublicHosts.normalize(target.host)
        if (host.isEmpty() || PublicHosts.isPrivateOrLocal(host)) DownloadFailures.unsafeAddress()
        if (PublicHosts.ipv4(host) != null) {
            if (!visited.add(visitedKey(target))) DownloadFailures.redirectLoop()
            return
        }
        // A name is only as public as every address it resolves to: a DNS name that points at the
        // device or a private network is refused like a literal one.
        val addresses =
            try {
                resolver.resolve(host)
            } catch (e: UnknownHostException) {
                DownloadFailures.unreachable(e)
            }
        if (addresses.isEmpty()) DownloadFailures.unreachable(UnknownHostException(host))
        if (addresses.any { !PublicHosts.isPublicUnicast(it) }) DownloadFailures.unsafeAddress()
        if (!visited.add(visitedKey(target))) DownloadFailures.redirectLoop()
    }

    /** The visited-set key of [target]: protocol, normalized host, effective port, path and query. */
    internal fun visitedKey(target: URL): String {
        val port = if (target.port == -1) target.defaultPort else target.port
        return "${target.protocol.lowercase(Locale.ROOT)}://${PublicHosts.normalize(target.host)}:$port${target.file}"
    }

    private fun connect(link: String): HttpURLConnection {
        val connection = URL(link).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = ResolverService.CONNECT_TIMEOUT_MS
        connection.readTimeout = ResolverService.READ_TIMEOUT_MS
        connection.setRequestProperty("User-Agent", ResolverService.USER_AGENT)
        return connection
    }

    /** Fails with the server's own short reason when it sent one, else with the status. */
    private fun failWithServerReason(connection: HttpURLConnection, status: Int): Nothing {
        val body =
            try {
                connection.errorStream
                    ?.use { ResponseBodies.readCapped(it, ResolverService.MAX_ERROR_BODY_BYTES) }
                    .orEmpty()
            } catch (_: IOException) {
                ""
            } finally {
                connection.disconnect()
            }
        if (status >= 500) DownloadFailures.serviceUnavailable(status)
        throw MediaDownloadException(
            MediaDownloadException.Kind.SERVICE_REJECTED,
            ResponseBodies.serverReason(body) ?: "The server rejected the request (HTTP $status).",
        )
    }
}

/** Reading of the resolver's JSON answers; every field is optional until it is proven present. */
internal object ResolverResponse {
    /** Codec names that mark a format as carrying sound; a video-only MP4 lists none of them. */
    private val AUDIO_CODECS = listOf("mp4a", "opus", "vorbis", "mp3", "ac-3", "ec-3", "dts", "flac")

    private val CODECS = Regex("codecs=\"?([^\"]+)\"?", RegexOption.IGNORE_CASE)

    /**
     * The media URL of the preferred muxed MP4 of a formats answer: id `22`, else `18`, else the
     * tallest entry that lists an audio codec, else the tallest. Raises [JSONException] for a
     * malformed answer and [IllegalArgumentException] for one without a usable MP4 format.
     */
    fun bestMp4Url(body: String): String {
        val formats =
            JSONObject(body).optJSONArray("formats")
                ?: throw IllegalArgumentException("The formats answer has no formats list.")
        val mp4 =
            (0 until formats.length())
                .mapNotNull { formats.optJSONObject(it) }
                .filter { it.optString("mimeType").startsWith("video/mp4") }
        val best =
            mp4.firstOrNull { formatId(it) == "22" }
                ?: mp4.firstOrNull { formatId(it) == "18" }
                // Without a known muxed id the tallest entry would win even when it is a silent
                // video-only stream, so an entry that names an audio codec goes first.
                ?: mp4.filter(::hasAudioCodec).maxByOrNull { it.optInt("height") }
                ?: mp4.maxByOrNull { it.optInt("height") }
                ?: throw IllegalArgumentException("No MP4 format is available.")
        return best.getString("download_url")
    }

    /** The YouTube format number of an entry: `22` or `youtube:22` both read as `22`. */
    private fun formatId(format: JSONObject): String = format.optString("id").substringAfterLast(':')

    private fun hasAudioCodec(format: JSONObject): Boolean {
        val codecs = CODECS.find(format.optString("mimeType"))?.groupValues?.get(1) ?: return false
        return codecs.split(',').any { codec -> AUDIO_CODECS.any { codec.trim().startsWith(it, ignoreCase = true) } }
    }
}
