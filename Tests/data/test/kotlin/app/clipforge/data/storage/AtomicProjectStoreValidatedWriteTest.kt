package app.clipforge.data.storage

import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * P3.13: the validated-write fast path — `write(projectId, content, validated = true)` skips
 * the full deserialize-the-JSON validation pass (the caller just serialized the object), while
 * the default path keeps refusing undecodable content.
 */
class AtomicProjectStoreValidatedWriteTest {

    private val storeDir: File = java.nio.file.Files.createTempDirectory("store-").toFile()

    private fun tempStore(): AtomicProjectStore = AtomicProjectStore(storeDir)

    @Test
    fun `validated write of a serialized project round-trips`() {
        val store = tempStore()
        val project = TestProjects.sampleProject()
        val json = ProjectSerialization.serializeFile(project)

        store.write(project.metadata.projectId, json, validated = true)

        assertEquals(json, store.read(project.metadata.projectId))
    }

    @Test
    fun `unvalidated write still REJECTS undecodable content`() {
        val store = tempStore()
        val garbage = """{"metadata":{"projectId":"x"}}"""   // decodes as JSON, not as a project
        var refused = false
        try {
            store.write("p1", garbage)
        } catch (_: java.io.IOException) {
            refused = true
        }
        assertTrue(refused)
        assertNull(store.read("p1"))   // nothing committed, nothing in the .bak
    }

    @Test
    fun `validated write accepts content the default path would refuse`() {
        val store = tempStore()
        // Hand-built content that is NOT a decodable project file — the caller (persist)
        // asserts it serialized the object itself, so the store trusts it without the parse.
        val trusted = """{"not":"a project file"}"""
        store.write("p2", trusted, validated = true)
        // read() validates as always: an undecodable MAIN falls back to the .bak (a copy of
        // the trusted content) — still undecodable — so read yields null. The WRITE still
        // succeeded (the file exists on disk with the trusted bytes).
        assertEquals(trusted, File(store.projectFile("p2").parent, "p2.json").readText())
        assertNull(store.read("p2"))
    }

    @Test
    fun `a validated write of BLANK content is still refused`() {
        val store = tempStore()
        var refused = false
        try {
            store.write("p3", "", validated = true)
        } catch (_: java.io.IOException) {
            refused = true
        }
        // The blank guard runs even on the fast path — the worst corruption stays caught.
        assertTrue(refused)
    }

    @Test
    fun `backup rotation only promotes decodable mains even after validated writes`() {
        val store = tempStore()
        val project = TestProjects.sampleProject()
        val good = ProjectSerialization.serializeFile(project)
        store.write(project.metadata.projectId, good, validated = true)

        // A validated write of undecodable content becomes the main; the .bak keeps the last
        // GOOD content (the rotation promotes the previous DECODABLE main, which was the
        // good serialized project).
        store.write(project.metadata.projectId, """{"junk":true}""", validated = true)

        // The MAIN is undecodable junk — the .bak holds the good project (recoverable).
        val bakText = store.backupFile(project.metadata.projectId)?.readText()
        assertEquals(good, bakText)
    }
}
