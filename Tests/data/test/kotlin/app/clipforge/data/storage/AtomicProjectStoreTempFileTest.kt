package app.clipforge.data.storage

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ClipForge 3.2 Phase 1: temp files of writes interrupted by process death are swept, live ones
 * kept.
 */
class AtomicProjectStoreTempFileTest {

    private fun tempDir(): File = createTempDir(prefix = "clipforge-store-")

    @Test
    fun `stale temp files are removed and everything else is kept`() {
        val dir = tempDir()
        try {
            val store = AtomicProjectStore(dir)
            val now = System.currentTimeMillis()
            val staleWrite =
                File(dir, "p1-1234567890.tmp").apply {
                    writeText("x")
                    setLastModified(now - 2 * 3_600_000L)
                }
            val staleBackup =
                File(dir, "p1.json.bak.tmp").apply {
                    writeText("x")
                    setLastModified(0L)
                }
            val fresh = File(dir, "p2-9876543210.tmp").apply { writeText("x") }
            val main = File(dir, "p3.json").apply { writeText("{}") }
            val backup = File(dir, "p3.json.bak").apply { writeText("{}") }

            store.purgeStaleTempFiles()

            assertFalse(staleWrite.exists())
            assertFalse(staleBackup.exists())
            assertTrue(fresh.exists())
            assertTrue(main.exists())
            assertTrue(backup.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the age limit decides what counts as stale`() {
        val dir = tempDir()
        try {
            val store = AtomicProjectStore(dir)
            val file =
                File(dir, "p1-1.tmp").apply {
                    writeText("x")
                    setLastModified(1_000_000L)
                }
            store.purgeStaleTempFiles(olderThanMs = 10_000, now = 1_005_000L)
            assertTrue("five seconds old is not stale for a ten-second limit", file.exists())
            store.purgeStaleTempFiles(olderThanMs = 10_000, now = 1_011_000L)
            assertFalse(file.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a store directory without temp files is left alone`() {
        val dir = tempDir()
        try {
            val before = dir.listFiles()!!.map { it.name }.toSet()
            AtomicProjectStore(dir).purgeStaleTempFiles()
            assertTrue(before == dir.listFiles()!!.map { it.name }.toSet())
        } finally {
            dir.deleteRecursively()
        }
    }
}
