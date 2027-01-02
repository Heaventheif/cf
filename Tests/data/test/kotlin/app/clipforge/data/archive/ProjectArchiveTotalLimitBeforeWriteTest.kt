package app.clipforge.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Area C regression: the TOTAL archive size limit is enforced BEFORE an oversized entry is
 * written to its destination — the sink's byte budget (the entry's own cap) already accounts for
 * the bytes consumed so far, so an archive that would exceed maxTotalBytes never lands those
 * bytes on disk first (the staging tree only ever holds ≤ maxTotalBytes).
 */
class ProjectArchiveTotalLimitBeforeWriteTest {

    private val validJson = """{"metadata":{"projectId":"p1","name":"n","createdAt":1,"updatedAt":1}}"""

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArrayInputStream {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, bytes) ->
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return ByteArrayInputStream(out.toByteArray())
    }

    @Test
    fun `total limit - the oversize is detected while writing, not after`() {
        // 700 + 700 bytes of media against a 1024-byte total budget: the SECOND entry's copy
        // must throw mid-write (its cap is the REMAINING 324 bytes), leaving at most
        // 700 + 324 < 1024 bytes on disk.
        var writtenBytes = 0L
        try {
            ProjectArchiveIO.readStreaming(
                zip(
                    "project.json" to validJson.toByteArray(),
                    "media/a.mp4" to ByteArray(700),
                    "media/b.mp4" to ByteArray(700),
                ),
                ProjectArchiveIO.Limits(maxTotalBytes = 1024L),
            ) { _, entry ->
                val out = object : java.io.OutputStream() {
                    override fun write(b: Int) { writtenBytes++ }
                    override fun write(b: ByteArray, off: Int, len: Int) { writtenBytes += len }
                }
                entry.copyTo(out)
            }
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(
                "rejection reason '${e.message}' must be an exceeds-limit failure",
                e.message!!.contains("exceeds", ignoreCase = true),
            )
        }
        // The budget was NOT overshot: whatever landed in the sink stayed within the total
        // limit (the old code wrote the full second entry first: 700+700 = 1400 > 1024).
        assertTrue("bytes on disk ($writtenBytes) must stay within the 1024 budget", writtenBytes <= 1024L)
    }

    @Test
    fun `already-exhausted budget rejects the next entry before the sink runs`() {
        var sinkCalls = 0
        try {
            ProjectArchiveIO.readStreaming(
                zip(
                    "project.json" to validJson.toByteArray(),
                    "media/a.mp4" to ByteArray(1024),
                    "media/b.mp4" to ByteArray(1),
                ),
                ProjectArchiveIO.Limits(maxTotalBytes = 1024L),
            ) { _, _ -> sinkCalls++; 1024L }
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("total", ignoreCase = true))
        }
        // The FIRST media entry consumed the whole budget; the second was rejected BEFORE its
        // sink was invoked (this pre-write check DOES carry the total-limit message).
        assertEquals(1, sinkCalls)
    }

    @Test
    fun `valid archive under all limits still extracts fully`() {
        var extracted = 0
        val json = ProjectArchiveIO.readStreaming(
            zip(
                "project.json" to validJson.toByteArray(),
                "media/a.mp4" to ByteArray(300),
                "media/b.mp4" to ByteArray(300),
            ),
            ProjectArchiveIO.Limits(maxTotalBytes = 1024L),
        ) { _, entry ->
            val out = object : java.io.OutputStream() {
                override fun write(b: Int) { extracted++ }
                override fun write(b: ByteArray, off: Int, len: Int) { extracted += len }
            }
            entry.copyTo(out)
        }
        assertEquals(validJson, json)
        assertEquals(600, extracted)
    }

    @Test
    fun `in-memory read enforces the same budget`() {
        try {
            ProjectArchiveIO.read(
                zip(
                    "project.json" to validJson.toByteArray(),
                    "media/a.mp4" to ByteArray(700),
                    "media/b.mp4" to ByteArray(700),
                ),
                ProjectArchiveIO.Limits(maxTotalBytes = 1024L),
            )
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(
                "rejection reason '${e.message}' must be an exceeds-limit failure",
                e.message!!.contains("exceeds", ignoreCase = true),
            )
        }
    }
}
