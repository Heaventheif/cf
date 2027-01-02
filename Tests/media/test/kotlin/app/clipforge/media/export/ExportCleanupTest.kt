package app.clipforge.media.export

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Temp-file cleanup of an export and the single-pass fallback decision. */
class ExportCleanupTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(name: String, bytes: Int = 4): File = tmp.newFile(name).apply { writeBytes(ByteArray(bytes)) }

    @Test
    fun `success keeps the output and deletes the mix`() {
        val mix = file("export_mix_1.wav")
        val output = file("export.mp4")
        val scope = TempFileScope(mutableListOf(mix, output))
        assertEquals(emptyList<String>(), scope.cleanup(keep = setOf(output)))
        assertFalse(mix.exists())
        assertTrue(output.exists())
    }

    @Test
    fun `failure and cancel delete everything registered`() {
        val mix = file("export_mix_2.wav")
        val output = file("export.mp4")
        val intermediate = file("export_final.mp4")
        val scope = TempFileScope(mutableListOf(mix, output))
        scope.register(intermediate)
        assertEquals(emptyList<String>(), scope.cleanup())
        assertFalse(mix.exists())
        assertFalse(output.exists())
        assertFalse(intermediate.exists())
        assertEquals(listOf(mix, output, intermediate), scope.registered)
    }

    @Test
    fun `cleanup is safe to repeat and reports only undeletable files`() {
        val output = file("export.mp4")
        val scope = TempFileScope(mutableListOf(output))
        scope.cleanup()
        // Second call: the file is gone, nothing to report.
        assertEquals(emptyList<String>(), scope.cleanup())
        // A directory cannot be deleted by File.delete while it has content.
        val dir = tmp.newFolder("occupied")
        File(dir, "child.txt").writeText("x")
        val stubborn = TempFileScope(mutableListOf(dir))
        assertEquals(listOf("occupied"), stubborn.cleanup())
    }

    @Test
    fun `single pass falls back to two-pass on failure but never after a cancel`() {
        GlExportFlags.fallbackToTwoPass = true
        assertTrue(GlExportFlags.fallbackAfterSinglePassFailure(cancelled = false))
        assertFalse("a cancelled export must not be redone", GlExportFlags.fallbackAfterSinglePassFailure(cancelled = true))

        GlExportFlags.fallbackToTwoPass = false
        assertFalse(GlExportFlags.fallbackAfterSinglePassFailure(cancelled = false))

        GlExportFlags.fallbackToTwoPass = true
    }

    @Test
    fun `the single pass default is ON and can still be toggled off`() {
        // H10: the flag graduated to ON in code (device-tested exports used it) and the docs now
        // match. Assert the REAL default instead of setting false first (the old weak test did).
        val original = GlExportFlags.singlePassEnabled
        try {
            assertTrue("single pass is the shipped default", original)
            GlExportFlags.singlePassEnabled = false
            assertFalse(GlExportFlags.singlePassEnabled)
            GlExportFlags.singlePassEnabled = true
            assertTrue(GlExportFlags.singlePassEnabled)
        } finally {
            GlExportFlags.singlePassEnabled = original
        }
    }
}
