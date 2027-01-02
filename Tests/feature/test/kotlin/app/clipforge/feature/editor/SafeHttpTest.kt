package app.clipforge.feature.editor

import java.io.File
import java.net.InetAddress
import java.net.URL
import java.net.UnknownHostException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The address checks that run before any connection opens (no network): the first link gets the
 * same policy as a redirect, a name is judged by the addresses it resolves to, and the visited set
 * sees through two spellings of one address.
 */
class SafeHttpTest {

    private fun address(text: String): InetAddress = InetAddress.getByName(text)

    private fun resolverOf(vararg addresses: InetAddress): HostResolver = HostResolver { addresses.toList() }

    private fun refuses(link: String, resolver: HostResolver, policy: RedirectPolicy = RedirectPolicy.PUBLIC_HTTPS): MediaDownloadException.Kind {
        try {
            SafeHttp.openFollowingRedirects(link, policy, resolver)
        } catch (e: MediaDownloadException) {
            return e.kind
        }
        throw AssertionError("$link must be refused")
    }

    // The first address

    @Test
    fun `a first link to the device or a private network is refused`() {
        for (link in
            listOf(
                "https://127.0.0.1/secret",
                "https://169.254.169.254/latest/meta-data/",
                "https://10.0.0.5/x",
                "https://192.168.1.1/x",
                "https://[::1]/x",
                "https://localhost/admin",
                "https://0177.0.0.1/x",
                "https://127.1/x",
            )) {
            assertEquals(link, MediaDownloadException.Kind.UNSAFE_ADDRESS, refuses(link, HostResolver { emptyList() }))
        }
    }

    @Test
    fun `a name that resolves to a private address is refused before connecting`() {
        // Were the connection attempted first, media.example would fail as UNREACHABLE instead.
        for (private in listOf("10.1.2.3", "127.0.0.1", "169.254.169.254", "192.168.0.2", "100.64.0.1", "fd00::1", "fe80::1")) {
            assertEquals(
                private,
                MediaDownloadException.Kind.UNSAFE_ADDRESS,
                refuses("https://media.example/clip.mp4", resolverOf(address("8.8.8.8"), address(private))),
            )
        }
    }

    @Test
    fun `a name that resolves to nothing is unreachable`() {
        val kind = refuses("https://media.example/clip.mp4", HostResolver { emptyList() })
        assertEquals(MediaDownloadException.Kind.UNREACHABLE, kind)
        val thrown = refuses(
            "https://media.example/clip.mp4",
            HostResolver { throw UnknownHostException("media.example") },
        )
        assertEquals(MediaDownloadException.Kind.UNREACHABLE, thrown)
    }

    @Test
    fun `a plain-http first link is refused before its host is resolved`() {
        val kind = refuses("http://8.8.8.8/x", HostResolver { error("must not resolve") })
        assertEquals(MediaDownloadException.Kind.NOT_HTTPS, kind)
    }

    // Spelling rules

    @Test
    fun `ipv4 literals with a leading zero or in reserved blocks are not public`() {
        for (host in
            listOf(
                "0177.0.0.1",
                "192.0.0.1",
                "192.0.2.1",
                "198.51.100.7",
                "203.0.113.9",
                "240.0.0.1",
                "255.255.255.255",
                "100.100.100.100",
                "198.19.255.255",
            )) {
            assertTrue("should refuse $host", PublicHosts.isPrivateOrLocal(host))
        }
        for (host in listOf("8.8.8.8", "1.1.1.1", "172.32.0.1", "192.169.0.1", "100.128.0.1", "198.20.0.1")) {
            assertFalse("should accept $host", PublicHosts.isPrivateOrLocal(host))
        }
        assertNull(PublicHosts.ipv4("0177.0.0.1"))
        assertNull(PublicHosts.ipv4("1.2.3"))
        assertNull(PublicHosts.ipv4("1.2.3.256"))
    }

    @Test
    fun `resolved addresses are judged the same way as literals`() {
        for (text in listOf("8.8.8.8", "1.1.1.1", "2001:4860:4860::8888")) {
            assertTrue(text, PublicHosts.isPublicUnicast(address(text)))
        }
        for (text in
            listOf(
                "127.0.0.1",
                "10.0.0.1",
                "172.16.0.1",
                "192.168.1.1",
                "169.254.1.1",
                "0.0.0.0",
                "100.64.0.1",
                "224.0.0.1",
                "240.0.0.1",
                "::1",
                "::",
                "fc00::1",
                "fd12:3456:789a::1",
                "fe80::1",
                "ff02::1",
                "::ffff:10.0.0.1",
            )) {
            assertFalse(text, PublicHosts.isPublicUnicast(address(text)))
        }
        assertTrue(PublicHosts.isPublicUnicast(address("::ffff:8.8.8.8")))
    }

    @Test
    fun `the visited key ignores host case the default port and a trailing dot`() {
        val key = SafeHttp.visitedKey(URL("https://Example.COM.:443/a/b?x=1#frag"))
        assertEquals(SafeHttp.visitedKey(URL("https://example.com/a/b?x=1")), key)
        assertFalse(SafeHttp.visitedKey(URL("https://example.com:8443/a/b?x=1")) == key)
        assertFalse(SafeHttp.visitedKey(URL("https://example.com/a/b?x=2")) == key)
    }

    // The routes of the link import

    @Test
    fun `a link refused for safety is never sent to the resolver service`() = runBlocking {
        val dir: File = createTempDir()
        try {
            try {
                MediaDownloader.download("https://127.0.0.1:9/private", dir)
                fail("expected UNSAFE_ADDRESS")
            } catch (e: MediaDownloadException) {
                assertEquals(MediaDownloadException.Kind.UNSAFE_ADDRESS, e.kind)
            }
            assertEquals(0, dir.listFiles()!!.size)
        } finally {
            dir.deleteRecursively()
        }
    }
}
