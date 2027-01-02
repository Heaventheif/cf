package app.clipforge.data.storage

import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/**
 * Area A regression: the .bak rotation must never promote bad content over the last known-good
 * copy, and a write whose content does not decode must be refused outright (both files keep the
 * pre-write state).
 */
class AtomicProjectStoreBackupRotationSafetyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = AtomicProjectStore(tmp.newFolder())

    private fun good(name: String) = ProjectSerialization.serializeFile(TestProjects.sampleProject(name))

    @Test
    fun `undecodable write is refused - main and bak keep their previous state`() {
        val store = store()
        val v1 = good("V1")
        store.write("p1", v1)

        // A garbage write (e.g. serialization corrupted upstream) must throw…
        try {
            store.write("p1", "{ this is not a project")
            throw AssertionError("Expected IOException for undecodable content")
        } catch (expected: IOException) {
        }

        // …and leave BOTH the main file and the .bak exactly as they were.
        assertEquals(v1, store.projectFile("p1").readText())
        assertEquals(v1, store.backupFile("p1").readText())
        assertEquals(v1, store.read("p1"))
    }

    @Test
    fun `corrupted main is not rotated over a good backup on the next write`() {
        val store = store()
        val v1 = good("V1")
        store.write("p1", v1)
        // Corrupt the MAIN file only (the interrupted-save state the fallback tests simulate).
        store.projectFile("p1").writeText("{\"metadata\":{}}")

        // The next GOOD write must NOT rotate the corrupted main into the .bak: the backup
        // (still v1) survives, the new content takes the main file.
        val v2 = good("V2")
        store.write("p1", v2)

        assertEquals(v2, store.read("p1"))
        // The .bak holds the last known-good content (v1), never the corrupted intermediate.
        assertEquals(v1, store.backupFile("p1").readText())
    }

    @Test
    fun `recovery write of the bak content preserves the good backup`() {
        // recoverAfterCrash() rewrites the .bak content as the main file (repair). The rotation
        // during that repair must keep the .bak (it IS the good content) intact.
        val store = store()
        val v1 = good("V1")
        store.write("p1", v1)
        store.projectFile("p1").writeText("{ truncated")

        // The repair write the repository performs: content == the .bak content.
        store.write("p1", v1)

        assertEquals(v1, store.read("p1"))
        assertEquals(v1, store.backupFile("p1").readText())
        val integrity = store.inspect("p1")
        assertTrue(integrity.mainOk && integrity.backupOk)
    }

    @Test
    fun `failed write leaves no temp files behind`() {
        val store = store()
        val v1 = good("V1")
        store.write("p1", v1)
        try {
            store.write("p1", "garbage that will not decode")
        } catch (expected: IOException) {
        }
        val dirFiles = store.projectFilesInStoreDirectory()
        // Only the project file remains; no tmp litter from the refused write.
        assertEquals(listOf(store.projectFile("p1")), dirFiles)
    }

    @Test
    fun `first-save backup is decodable - recovery point exists from generation one`() {
        val store = store()
        val v1 = good("V1")
        store.write("p1", v1)
        // The first-save path seeds the .bak from the (validated) temp content.
        assertEquals(v1, store.backupFile("p1").readText())
    }
}
