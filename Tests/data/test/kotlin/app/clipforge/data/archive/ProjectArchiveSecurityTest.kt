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
 * ZIP import hardening: Zip Slip / traversal / absolute paths / duplicates / unexpected
 * entries / size + count limits / corrupt archives must all be REJECTED loudly; a valid round
 * trip keeps working.
 */
class ProjectArchiveSecurityTest {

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

    private fun validJson() = """{"metadata":{"projectId":"p1","name":"n","createdAt":1,"updatedAt":1}}"""

    private fun assertRejected(input: ByteArrayInputStream, fragment: String) {
        try {
            ProjectArchiveIO.read(input)
            fail("Expected ArchiveException containing '$fragment'")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(
                "message '${e.message}' should mention '$fragment'",
                e.message!!.contains(fragment, ignoreCase = true),
            )
        }
    }

    // Path traversal (Zip Slip)

    @Test
    fun traversalEntryIsRejected() {
        assertRejected(
            zip("project.json" to validJson().toByteArray(), "media/../../evil.mp4" to byteArrayOf(1)),
            "unsafe",
        )
    }

    @Test
    fun parentTraversalWithoutMediaPrefixIsRejectedAsUnexpected() {
        // `../evil` does not start with media/ → unexpected entry.
        assertRejected(
            zip("project.json" to validJson().toByteArray(), "../evil" to byteArrayOf(1)),
            "unexpected",
        )
    }

    @Test
    fun absolutePathEntryIsRejected() {
        assertRejected(zip("/abs/path/project.json" to validJson().toByteArray()), "unexpected")
    }

    @Test
    fun backslashEntryIsRejected() {
        assertRejected(
            zip(
                "project.json" to validJson().toByteArray(),
                "media/..\\..\\evil.mp4" to byteArrayOf(1),
            ),
            "backslash",
        )
    }

    @Test
    fun dotSegmentEntryIsRejected() {
        assertRejected(
            zip(
                "project.json" to validJson().toByteArray(),
                "media/./x.mp4" to byteArrayOf(1),
            ),
            "unsafe",
        )
    }

    @Test
    fun nestedMediaSubdirectoryIsRejected() {
        // media/a/b.mp4 — a nested path could smuggle a traversal in a later
        // segment; the layout is FLAT by contract.
        assertRejected(
            zip(
                "project.json" to validJson().toByteArray(),
                "media/a/b.mp4" to byteArrayOf(1),
            ),
            "unsafe",
        )
    }

    // Duplicates & layout

    @Test
    fun duplicateEntryNameIsRejected() {
        // ZipOutputStream itself refuses duplicate names, so a hand-made duplicate archive cannot be
        // built with the JDK — the reader's duplicate guard is validated at the entry-name level.
        val seen = HashSet<String>()
        ProjectArchiveIO.validateEntryName("media/a.mp4", seen)
        try {
            ProjectArchiveIO.validateEntryName("media/a.mp4", seen)
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("duplicate", ignoreCase = true))
        }
    }

    @Test
    fun unexpectedTopLevelEntryIsRejected() {
        assertRejected(
            zip(
                "project.json" to validJson().toByteArray(),
                "evil.txt" to byteArrayOf(1),
            ),
            "unexpected",
        )
    }

    @Test
    fun emptyMediaNameIsRejected() {
        // "media/" is written as a DIRECTORY entry by zip tools (the JDK marks a trailing-slash entry
        // as a directory), which the reader tolerates; a non-directory "media/"-prefixed entry with an
        // empty name is rejected by the flat-layout check.
        val seen = HashSet<String>()
        try {
            ProjectArchiveIO.validateEntryName("media/", seen)
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("unsafe", ignoreCase = true))
        }
    }

    // Limits

    @Test
    fun oversizedProjectJsonIsRejected() {
        val big = "x".repeat(1024).toByteArray()
        try {
            ProjectArchiveIO.read(
                zip("project.json" to big),
                ProjectArchiveIO.Limits(maxProjectJsonBytes = 512L),
            )
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("project.json"))
        }
    }

    @Test
    fun oversizedMediaEntryIsRejected() {
        val big = ByteArray(2048) { 7 }
        try {
            ProjectArchiveIO.read(
                zip("project.json" to validJson().toByteArray(), "media/a.mp4" to big),
                ProjectArchiveIO.Limits(maxEntryBytes = 1024L),
            )
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("media entry"))
        }
    }

    @Test
    fun totalSizeLimitIsEnforced() {
        try {
            ProjectArchiveIO.read(
                zip(
                    "project.json" to validJson().toByteArray(),
                    "media/a.mp4" to ByteArray(700),
                    "media/b.mp4" to ByteArray(700),
                ),
                ProjectArchiveIO.Limits(maxTotalBytes = 1024L),
            )
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            // Either wording is the total budget at work: the pre-write remaining-budget
            // check ("total size limit") or the entry-level cap it delegates to (the
            // remaining bytes became the entry's own limit).
            assertTrue(
                "rejection '${e.message}' must be the total/entry budget",
                e.message!!.contains("total") || e.message!!.contains("exceeds"),
            )
        }
    }

    @Test
    fun entryCountLimitIsEnforced() {
        try {
            ProjectArchiveIO.read(
                zip(
                    "project.json" to validJson().toByteArray(),
                    "media/a.mp4" to ByteArray(1),
                    "media/b.mp4" to ByteArray(1),
                    "media/c.mp4" to ByteArray(1),
                ),
                ProjectArchiveIO.Limits(maxEntryCount = 2),
            )
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("entries"))
        }
    }

    // Corrupt archives

    @Test
    fun garbageStreamIsRejectedNotCrashing() {
        try {
            ProjectArchiveIO.read(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4, 5)))
            fail("Expected an exception for a non-zip stream")
        } catch (e: Exception) {
            // Any loud exception is fine (zip format error) — NOT a silent
            // success or an OOM.
        }
    }

    @Test
    fun missingProjectJsonIsRejected() {
        assertRejected(zip("media/a.mp4" to byteArrayOf(1)), "project.json")
    }

    // Valid archives keep working

    @Test
    fun validFlatRoundTripStillSucceeds() {
        val contents = ProjectArchiveIO.read(
            zip(
                "project.json" to validJson().toByteArray(),
                "media/src-1.mp4" to byteArrayOf(1, 2, 3),
                "media/img-2.png" to byteArrayOf(9, 9),
            ),
        )
        assertEquals(validJson(), contents.projectJson)
        assertEquals(2, contents.media.size)
        assertEquals("src-1.mp4", contents.media[0].entryName)
        assertTrue(contents.media[0].bytes.contentEquals(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun directoryEntriesAreTolerated() {
        // Some zip writers add explicit directory entries; our reader ignores
        // them (the writer never creates them, but third-party repacks might).
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("media/"))
            z.closeEntry()
            z.putNextEntry(ZipEntry("project.json"))
            z.write(validJson().toByteArray())
            z.closeEntry()
        }
        val contents = ProjectArchiveIO.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(validJson(), contents.projectJson)
        assertTrue(contents.media.isEmpty())
    }
}
