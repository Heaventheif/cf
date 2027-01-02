package app.clipforge.data.storage

import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AtomicProjectStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = AtomicProjectStore(tmp.newFolder())

    @Test
    fun write_thenRead_returnsSameContent() {
        val store = store()
        val content = ProjectSerialization.serializeFile(TestProjects.sampleProject("Atomic"))
        store.write("p1", content)
        assertEquals(content, store.read("p1"))
    }

    @Test
    fun interruptedSave_mainCorrupt_backupRecovers() {
        val store = store()
        val good = ProjectSerialization.serializeFile(TestProjects.sampleProject("Good"))
        store.write("p1", good)

        // Simulate a crash mid-save: main file truncated to garbage, .bak untouched.
        val main = store.projectFile("p1")
        main.writeText("{ this is truncated")

        val integrity = store.inspect("p1")
        assertFalse(integrity.mainOk)
        assertTrue(integrity.backupOk)
        assertNotNull(integrity.content)
        assertEquals(good, integrity.content)
    }

    @Test
    fun killDuringSave_leavesTempFileOnly_previousStateIntact() {
        val store = store()
        val first = ProjectSerialization.serializeFile(TestProjects.sampleProject("First"))
        store.write("p1", first)

        // Simulate process kill after temp write but before rename.
        val tmpFile = tmp.newFile("p1.json.tmp")
        tmpFile.writeText(ProjectSerialization.serializeFile(TestProjects.sampleProject("Second")))
        // (kill happens here — nothing else runs)

        assertEquals(first, store.read("p1"))
    }

    @Test
    fun repeatedWrites_rotateBackup() {
        val store = store()
        val v1 = ProjectSerialization.serializeFile(TestProjects.sampleProject("V1"))
        val v2 = ProjectSerialization.serializeFile(TestProjects.sampleProject("V2"))
        store.write("p1", v1)
        store.write("p1", v2)
        assertEquals(v2, store.read("p1"))
        // .bak now holds the previous good version.
        assertEquals(v1, store.backupFile("p1").readText())
    }

    @Test
    fun missingProject_returnsNull() {
        assertNull(store().read("nope"))
    }

    @Test
    fun unsafeProjectId_isRefusedByReadDeleteAndInspect() {
        // M10: read/delete/inspect must not build a path from an id that can escape the store.
        val store = store()
        for (bad in listOf("../evil", "a/b", "a\\b", "..", ".", "", "c:x")) {
            assertNull("read($bad)", store.read(bad))
            val deleteFailed = runCatching { store.delete(bad) }.isFailure
            val inspectFailed = runCatching { store.inspect(bad) }.isFailure
            assertTrue("delete($bad) should be refused", deleteFailed)
            assertTrue("inspect($bad) should be refused", inspectFailed)
        }
        // A sane id still works end to end.
        val content = ProjectSerialization.serializeFile(TestProjects.sampleProject("Safe"))
        store.write("safe-1", content)
        assertEquals(content, store.read("safe-1"))
        assertTrue(store.inspect("safe-1").mainOk)
    }
}
