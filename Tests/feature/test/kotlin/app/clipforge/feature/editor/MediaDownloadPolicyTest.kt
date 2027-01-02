package app.clipforge.feature.editor

import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure rules of the link import (no network): where redirects may go, what the first bytes of a
 * download say about it, and how the MIME type, the file name and the link itself are chosen.
 */
class MediaDownloadPolicyTest {

    private fun url(link: String) = URL(link)

    // Redirect destinations

    @Test
    fun `same-origin policy keeps the resolver on its own host`() {
        val from = url("https://resolver.example/api/v1/youtube/formats?url=x")
        assertTrue(RedirectPolicy.SAME_ORIGIN.allows(from, url("https://resolver.example/other")))
        assertTrue(
            RedirectPolicy.SAME_ORIGIN.allows(from, url("https://RESOLVER.example:443/other"))
        )
        assertFalse(RedirectPolicy.SAME_ORIGIN.allows(from, url("https://cdn.example/file")))
        assertFalse(
            RedirectPolicy.SAME_ORIGIN.allows(from, url("https://resolver.example:8443/other"))
        )
    }

    @Test
    fun `every policy refuses a plain-http redirect`() {
        val from = url("https://resolver.example/api")
        assertFalse(RedirectPolicy.SAME_ORIGIN.allows(from, url("http://resolver.example/file")))
        assertFalse(RedirectPolicy.PUBLIC_HTTPS.allows(from, url("http://cdn.example/file")))
    }

    @Test
    fun `media policy accepts any public https origin`() {
        val from = url("https://resolver.example/api/v1/download?url=x")
        assertTrue(
            RedirectPolicy.PUBLIC_HTTPS.allows(
                from,
                url("https://rr3---sn-xyz.googlevideo.com/videoplayback?id=1"),
            )
        )
        assertTrue(RedirectPolicy.PUBLIC_HTTPS.allows(from, url("https://8.8.8.8/clip.mp4")))
    }

    @Test
    fun `no redirect reaches the device or a private network`() {
        val from = url("https://resolver.example/api")
        val refused =
            listOf(
                "https://localhost/admin",
                "https://LOCALHOST./x",
                "https://api.localhost/x",
                "https://127.0.0.1/x",
                "https://127.1/x",
                "https://2130706433/x",
                "https://0x7f000001/x",
                "https://[::1]/x",
                "https://10.0.0.5/x",
                "https://172.16.3.4/x",
                "https://192.168.1.1/x",
                "https://169.254.169.254/latest/meta-data",
                "https://100.64.0.1/x",
                "https://198.18.0.1/x",
                "https://0177.0.0.1/x",
                "https://192.0.0.1/x",
                "https://198.51.100.7/x",
                "https://203.0.113.9/x",
                "https://240.0.0.1/x",
                "https://0.0.0.0/x",
                "https://224.0.0.1/x",
                "https:///x",
            )
        for (link in refused) {
            assertFalse("should refuse $link", RedirectPolicy.PUBLIC_HTTPS.allows(from, url(link)))
            assertFalse("should refuse $link", RedirectPolicy.SAME_ORIGIN.allows(from, url(link)))
        }
    }

    @Test
    fun `private-host rule leaves public names alone`() {
        for (host in
            listOf(
                "cdn.example",
                "example.com",
                "8.8.8.8",
                "1.1.1.1",
                "172.32.0.1",
                "192.169.0.1",
            )) {
            assertFalse(host, PublicHosts.isPrivateOrLocal(host))
        }
    }

    // Content sniffing

    private fun look(vararg bytes: Int, length: Int = bytes.size) =
        MediaSniffer.look(ByteArray(bytes.size) { bytes[it].toByte() }, length)

    private fun look(text: String) = MediaSniffer.look(text.toByteArray(Charsets.UTF_8))

    @Test
    fun `known media signatures are identified from their first bytes`() {
        val cases =
            listOf(
                Triple("mp4", listOf(0, 0, 0, 0x18) + "ftypisom".map { it.code }, "video/mp4"),
                Triple("m4a", listOf(0, 0, 0, 0x1C) + "ftypM4A ".map { it.code }, "audio/mp4"),
                Triple("3gp", listOf(0, 0, 0, 0x14) + "ftyp3gp6".map { it.code }, "video/3gpp"),
                Triple(
                    "webm",
                    listOf(0x1A, 0x45, 0xDF, 0xA3, 0x01, 0x00, 0x00, 0x00),
                    "video/x-matroska",
                ),
                Triple("png", listOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A), "image/png"),
                Triple("jpeg", listOf(0xFF, 0xD8, 0xFF, 0xE0), "image/jpeg"),
                Triple(
                    "webp",
                    "RIFF".map { it.code } + listOf(0, 0, 0, 0) + "WEBP".map { it.code },
                    "image/webp",
                ),
                Triple(
                    "wav",
                    "RIFF".map { it.code } + listOf(0x24, 0, 0, 0) + "WAVE".map { it.code },
                    "audio/wav",
                ),
                Triple(
                    "avi",
                    "RIFF".map { it.code } + listOf(0, 0, 0, 0) + "AVI ".map { it.code },
                    "video/x-msvideo",
                ),
                Triple(
                    "mp3",
                    "ID3".map { it.code } + listOf(0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
                    "audio/mpeg",
                ),
                Triple("aac", listOf(0xFF, 0xF1, 0x50, 0x80, 0x00, 0x1F, 0xFC), "audio/aac"),
                Triple("ogg", "OggS".map { it.code } + List(8) { 0 }, "audio/ogg"),
                Triple("flac", "fLaC".map { it.code } + List(8) { 0 }, "audio/flac"),
            )
        for ((name, bytes, mime) in cases) {
            val result = MediaSniffer.look(ByteArray(bytes.size) { bytes[it].toByte() })
            assertEquals(name, mime, result.mime)
            assertFalse(name, result.isText)
        }
    }

    @Test
    fun `an error page is text whatever its length or padding`() {
        for (body in
            listOf(
                "<!DOCTYPE html><html><body>404 Not Found</body></html>",
                "  \n <html><head><title>Error</title></head></html>",
                "{\"error\":{\"message\":\"Unsupported link\"}}",
                "[]",
                "#!/usr/bin/env python",
                "\uFEFF<html>",
                "Not found",
            )) {
            val result = look(body)
            assertTrue("should be text: $body", result.isText)
            assertNull(body, result.mime)
        }
    }

    @Test
    fun `a short binary head without a known signature is neither text nor identified`() {
        val result = look(0x00, 0x00, 0x01, 0x67)
        assertNull(result.mime)
        assertFalse(result.isText)
        assertFalse(look(0x00, 0x00, 0x00, 0x01, 0x09, 0x10).isText)
    }

    @Test
    fun `an empty body is neither text nor identified`() {
        val result = MediaSniffer.look(ByteArray(MediaSniffer.HEAD_BYTES), 0)
        assertNull(result.mime)
        assertFalse(result.isText)
    }

    // MIME choice

    @Test
    fun `the bytes decide the family when the header disagrees`() {
        assertEquals("image/jpeg", MediaDownloader.chooseMime("video/mp4", "image/jpeg"))
        assertEquals(
            "video/mp4",
            MediaDownloader.chooseMime("application/octet-stream", "video/mp4"),
        )
        assertEquals("audio/mp4", MediaDownloader.chooseMime("", "audio/mp4"))
    }

    @Test
    fun `the header stays when it names the same family or the format has no signature`() {
        assertEquals("video/mp4", MediaDownloader.chooseMime("video/mp4", "video/mp4"))
        assertEquals("video/3gpp", MediaDownloader.chooseMime("video/3gpp", "video/mp4"))
        assertEquals("audio/mp4", MediaDownloader.chooseMime("audio/mp4", "video/mp4"))
        assertEquals("video/x-msvideo", MediaDownloader.chooseMime("video/x-msvideo", null))
        assertEquals("", MediaDownloader.chooseMime("", null))
    }

    // Link extraction

    @Test
    fun `punctuation around a link is not part of it`() {
        assertEquals(
            "https://x.example/a.mp4",
            MediaDownloader.extractLink("watch this: https://x.example/a.mp4."),
        )
        assertEquals(
            "https://x.example/a.mp4",
            MediaDownloader.extractLink("(https://x.example/a.mp4)"),
        )
        assertEquals(
            "https://x.example/a_(b)",
            MediaDownloader.extractLink("see https://x.example/a_(b)"),
        )
        assertEquals(
            "https://x.example/a?q=1,2",
            MediaDownloader.extractLink("\"https://x.example/a?q=1,2\""),
        )
        assertEquals("HTTPS://x.example/a", MediaDownloader.extractLink("HTTPS://x.example/a"))
        assertNull(MediaDownloader.extractLink("no link here"))
    }

    // Page or media file: a media-file link is never forwarded to the service

    @Test
    fun `a link naming a media file is told apart from a page`() {
        for (link in
            listOf(
                "https://cdn.example/clip.mp4",
                "https://cdn.example/a/b/PHOTO.JPG",
                "https://cdn.example/videoplayback?id=9&sig=abc.webm#x",
                "https://cdn.example/song.m4a?token=1",
            )) {
            assertTrue(link, MediaDownloader.looksLikeMediaFile(link))
        }
        for (link in listOf("https://cdn.example/", "https://example.com/watch?v=abc", "https://example.com/page.html", "https://example.com/file.mp4x")) {
            assertFalse(link, MediaDownloader.looksLikeMediaFile(link))
        }
    }

    // Size and naming rules

    @Test
    fun `each media family has its own cap and the budget is enforced with a typed reason`() {
        assertEquals(DownloadPolicy.MAX_IMAGE_BYTES, DownloadPolicy.maxBytesFor("image/png"))
        assertEquals(DownloadPolicy.MAX_AUDIO_BYTES, DownloadPolicy.maxBytesFor("audio/mpeg"))
        assertEquals(DownloadPolicy.MAX_VIDEO_BYTES, DownloadPolicy.maxBytesFor("video/mp4"))
        assertEquals(DownloadPolicy.MAX_VIDEO_BYTES, DownloadPolicy.maxBytesFor(""))

        val dir = createTempDir()
        try {
            try {
                DownloadPolicy.checkBudget(
                    DownloadPolicy.MAX_IMAGE_BYTES + 1,
                    DownloadPolicy.MAX_IMAGE_BYTES,
                    dir,
                )
                fail("expected TOO_LARGE")
            } catch (e: MediaDownloadException) {
                assertEquals(MediaDownloadException.Kind.TOO_LARGE, e.kind)
                assertFalse(e.message.orEmpty().contains("https://"))
            }
            DownloadPolicy.checkBudget(1024, DownloadPolicy.MAX_IMAGE_BYTES, dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `file names are safe for the file system whatever the header says`() {
        assertEquals(
            "clip.mp4",
            DownloadPolicy.fileName("attachment; filename=\"clip.mp4\"", "video/mp4"),
        )
        assertEquals(
            "a_b_c.mp4",
            DownloadPolicy.fileName("attachment; filename=\"a/b\\c.mp4\"", "video/mp4"),
        )
        assertEquals(
            "clip.mp4",
            DownloadPolicy.fileName("attachment; filename*=UTF-8''clip.mp4", "video/mp4"),
        )
        assertEquals("media.webm", DownloadPolicy.fileName(null, "video/webm"))
        assertEquals(
            60,
            DownloadPolicy.fileName("attachment; filename=\"${"x".repeat(200)}.mp4\"", "video/mp4")
                .length,
        )
    }
}
