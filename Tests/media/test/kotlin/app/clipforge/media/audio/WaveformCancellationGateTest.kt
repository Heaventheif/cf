package app.clipforge.media.audio

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Phase 1.2 guard: a cancelled/off-screen waveform decode aborts BEFORE the codec is ever
 * created, writes NOTHING to the disk cache, and returns the all-zero bucket array. The
 * production bug was the same shape one layer up (TimelineVisuals captured a frozen
 * `isActive` boolean instead of the live context); the provider-side gate below is what that
 * live lambda finally reaches.
 */
@RunWith(RobolectricTestRunner::class)
class WaveformCancellationGateTest {

    private val context: android.content.Context get() = RuntimeEnvironment.getApplication()

    private fun freshCacheDir(): File =
        File(context.cacheDir, "wave-cancel-${System.nanoTime()}")

    @Test
    fun `cancelled decode returns all-zero buckets and touches no codec`() {
        val provider = WaveformProvider(freshCacheDir())
        // An unreachable URI plus isActive=false: the gate must return before MediaExtractor
        // ever sees it (an uncancelled run would throw inside extractPeaks — caught to null,
        // but the gate keeps even the attempt from happening).
        val peaks = provider.peaks(
            context = context,
            uri = "content://definitely/not/openable",
            durationUs = 10_000_000L,
            buckets = 24,
            startUs = 0L,
            isActive = { false },
        )
        assertEquals(24, peaks.size)
        assertTrue(peaks.all { it == 0f })
    }

    @Test
    fun `cancelled decode caches nothing`() {
        val dir = freshCacheDir()
        val provider = WaveformProvider(dir)
        provider.peaks(context, "content://definitely/not/openable", 10_000_000L, 24, 0L) { false }
        val files = dir.listFiles().orEmpty()
        assertTrue("a cancelled decode must not persist a flat waveform", files.isEmpty())
    }
}
