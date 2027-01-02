package app.clipforge.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Zip/extract round-trip of the pure archive core. */
class ProjectArchiveIOTest {

    @Test
    fun writeThenRead_roundTripsProjectAndMedia() {
        val out = ByteArrayOutputStream()
        val written = ProjectArchiveIO.write(
            projectJson = """{"metadata":{"projectId":"p1"}}""",
            media = listOf(
                ProjectArchiveIO.MediaSource("src-1.mp4") { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
                ProjectArchiveIO.MediaSource("img-2.png") { ByteArrayInputStream(byteArrayOf(9, 9)) },
            ),
            output = out,
        )
        assertEquals(2, written)

        val contents = ProjectArchiveIO.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals("""{"metadata":{"projectId":"p1"}}""", contents.projectJson)
        assertEquals(2, contents.media.size)
        assertEquals("src-1.mp4", contents.media[0].entryName)
        assertTrue(contents.media[0].bytes.contentEquals(byteArrayOf(1, 2, 3)))
        assertTrue(contents.media[1].bytes.contentEquals(byteArrayOf(9, 9)))
    }

    @Test
    fun unopenableMediaIsSkippedAndNamed() {
        val skipped = mutableListOf<String>()
        val out = ByteArrayOutputStream()
        val written = ProjectArchiveIO.write(
            projectJson = "x",
            media = listOf(
                ProjectArchiveIO.MediaSource("bad.mp4") { throw IOException("gone") },
            ),
            output = out,
            skipped = skipped,
        )
        assertEquals(0, written)
        assertEquals(listOf("bad.mp4"), skipped)
        // The archive itself remains readable (project + the rest).
        val contents = ProjectArchiveIO.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals("x", contents.projectJson)
    }

    @Test
    fun mediaFailingMidCopyFailsTheWholeArchive() {
        val failsLate = object : java.io.InputStream() {
            private var calls = 0
            override fun read(): Int = throw IOException("unused")
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                if (calls++ == 0) len else throw IOException("gone mid-copy")
        }
        var failed = false
        try {
            ProjectArchiveIO.write(
                projectJson = "x",
                media = listOf(ProjectArchiveIO.MediaSource("half.mp4") { failsLate }),
                output = ByteArrayOutputStream(),
            )
        } catch (e: IOException) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test
    fun sizeFormattingNeverRoundsUp() {
        assertEquals("1.9 MB", ProjectArchiveIO.formatSize(2_002_780L))
        assertEquals("1.5 MB", ProjectArchiveIO.formatSize(1_572_864L))
        assertEquals("4 KB", ProjectArchiveIO.formatSize(4_096L))
    }

    @Test
    fun readArchiveWithoutProjectFailsLoudly() {
        val out = ByteArrayOutputStream()
        ZipOutputStreamHelper.justMedia(out)
        var failed = false
        try {
            ProjectArchiveIO.read(ByteArrayInputStream(out.toByteArray()))
        } catch (e: IllegalArgumentException) {
            failed = true
        }
        assertTrue(failed)
    }
}

/** Builds a zip that contains ONLY a media entry (no project.json). */
private object ZipOutputStreamHelper {
    fun justMedia(out: ByteArrayOutputStream) {
        java.util.zip.ZipOutputStream(out).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("media/only.mp4"))
            z.write(byteArrayOf(1))
            z.closeEntry()
        }
    }
}
