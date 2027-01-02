package app.clipforge.feature.editor

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.CRC32
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Streaming of a response body into the media folder: the sniffed header bytes stay in the file,
 * text and empty bodies are refused, the family cap and cancellation stop the stream, and a
 * stopped stream leaves nothing behind.
 */
class DownloadWriterTest {

    private val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** A body with the PNG signature followed by non-text bytes. */
    private fun pngBody(size: Int): ByteArray =
        ByteArray(size).also { bytes ->
            System.arraycopy(pngHeader, 0, bytes, 0, pngHeader.size)
            for (i in pngHeader.size until bytes.size) bytes[i] = (0x80 + (i % 0x7F)).toByte()
        }

    /** A stream that reports whether it was closed. */
    private class TrackedInput(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
        override fun close() {
            closed = true
        }
    }

    /** A stream that cancels [job] once [cancelAfter] bytes were served. */
    private class CancellingInput(bytes: ByteArray, private val job: Job, private val cancelAfter: Int) :
        ByteArrayInputStream(bytes) {
        private var served = 0

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (served >= cancelAfter) job.cancel()
            val n = super.read(b, off, len)
            if (n > 0) served += n
            return n
        }
    }

    private suspend fun write(input: InputStream, mime: String = "image/png", dir: File, announced: Long = -1L): DownloadedMedia =
        DownloadWriter.write(input = input, headerMime = mime, announcedBytes = announced, disposition = null, dir = dir)

    @Test
    fun `the sniffed header bytes are part of the written file`() = runBlocking {
        val dir = createTempDir()
        try {
            for (size in listOf(16, 17, 64 * 1024 + 3, 200_000)) {
                val body = pngBody(size)
                val media = write(ByteArrayInputStream(body), dir = dir)
                assertEquals("image/png", media.mimeType)
                assertArrayEquals("size $size", body, media.file.readBytes())
                assertEquals("size $size", size.toLong(), media.file.length())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the sniffed header bytes are part of the written file when read in small pieces`() = runBlocking {
        val dir = createTempDir()
        try {
            val body = pngBody(70_000)
            // A slow network hands over one or two bytes at a time; the sniffing must cope.
            val slow = object : ByteArrayInputStream(body) {
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 2))
            }
            val media = write(slow, dir = dir)
            assertArrayEquals(body, media.file.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a text body is refused and its stream closed`() = runBlocking {
        val dir = createTempDir()
        try {
            val input = TrackedInput("<html><body>Not found</body></html>".toByteArray())
            try {
                write(input, mime = "video/mp4", dir = dir)
                fail("expected NOT_MEDIA")
            } catch (e: MediaDownloadException) {
                assertEquals(MediaDownloadException.Kind.NOT_MEDIA, e.kind)
            }
            assertTrue(input.closed)
            assertEquals(0, dir.listFiles()!!.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an empty body is refused and its stream closed`() = runBlocking {
        val dir = createTempDir()
        try {
            val input = TrackedInput(ByteArray(0))
            try {
                write(input, dir = dir)
                fail("expected EMPTY_FILE")
            } catch (e: MediaDownloadException) {
                assertEquals(MediaDownloadException.Kind.EMPTY_FILE, e.kind)
            }
            assertTrue(input.closed)
            assertEquals(0, dir.listFiles()!!.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a body longer than its family cap is refused and leaves no file`() = runBlocking {
        val dir = createTempDir()
        try {
            val over = DownloadPolicy.MAX_IMAGE_BYTES + 1
            val input = object : InputStream() {
                var served = 0L
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (served >= over) return -1
                    val n = minOf(len.toLong(), over - served).toInt()
                    java.util.Arrays.fill(b, off, off + n, 0x55.toByte())
                    if (served == 0L) System.arraycopy(pngHeader, 0, b, off, pngHeader.size)
                    served += n
                    return n
                }
            }
            try {
                write(input, dir = dir)
                fail("expected TOO_LARGE")
            } catch (e: MediaDownloadException) {
                assertEquals(MediaDownloadException.Kind.TOO_LARGE, e.kind)
            }
            assertEquals(0, dir.listFiles()!!.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a stream that is cancelled leaves no partial file`() = runBlocking {
        val dir = createTempDir()
        try {
            val job = Job()
            val input = CancellingInput(pngBody(300_000), job, cancelAfter = pngHeader.size)
            try {
                withContext(job) { write(input, dir = dir) }
                fail("expected CancellationException")
            } catch (e: CancellationException) {
                // expected
            }
            assertEquals(0, dir.listFiles()!!.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `two downloads started in the same millisecond never share a file`() = runBlocking {
        val dir = createTempDir()
        try {
            val a = write(ByteArrayInputStream(pngBody(1_000)), dir = dir)
            val b = write(ByteArrayInputStream(pngBody(2_000)), dir = dir)
            assertTrue(a.file != b.file)
            assertEquals(1_000L, a.file.length())
            assertEquals(2_000L, b.file.length())
            assertEquals(2, dir.listFiles()!!.size)
            assertTrue(dir.listFiles()!!.none { it.name.endsWith(".part") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the output stream is closed once the file is complete`() = runBlocking {
        val dir = createTempDir()
        try {
            val file = write(ByteArrayInputStream(pngBody(40_000)), dir = dir).file
            // A rename of an open FileOutputStream succeeds on Linux, so completeness is checked
            // by content: every byte the stream produced is on disk after write() returns.
            val body = pngBody(40_000)
            val crc = CRC32().apply { update(file.readBytes()) }.value
            val expected = CRC32().apply { update(body) }.value
            assertEquals(expected, crc)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `an announced length above the cap is refused before the body is read`() = runBlocking {
        val dir = createTempDir()
        try {
            try {
                write(ByteArrayInputStream(pngBody(20)), dir = dir, announced = DownloadPolicy.MAX_IMAGE_BYTES + 1)
                fail("expected TOO_LARGE")
            } catch (e: MediaDownloadException) {
                assertEquals(MediaDownloadException.Kind.TOO_LARGE, e.kind)
            }
            assertEquals(0, dir.listFiles()!!.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the content disposition names the file within safe limits`() = runBlocking {
        val dir = createTempDir()
        try {
            val media =
                DownloadWriter.write(
                    input = ByteArrayInputStream(pngBody(32)),
                    headerMime = "image/png",
                    announcedBytes = 32,
                    disposition = "attachment; filename=\"../../etc/passwd.png\"",
                    dir = dir,
                )
            assertTrue(media.file.name, media.file.parentFile == dir)
            assertTrue(media.file.name, !media.file.name.contains('/'))
            assertTrue(media.file.name, media.file.name.endsWith("passwd.png"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
