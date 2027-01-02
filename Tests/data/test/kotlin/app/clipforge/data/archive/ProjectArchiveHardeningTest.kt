package app.clipforge.data.archive

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * ClipForge 3.2 Phase 1 hardening of the ZIP core: control characters and over-long names, early
 * validation of project.json, cancellation inside an entry, a damaged archive, and the parity of
 * the two read paths now that they share one walker.
 */
class ProjectArchiveHardeningTest {

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, bytes) ->
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun validJson() =
        """{"metadata":{"projectId":"p1","name":"n","createdAt":1,"updatedAt":1}}"""

    private fun assertRejected(archive: ByteArray, fragment: String) {
        try {
            ProjectArchiveIO.read(ByteArrayInputStream(archive))
            fail("Expected ArchiveException containing '$fragment'")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(
                "message '${e.message}' should mention '$fragment'",
                e.message!!.contains(fragment, ignoreCase = true),
            )
        }
    }

    @Test
    fun `control characters in an entry name are rejected in both read paths`() {
        for (name in
            listOf(
                "media/clip\u0001.mp4",
                "media/clip\n.mp4",
                "media/clip\u007F.mp4",
                "pro\u000Bject.json",
            )) {
            val archive = zip("project.json" to validJson().toByteArray(), name to byteArrayOf(1))
            assertRejected(archive, "control character")
            try {
                ProjectArchiveIO.readStreaming(ByteArrayInputStream(archive)) { _, entry ->
                    entry.copyTo(ByteArrayOutputStream())
                }
                fail("Expected ArchiveException for $name")
            } catch (e: ProjectArchiveIO.ArchiveException) {
                assertTrue(e.message!!.contains("control character", ignoreCase = true))
            }
        }
    }

    @Test
    fun `an entry name longer than the limit is rejected`() {
        val overlong = "media/" + "a".repeat(ProjectArchiveIO.MAX_ENTRY_NAME_LENGTH) + ".mp4"
        val fitting =
            "media/" +
                "a".repeat(ProjectArchiveIO.MAX_ENTRY_NAME_LENGTH - "media/".length - 5) +
                ".mp4"
        assertRejected(
            zip("project.json" to validJson().toByteArray(), overlong to byteArrayOf(1)),
            "too long",
        )
        val contents =
            ProjectArchiveIO.read(
                ByteArrayInputStream(
                    zip("project.json" to validJson().toByteArray(), fitting to byteArrayOf(2))
                )
            )
        assertEquals(1, contents.media.size)
    }

    @Test
    fun `the project json is validated before any later media entry is handed out`() {
        val archive =
            zip("project.json" to "{not json".toByteArray(), "media/a.mp4" to ByteArray(4096) { 7 })
        var sinkCalls = 0
        try {
            ProjectArchiveIO.readStreaming(
                ByteArrayInputStream(archive),
                mediaSink = { _, _ ->
                    sinkCalls++
                    0L
                },
                onProjectJson = {
                    throw ProjectArchiveIO.ArchiveException(
                        "Archive project.json is not a valid ClipForge project."
                    )
                },
            )
            fail("Expected the validation callback to fail the import")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("not a valid", ignoreCase = true))
        }
        assertEquals("no media may be extracted after an invalid project", 0, sinkCalls)
    }

    @Test
    fun `the validation callback runs right after the project entry and before the media`() {
        val archive =
            zip("project.json" to validJson().toByteArray(), "media/a.mp4" to byteArrayOf(1, 2, 3))
        val order = mutableListOf<String>()
        ProjectArchiveIO.readStreaming(
            ByteArrayInputStream(archive),
            mediaSink = { name, _ ->
                order += "media:$name"
                3L
            },
            onProjectJson = { order += "project" },
        )
        assertEquals(listOf("project", "media:a.mp4"), order)
    }

    @Test
    fun `a default callback keeps the streaming read unchanged`() {
        val archive =
            zip("project.json" to validJson().toByteArray(), "media/a.mp4" to byteArrayOf(1, 2, 3))
        val json =
            ProjectArchiveIO.readStreaming(ByteArrayInputStream(archive)) { _, entry ->
                entry.copyTo(ByteArrayOutputStream())
            }
        assertEquals(validJson(), json)
    }

    @Test
    fun `a cancelled copy stops at the next chunk`() {
        val archive =
            zip(
                "project.json" to validJson().toByteArray(),
                "media/a.mp4" to ByteArray(200_000) { (it % 251).toByte() },
            )
        var chunks = 0
        try {
            ProjectArchiveIO.readStreaming(ByteArrayInputStream(archive)) { _, entry ->
                entry.copyTo(ByteArrayOutputStream()) {
                    if (++chunks == 2) throw CancellationException("cancelled")
                }
                error("unreachable")
            }
            fail("Expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("stopped at the second chunk", 2, chunks)
        }
    }

    @Test
    fun `a truncated archive is reported as damaged, not as a raw zip error`() {
        val whole =
            zip(
                "project.json" to validJson().toByteArray(),
                "media/a.mp4" to ByteArray(200_000) { (it * 31 % 251).toByte() },
            )
        val cut = whole.copyOf((whole.size * 0.6).toInt())
        assertRejected(cut, "damaged")
        try {
            ProjectArchiveIO.readStreaming(ByteArrayInputStream(cut)) { _, entry ->
                entry.copyTo(ByteArrayOutputStream())
            }
            fail("Expected ArchiveException")
        } catch (e: ProjectArchiveIO.ArchiveException) {
            assertTrue(e.message!!.contains("damaged", ignoreCase = true))
        }
    }

    @Test
    fun `both read paths return the same project and media for a valid archive`() {
        val mediaA = ByteArray(70_000) { (it % 199).toByte() }
        val mediaB = byteArrayOf(9, 8, 7)
        val archive =
            zip(
                "project.json" to validJson().toByteArray(),
                "media/a.mp4" to mediaA,
                "media/b.bin" to mediaB,
            )
        val buffered = ProjectArchiveIO.read(ByteArrayInputStream(archive))
        val streamed = mutableListOf<Pair<String, ByteArray>>()
        val json =
            ProjectArchiveIO.readStreaming(ByteArrayInputStream(archive)) { name, entry ->
                val out = ByteArrayOutputStream()
                entry.copyTo(out)
                streamed += name to out.toByteArray()
                out.size().toLong()
            }
        assertEquals(buffered.projectJson, json)
        assertEquals(buffered.media.map { it.entryName }, streamed.map { it.first })
        assertArrayEquals(mediaA, streamed[0].second)
        assertArrayEquals(mediaB, streamed[1].second)
    }
}
