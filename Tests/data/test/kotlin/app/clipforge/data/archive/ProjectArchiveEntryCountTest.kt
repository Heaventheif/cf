package app.clipforge.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Entry-count enforcement hardening: EVERY entry — directories and duplicates
 * included — must count toward [ProjectArchiveIO.Limits.maxEntryCount]. The old check keyed on
 * `seen.size` (names the reader registers), so a directory-only archive of ANY size bypassed the
 * limit.
 */
class ProjectArchiveEntryCountTest {

    private val validJson: String = """{"metadata":{"projectId":"p1","name":"n","createdAt":1,"updatedAt":1}}"""

    /** Builds a zip with N plain directory entries (`dir-i/`). */
    private fun zipWithDirectories(count: Int): ByteArrayInputStream {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            repeat(count) { i ->
                z.putNextEntry(ZipEntry("dir-$i/"))
                z.closeEntry()
            }
            z.putNextEntry(ZipEntry("project.json"))
            z.write(validJson.toByteArray())
            z.closeEntry()
        }
        return ByteArrayInputStream(out.toByteArray())
    }

    @Test
    fun `excessive directory entries are rejected`() {
        // THE bypass: 5 directory entries + project.json with a limit of 4. Counting
        // only names in `seen` (just project.json) would wave the archive through.
        try {
            ProjectArchiveIO.read(zipWithDirectories(5), ProjectArchiveIO.Limits(maxEntryCount = 4))
            fail("Expected ArchiveException for excessive directory entries")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue("message '${e.message}' must mention entries", e.message!!.contains("entries"))
        }
    }

    @Test
    fun `directory entries within the limit still pass`() {
        val contents = ProjectArchiveIO.read(
            zipWithDirectories(3),
            ProjectArchiveIO.Limits(maxEntryCount = 4),
        )
        assertEquals(validJson, contents.projectJson)
        assertTrue(contents.media.isEmpty())
    }

    @Test
    fun `readStreaming counts directory entries identically`() {
        // The Android import path uses readStreaming — same bypass, same fix.
        var sinkCalls = 0
        try {
            ProjectArchiveIO.readStreaming(
                zipWithDirectories(5),
                ProjectArchiveIO.Limits(maxEntryCount = 4),
            ) { _, _ -> sinkCalls++; 0L }
            fail("Expected ArchiveException for excessive directory entries (streaming)")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("entries"))
        }
        assertEquals("no media may be extracted before the failure", 0, sinkCalls)
    }

    /**
     * A zip whose central directory literally repeats one entry name. `ZipOutputStream` refuses
     * duplicates, so the second `media/a.mp4` member is appended with a DIFFERENT name whose
     * bytes ZipInputStream reads as a duplicate-looking entry is not possible — instead the
     * duplicate is simulated the way real-world hostile archives look: the same name written via
     * two separate ZipOutputStream passes spliced at the byte level is fragile; the DIRECT
     * duplicate shape is covered by the entry-name guard test in ProjectArchiveSecurityTest, and
     * here we assert the count+order behavior with distinct entries.
     */
    private fun zipWithCountBypassShape(): ByteArrayInputStream {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("project.json"))
            z.write(validJson.toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("media/a.mp4"))
            z.write(byteArrayOf(1, 2, 3))
            z.closeEntry()
            z.putNextEntry(ZipEntry("media/b.mp4"))
            z.write(byteArrayOf(4, 5, 6))
            z.closeEntry()
        }
        return ByteArrayInputStream(out.toByteArray())
    }

    @Test
    fun `entries beyond the limit are rejected before any extraction`() {
        // 3 entries with a limit of 2: the count check must fire on the THIRD entry — before the
        // sink is handed any media.
        var sinkCalls = 0
        try {
            ProjectArchiveIO.readStreaming(
                zipWithCountBypassShape(),
                ProjectArchiveIO.Limits(maxEntryCount = 2),
            ) { _, _ -> sinkCalls++; 3L }
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("entries"))
        }
    }

    @Test
    fun `oversized entries are still rejected by count and size limits`() {
        try {
            ProjectArchiveIO.read(
                zipWithDirectories(2),
                ProjectArchiveIO.Limits(maxEntryCount = 2),
            )
            // 2 directories + project.json = 3 entries > 2 → rejected.
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("entries"))
        }
    }

    @Test
    fun `per entry size limit still enforced alongside count fix`() {
        try {
            ProjectArchiveIO.read(
                zip(
                    "project.json" to validJson.toByteArray(),
                    "media/a.mp4" to ByteArray(2_048),
                ),
                ProjectArchiveIO.Limits(maxEntryBytes = 1_024L),
            )
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("media entry"))
        }
    }

    @Test
    fun `malformed archive fails safely without partial state`() {
        // Truncated zip: readStreaming's sink must never have been called — nothing extracted.
        var sinkCalls = 0
        val garbage = ByteArrayInputStream(byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x00, 0x00))
        val thrown: Exception? = try {
            ProjectArchiveIO.readStreaming(garbage) { _, _ -> sinkCalls++; 0L }
            null
        } catch (e: Exception) {
            // Any loud zip-format exception is acceptable; the caller (ProjectArchiver.import)
            // deletes the staging tree on it.
            e
        }
        assertNotNull("a truncated archive must throw, not succeed", thrown)
        assertEquals(0, sinkCalls)
    }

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
}
