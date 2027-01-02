package app.clipforge.data.storage

import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.core.model.serialization.TestProjects
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The store directory as a boundary: which ids may name a file, and how large a file may be read. */
class AtomicProjectStoreTrustBoundaryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = AtomicProjectStore(tmp.newFolder())

    private fun good(): String = ProjectSerialization.serializeFile(TestProjects.sampleProject("Good"))

    @Test
    fun `a project id is a plain visible name`() {
        for (id in listOf("p1", "3f2a9c1e-7b4d-4e8a-9c2f-1d5e6a7b8c9d", "a.b", "Project 2027")) {
            assertTrue(id, AtomicProjectStore.isSafeProjectId(id))
        }
        for (id in
            listOf(
                "",
                ".",
                "..",
                ".hidden",
                "../p1",
                "a/b",
                "a\\b",
                "p:1",
                "p1\n",
                "p\u00001",
                "\tp1",
                "x".repeat(129),
            )) {
            assertFalse("should refuse '$id'", AtomicProjectStore.isSafeProjectId(id))
        }
    }

    @Test
    fun `an unsafe id never reaches the file system`() {
        val dir = tmp.root
        val store = AtomicProjectStore(dir)
        val outside = File(dir.parentFile, "outside.json").apply { writeText("untouched") }
        try {
            assertNull(store.read("../outside"))
            try {
                store.delete("../outside")
                fail("delete must refuse an unsafe id")
            } catch (e: IllegalArgumentException) {
                // expected
            }
            try {
                store.inspect(".hidden")
                fail("inspect must refuse an unsafe id")
            } catch (e: IllegalArgumentException) {
                // expected
            }
            assertEquals("untouched", outside.readText())
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {
            outside.delete()
        }
    }

    @Test
    fun `an oversized main file is not loaded and its backup is used`() {
        val store = store()
        store.write("p1", good())
        val backup = store.read("p1")
        // Pad the main file beyond the ceiling with a trailing comment-free block: still valid
        // JSON would be too slow to build at this size, so the point is that it is never read.
        val main = store.projectFile("p1")
        val padding = " ".repeat(1024 * 1024)
        main.outputStream().use { out ->
            out.write("{".toByteArray())
            repeat((AtomicProjectStore.MAX_PROJECT_FILE_BYTES / padding.length).toInt() + 1) { out.write(padding.toByteArray()) }
        }
        assertTrue(main.length() > AtomicProjectStore.MAX_PROJECT_FILE_BYTES)
        // The oversized main is treated as unreadable; the last good .bak answers instead.
        assertEquals(backup, store.read("p1"))
        val integrity = store.inspect("p1")
        assertFalse(integrity.mainOk)
        assertTrue(integrity.backupOk)
    }

    @Test
    fun `an oversized backup is not loaded`() {
        val store = store()
        store.write("p1", good())
        store.backupFile("p1").writeBytes(ByteArray((AtomicProjectStore.MAX_PROJECT_FILE_BYTES + 1).toInt()))
        // The main file is still good, so the oversized backup is simply never reached.
        assertEquals(good(), store.read("p1"))
        store.projectFile("p1").writeText("{ broken")
        assertNull(store.read("p1"))
    }
}
