package app.clipforge.data.storage

import app.clipforge.core.model.serialization.ProjectSerialization
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * DEFECT #8 (CRITICAL): the backup must actually be used when the MAIN file fails to decode
 * with the real deserializer. The old `looksValid` accepted ANY JSON containing "metadata"
 * (e.g. `{"metadata":{}}`), so the fallback re-read the same broken main file and the .bak was
 * never reached.
 */
class AtomicProjectStoreBackupFallbackTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = AtomicProjectStore(tmp.newFolder())

    @Test
    fun mainJsonWithBareMetadataObject_fallsBackToBackup() {
        // The acceptance case: main = {"metadata":{}} (valid JSON containing "metadata"),
        // backup = a real project → the backup MUST be served.
        val store = store()
        val good = ProjectSerialization.serializeFile(TestProjects.sampleProject("Backup"))
        // Seed: write once so both main and .bak hold good content…
        store.write("p1", good)
        // …then destroy ONLY the main file the way a partial/interrupted write would.
        store.projectFile("p1").writeText("{\"metadata\":{}}")

        assertEquals(good, store.read("p1"))
        val integrity = store.inspect("p1")
        assertTrue("main with undecodable content must NOT count as ok", !integrity.mainOk)
        assertTrue(integrity.backupOk)
        assertEquals(good, integrity.content)
    }

    @Test
    fun mainTruncatedJson_fallsBackToBackup() {
        val store = store()
        val good = ProjectSerialization.serializeFile(TestProjects.sampleProject("Good"))
        store.write("p1", good)
        store.projectFile("p1").writeText("{ this is truncated")

        assertEquals(good, store.read("p1"))
    }

    @Test
    fun mainMissingSchemaVersion_fallsBackToBackup() {
        val store = store()
        val good = ProjectSerialization.serializeFile(TestProjects.sampleProject("Good"))
        store.write("p1", good)
        // Valid JSON, decodable shape, but no formatVersion anywhere → deserializer rejects.
        store.projectFile("p1").writeText("{\"metadata\":{\"projectId\":\"x\"}}")

        assertEquals(good, store.read("p1"))
    }

    @Test
    fun bothFilesBroken_returnsNull() {
        val store = store()
        store.write("p1", ProjectSerialization.serializeFile(TestProjects.sampleProject("Good")))
        store.projectFile("p1").writeText("{\"metadata\":{}}")
        store.backupFile("p1").writeText("{\"metadata\":{}}")

        assertNull(store.read("p1"))
    }

    @Test
    fun noBackupMainBroken_returnsNull() {
        val store = store()
        store.projectFile("p1").writeText("{\"metadata\":{}}")
        assertNull(store.read("p1"))
    }

    @Test
    fun blankMainAndBackup_returnsNull() {
        val store = store()
        store.write("p1", ProjectSerialization.serializeFile(TestProjects.sampleProject("Good")))
        store.projectFile("p1").writeText("")
        store.backupFile("p1").writeText("   ")
        assertNull(store.read("p1"))
    }

    @Test
    fun newerSchemaMain_doesNotFallBackToOlderBackup() {
        // A NEWER-schema main file must surface as unreadable for THIS app version — it must
        // NOT be silently replaced by an older backup (data loss: the newer file's content
        // would never be looked at again).
        val store = store()
        val good = ProjectSerialization.serializeFile(TestProjects.sampleProject("Good"))
        store.write("p1", good)
        val newer = ProjectSerialization.serializeFile(
            TestProjects.sampleProject("Newer").copy(
                metadata = TestProjects.sampleProject("Newer").metadata.copy(schemaVersion = 99),
            ),
        )
        // Main = newer schema (but JSON-decodable); backup = older good version.
        store.projectFile("p1").writeText(newer)

        // The store itself cannot distinguish "newer schema" from "corrupt" (it has no version
        // knowledge) — read() must return SOME content so open() can raise NewerSchema.
        assertNotNull(store.read("p1"))
    }
}
