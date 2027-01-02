package app.clipforge.media.preview

import app.clipforge.media.preview.core.ClipSpec
import app.clipforge.media.preview.core.PreviewTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Phase 6: PreviewDecoderPool is render-thread confined and owns the pending-latch /
 * teardown bookkeeping that moved out of GlPreviewController.
 */
@RunWith(RobolectricTestRunner::class)
class PreviewDecoderPoolTest {

    private fun pool(
        renderThread: Boolean = true,
    ): PreviewDecoderPool = PreviewDecoderPool(
        appContext = RuntimeEnvironment.getApplication(),
        isRenderThread = { renderThread },
        postToRenderThread = { it() },
        orchestrator = { null },
        releaseVideoSourceLater = {},
        onError = { },
        onFailureHandled = { },
    )

    @Test
    fun `off-render-thread calls are rejected explicitly`() {
        val pool = pool(renderThread = false)
        var threw = false
        try {
            pool.snapshot()
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue("snapshot off the render thread must fail loudly", threw)
    }

    @Test
    fun `pending latch and teardown bookkeeping are isolated from decoder state`() {
        val pool = pool()
        val clip = ClipSpec("clip-1", "file-key", 0, 0L, 1_000_000L, 0L, 1_000_000L)
        val timeline = PreviewTimeline(listOf(clip))
        assertTrue("with no decoder the layer is not blocking start", pool.firstFramesReady(0L, timeline))
        assertFalse(pool.isBlockedOrRefused(clip.id))

        pool.addPendingLatch(clip.id)
        assertEquals(listOf(clip.id), pool.pendingLatchIds())
        pool.clearPendingLatch(clip.id)
        assertTrue(pool.pendingLatchIds().isEmpty())

        pool.addPendingLatch(clip.id)
        val gone = pool.takeAllForTeardown()
        assertTrue(gone.isEmpty())
        assertTrue("teardown clears pending latch ids", pool.pendingLatchIds().isEmpty())

        val snapshot = pool.snapshot()
        assertEquals(0, snapshot.count)
        assertTrue(snapshot.entries.isEmpty())
        assertTrue(snapshot.blocked.isEmpty())
        assertTrue(snapshot.failures.isEmpty())
        assertTrue(snapshot.refused.isEmpty())
    }
}
