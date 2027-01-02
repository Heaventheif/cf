package app.clipforge.feature.editor

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Reading of the resolver's JSON answers (Robolectric supplies the real `org.json`). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResolverResponseTest {

    private fun formats(vararg entries: String) = """{"formats":[${entries.joinToString(",")}]}"""

    private fun format(
        id: String,
        height: Int,
        mime: String = "video/mp4; codecs=\"avc1.64001f, mp4a.40.2\"",
    ) =
        // The codecs list carries quotes; they are escaped so the answer stays valid JSON.
        """{"id":"$id","mimeType":"${mime.replace("\"", "\\\"")}","height":$height,"download_url":"https://media.example/$id.mp4"}"""

    @Test
    fun `the 720p muxed mp4 is preferred, then 360p, then the tallest`() {
        assertEquals(
            "https://media.example/18.mp4",
            ResolverResponse.bestMp4Url(
                formats(format("18", 360), format("137", 1080), format("136", 720))
            ),
        )
        assertEquals(
            "https://media.example/22.mp4",
            ResolverResponse.bestMp4Url(formats(format("18", 360), format("22", 720))),
        )
        assertEquals(
            "https://media.example/137.mp4",
            ResolverResponse.bestMp4Url(
                formats(format("137", 1080), format("18x", 360), format("140", 0, "audio/mp4"))
            ),
        )
    }

    @Test
    fun `the tallest entry with an audio codec wins over a taller video-only one`() {
        val silent = format("137", 1080, "video/mp4; codecs=\"avc1.640028\"")
        val muxed = format("18x", 360, "video/mp4; codecs=\"avc1.4d401f, mp4a.40.2\"")
        assertEquals("https://media.example/18x.mp4", ResolverResponse.bestMp4Url(formats(silent, muxed)))
        val taller = format("59", 480, "video/mp4; codecs=\"avc1.4d401f, mp4a.40.2\"")
        assertEquals("https://media.example/59.mp4", ResolverResponse.bestMp4Url(formats(silent, muxed, taller)))
    }

    @Test
    fun `without any audio codec the tallest entry is kept`() {
        val low = format("134", 360, "video/mp4; codecs=\"avc1.4d401f\"")
        val high = format("137", 1080, "video/mp4; codecs=\"avc1.640028\"")
        assertEquals("https://media.example/137.mp4", ResolverResponse.bestMp4Url(formats(low, high)))
    }

    @Test
    fun `entries that are not objects are skipped and an mp4 entry without a media url is malformed`() {
        val skipped =
            """{"formats":["junk",{"mimeType":"video/webm","download_url":"https://m.example/a"},${format("18", 360)}]}"""
        assertEquals("https://media.example/18.mp4", ResolverResponse.bestMp4Url(skipped))
        try {
            ResolverResponse.bestMp4Url(
                """{"formats":[{"id":"18","mimeType":"video/mp4","height":360}]}"""
            )
            fail("expected JSONException for a format without download_url")
        } catch (e: JSONException) {
            // expected: the only mp4 entry has no download_url
        }
    }

    @Test
    fun `an answer without a usable mp4 is reported as no media`() {
        for (body in
            listOf(
                formats(format("140", 0, "audio/mp4")),
                """{"formats":[]}""",
                """{"other":1}""",
                "{}",
                """{"formats":"x"}""",
            )) {
            try {
                ResolverResponse.bestMp4Url(body)
                fail("expected IllegalArgumentException for $body")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun `a malformed answer is a json error, never a crash of another kind`() {
        for (body in listOf("", "not json", "<html>", "[]")) {
            try {
                ResolverResponse.bestMp4Url(body)
                fail("expected JSONException for '$body'")
            } catch (e: JSONException) {
                // expected
            }
        }
    }

    @Test
    fun `the resolver request is built in one place with the link encoded`() {
        assertEquals(
            "https://yy-two-ruddy.vercel.app/api/v1/download?url=https%3A%2F%2Fx.example%2Fa%3Fb%3D1%26c%3D2",
            ResolverService.request(ResolverService.RESOLVE_PATH, "https://x.example/a?b=1&c=2"),
        )
        assertEquals(
            "https://yy-two-ruddy.vercel.app/api/v1/youtube/formats?url=https%3A%2F%2Fyoutu.be%2Fabc",
            ResolverService.request(ResolverService.YOUTUBE_FORMATS_PATH, "https://youtu.be/abc"),
        )
        assertTrue(SafeHttp.isHttps("HTTPS://x.example/a"))
        assertTrue(!SafeHttp.isHttps("http://x.example/a"))
        assertTrue(!SafeHttp.isHttps("x"))
    }

    @Test
    fun `the server's reason is read from the shapes the resolver uses`() {
        assertEquals(
            "Unsupported link",
            ResponseBodies.serverReason("""{"error":{"message":"Unsupported link"}}"""),
        )
        assertEquals("Rate limited", ResponseBodies.serverReason("""{"error":"Rate limited"}"""))
        assertEquals("Busy", ResponseBodies.serverReason("""{"message":"Busy"}"""))
        assertEquals(
            "Nested reason",
            ResponseBodies.serverReason(
                """{"error":{"message":"Nested reason"},"message":"other"}"""
            ),
        )
    }

    @Test
    fun `a server reason becomes one short printable line`() {
        assertEquals(
            "line one line two <?php echo 1;",
            ResponseBodies.serverReason(
                """{"error":{"message":"line one\n\t line two   <?php echo 1;"}}"""
            ),
        )
        assertEquals(
            200,
            ResponseBodies.serverReason("""{"error":{"message":"${"x".repeat(500)}"}}""")!!.length,
        )
        assertNull(ResponseBodies.serverReason("<html><body>502</body></html>"))
        assertNull(ResponseBodies.serverReason("""{"error":{"message":"   "}}"""))
        assertNull(ResponseBodies.serverReason("""{"error":42}"""))
    }

    @Test
    fun `a bounded read stops exactly at its limit or fails just above it`() {
        val body = ByteArray(100_000) { ('a' + it % 26).toByte() }
        assertEquals(
            4096,
            ResponseBodies.readCapped(body.inputStream(), 4096).toByteArray(Charsets.UTF_8).size,
        )
        assertEquals(
            100_000,
            ResponseBodies.readLimited(body.inputStream(), 100_000)
                .toByteArray(Charsets.UTF_8)
                .size,
        )
        try {
            ResponseBodies.readLimited(body.inputStream(), 99_999)
            fail("expected BAD_RESPONSE")
        } catch (e: MediaDownloadException) {
            assertEquals(MediaDownloadException.Kind.BAD_RESPONSE, e.kind)
        }
    }
}
