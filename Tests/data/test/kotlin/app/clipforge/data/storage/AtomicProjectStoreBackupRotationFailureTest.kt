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
 * TASK 4 (backup rotation): the .bak used to be refreshed with
 * `target.copyTo(backup, overwrite = true)` — an IN-PLACE, unfsynced copy. A crash mid-copy
 * corrupted the backup exactly when the main file was about to rotate away, destroying BOTH
 * recovery points. The rotation now stages the old bytes in `.bak.tmp`, fsyncs, and renames
 * atomically. These tests inject IO failures into the rotation and assert the previous good
 * .bak survives and read() falls back to it.
 */
class AtomicProjectStoreBackupRotationFailureTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun good(name: String) = ProjectSerialization.serializeFile(TestProjects.sampleProject(name))

    @Test
    fun `a crash during bak rotation leaves the previous good bak intact and read falls back`() {
        val dir = tmp.newFolder()
        val store = object : AtomicProjectStore(dir) {
            var injected = 0
            override fun onBackupRotating() {
                injected++
                // Simulates the crash: the process dies after the staging file is durable
                // but BEFORE the rename replaces the .bak.
                throw IOException("simulated crash before the .bak rename")
            }
        }
        val v1 = good("V1")
        store.write("p1", v1)   // first save: main = v1, bak = v1
        assertEquals(v1, store.read("p1"))

        // The second write's rotation "crashes": the write throws…
        val v2 = good("V2")
        try {
            store.write("p1", v2)
            throw AssertionError("Expected the injected rotation failure to propagate")
        } catch (expected: IOException) {
        }
        assertEquals(1, store.injected)

        // …and the PREVIOUS good .bak (v1) survived the failed rotation…
        assertEquals(v1, store.backupFile("p1").readText())
        // …the main file was never rotated away (still v1)…
        assertEquals(v1, store.projectFile("p1").readText())
        // …so read() serves the last good state from the main file…
        assertEquals(v1, store.read("p1"))
        // …and if the main file were ALSO lost (the full interrupted-save scenario), the
        // fallback still recovers v1 from the intact .bak.
        store.projectFile("p1").delete()
        assertEquals(v1, store.read("p1"))
        // No staging leftovers litter the directory.
        assertTrue(dir.listFiles { f -> f.name.endsWith(".tmp") }!!.isEmpty())
    }

    @Test
    fun `after a failed rotation the next successful write rotates correctly`() {
        val dir = tmp.newFolder()
        val store = object : AtomicProjectStore(dir) {
            var failFirst = true
            override fun onBackupRotating() {
                if (failFirst) {
                    failFirst = false
                    throw IOException("one-time crash")
                }
            }
        }
        val v1 = good("V1")
        val v2 = good("V2")
        val v3 = good("V3")
        store.write("p1", v1)
        try { store.write("p1", v2) } catch (expected: IOException) {}

        // The retry succeeds: main becomes v2, the .bak rotates to v1.
        store.write("p1", v2)
        assertEquals(v2, store.projectFile("p1").readText())
        assertEquals(v1, store.backupFile("p1").readText())

        // And the rotation keeps working afterwards (v3 in, v2 to the .bak).
        store.write("p1", v3)
        assertEquals(v3, store.projectFile("p1").readText())
        assertEquals(v2, store.backupFile("p1").readText())
        assertEquals(v3, store.read("p1"))
    }

    @Test
    fun `the bak tmp staging file never contains partial state visible under the bak name`() {
        val dir = tmp.newFolder()
        val store = AtomicProjectStore(dir)
        val v1 = good("V1")
        val v2 = good("V2")
        store.write("p1", v1)
        store.write("p1", v2)
        // After a successful rotation: exactly the project file and its .bak — no .bak.tmp.
        val names = dir.listFiles()!!.map { it.name }.sorted()
        assertEquals(listOf("p1.json", "p1.json.bak"), names)
        // The .bak is the complete previous main (v1), byte-for-byte.
        assertEquals(v1, store.backupFile("p1").readText())
    }

    @Test
    fun `read falls back to the bak when the main is corrupt after an interrupted sequence`() {
        val dir = tmp.newFolder()
        val store = AtomicProjectStore(dir)
        val v1 = good("V1")
        store.write("p1", v1)
        store.write("p1", good("V2"))
        // Simulate the crash the rotation protects against: the main file is corrupted
        // AFTER a good rotation (the old in-place copy could ALSO corrupt the .bak here —
        // the staged rotation cannot).
        store.projectFile("p1").writeText("{ torn mid-write")
        val recovered = store.read("p1")
        assertEquals("the intact .bak (v1) is the fallback", v1, recovered)
    }
}
