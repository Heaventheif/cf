package app.clipforge.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Duplicate-entry handling: a hostile archive can carry the same entry name twice
 * (a raw-spliced local-header member — `ZipOutputStream` refuses duplicates, so the shape is built
 * by hand). The reader's duplicate guard must refuse it AFTER it counts toward the entry limit,
 * and the count check must fire even when the duplicate guard would also fire (defense against
 * count-bypass shapes).
 */
class ProjectArchiveDuplicateEntryTest {

    private val validJson: String = """{"metadata":{"projectId":"p1","name":"n","createdAt":1,"updatedAt":1}}"""

    /**
     * Builds a valid archive (`project.json` + `media/a.mp4`) and RAW-SPLICES a second copy of
     * the `media/a.mp4` member (local header + data) in front of the central directory —
     * `ZipInputStream` then streams THREE entries, two of them the same name.
     */
    private fun splicedDuplicate(): ByteArrayInputStream {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("project.json"))
            z.write(validJson.toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("media/a.mp4"))
            z.write(byteArrayOf(1, 2, 3))
            z.closeEntry()
        }
        val zip = out.toByteArray()

        val centralDir = indexOf(zip, byteArrayOf(0x50, 0x4b, 0x01, 0x02))
        val secondLocalHeader = indexOf(zip, byteArrayOf(0x50, 0x4b, 0x03, 0x04), 4)
        check(centralDir > 0 && secondLocalHeader > 0) { "splice anchors not found" }
        val memberLength = centralDir - secondLocalHeader

        val spliced = ByteArrayOutputStream()
        spliced.write(zip, 0, centralDir)                     // project.json + first a.mp4 member
        spliced.write(zip, secondLocalHeader, memberLength)  // the duplicate member
        spliced.write(zip, centralDir, zip.size - centralDir)
        return ByteArrayInputStream(spliced.toByteArray())
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int = 0): Int {
        outer@ for (i in from..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    @Test
    fun `the spliced archive really is a three-entry duplicate`() {
        // Sanity: if ZipInputStream stops streaming the spliced duplicate, the guard
        // test below would silently stop covering the duplicate shape.
        val names = mutableListOf<String>()
        ZipInputStream(splicedDuplicate()).use { z ->
            var e = z.nextEntry
            while (e != null) {
                names += e.name
                z.readBytes()
                e = z.nextEntry
            }
        }
        assertEquals(listOf("project.json", "media/a.mp4", "media/a.mp4"), names)
    }

    @Test
    fun `duplicate entries are rejected loudly`() {
        try {
            ProjectArchiveIO.read(splicedDuplicate())
            fail("Expected ArchiveException for duplicate entry")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(
                "message '${e.message}' must mention duplicate",
                e.message!!.contains("duplicate", ignoreCase = true),
            )
        }
    }

    @Test
    fun `readStreaming rejects the duplicate without extracting it`() {
        var sinkCalls = 0
        try {
            ProjectArchiveIO.readStreaming(splicedDuplicate()) { _, _ -> sinkCalls++; 3L }
            fail("Expected ArchiveException for duplicate entry (streaming)")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("duplicate", ignoreCase = true))
        }
        // The FIRST (legitimate) media/a.mp4 was extracted before the duplicate was seen; the
        // duplicate itself never reached the sink.
        assertTrue("the duplicate must not be extracted", sinkCalls <= 1)
    }

    @Test
    fun `the count limit fires before the duplicate guard`() {
        // 3 entries, limit 2: the count check must reject at the THIRD entry regardless of the
        // duplicate — the guard orders count FIRST (a bypass of one must not bypass the other).
        try {
            ProjectArchiveIO.read(splicedDuplicate(), ProjectArchiveIO.Limits(maxEntryCount = 2))
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(
                "expected the entry-count reason, got '${e.message}'",
                e.message!!.contains("entries"),
            )
        }
    }
}
