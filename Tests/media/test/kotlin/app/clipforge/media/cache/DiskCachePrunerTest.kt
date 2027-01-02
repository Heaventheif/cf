package app.clipforge.media.cache

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * P3.15: the bounded disk-cache pruner shared by ThumbnailProvider (timeline-thumbs) and
 * WaveformProvider (waveforms) — LRU by lastModified, cap-enforcing, exception-free.
 */
class DiskCachePrunerTest {

    private fun tempDir(): File = java.nio.file.Files.createTempDirectory("prune-").toFile()

    private fun file(dir: File, name: String, bytes: Int, lastModified: Long): File {
        val f = File(dir, name)
        f.writeBytes(ByteArray(bytes))
        f.setLastModified(lastModified)
        return f
    }

    @Test
    fun `under the cap nothing is deleted`() {
        val dir = tempDir()
        file(dir, "a", 100, 1L)
        file(dir, "b", 100, 2L)
        assertEquals(0L, DiskCachePruner.prune(dir, maxTotalBytes = 1000))
        assertTrue(dir.listFiles()!!.size == 2)
    }

    @Test
    fun `over the cap the OLDEST files go first until the cap holds`() {
        val dir = tempDir()
        // 4 files × 100 bytes; cap 250 → the total must come DOWN to ≤ 250: TWO files go
        // (400 → 300 → 200), oldest first.
        file(dir, "oldest", 100, 1L)
        file(dir, "mid", 100, 2L)
        file(dir, "newer", 100, 3L)
        file(dir, "newest", 100, 4L)

        val freed = DiskCachePruner.prune(dir, maxTotalBytes = 250)

        assertEquals(200L, freed)
        assertFalse(File(dir, "oldest").exists())   // LRU: oldest first
        assertFalse(File(dir, "mid").exists())      // then the next-oldest
        assertTrue(File(dir, "newer").exists())
        assertTrue(File(dir, "newest").exists())
    }

    @Test
    fun `the just-written file is protected even when it is the eviction candidate`() {
        val dir = tempDir()
        val justWritten = file(dir, "protected-but-oldest", 100, 1L)
        file(dir, "mid", 100, 2L)
        file(dir, "new", 100, 3L)

        DiskCachePruner.prune(dir, maxTotalBytes = 150, protectedFile = justWritten)

        // The protected oldest SURVIVES; the OTHER files took the evictions (300 → 150 needs
        // both mid and new gone).
        assertTrue(justWritten.exists())
        assertFalse(File(dir, "mid").exists())
        assertFalse(File(dir, "new").exists())
    }

    @Test
    fun `a missing directory and empty directory are no-ops`() {
        assertEquals(0L, DiskCachePruner.prune(File("/nonexistent/nope")))
        assertEquals(0L, DiskCachePruner.prune(tempDir()))
    }

    @Test
    fun `the prune gate fires only every N-th write`() {
        // pruneEvery = 4: writes 1..3 skip, 4 fires, 5..7 skip, 8 fires.
        val firing = (1L..12L).filter { DiskCachePruner.shouldPrune(it, pruneEvery = 4) }
        assertEquals(listOf(4L, 8L, 12L), firing)
        // Degenerate config: never prunes.
        assertFalse(DiskCachePruner.shouldPrune(100L, pruneEvery = 0))
    }

    @Test
    fun `eviction brings the total at or below the cap even with a large single file`() {
        val dir = tempDir()
        file(dir, "huge", 900, 1L)
        file(dir, "small1", 50, 2L)
        file(dir, "small2", 50, 3L)

        // Cap 100: total 1000 → evict oldest-first: huge (900) alone satisfies the cap.
        val freed = DiskCachePruner.prune(dir, maxTotalBytes = 100)
        assertEquals(900L, freed)
        assertTrue(File(dir, "small1").exists())
        assertTrue(File(dir, "small2").exists())
        assertFalse(File(dir, "huge").exists())
    }
}
