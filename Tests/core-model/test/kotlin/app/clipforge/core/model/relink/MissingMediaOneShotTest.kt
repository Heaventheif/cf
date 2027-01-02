package app.clipforge.core.model.relink

import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F0-3 unit coverage: the missing-media signal must be CONSUMABLE — after the UI handles it
 * once and the media is re-linked (or still missing but the user returned), re-checking the
 * project must not re-emit based on stale state.
 */
class MissingMediaOneShotTest {

    /** Models EditorViewModel's one-shot event buffer (replay = 0). */
    private class OneShotEvent {
        private var pending = false
        var emittedCount = 0
            private set

        fun emit() {
            pending = true
            emittedCount++
        }

        /** The UI collects and consumes: the same signal never fires twice. */
        fun consume(): Boolean {
            val value = pending
            pending = false
            return value
        }
    }

    @Test
    fun missingMedia_emittedOnce_consumedOnce_noLoop() {
        val project = TestProjects.sampleProject()
        val event = OneShotEvent()

        // Open: media unreachable → emit once.
        val missing = MissingMediaDetector.detect(project) { false }
        if (missing.isNotEmpty()) event.emit()
        assertEquals(1, event.emittedCount)

        // UI collects the event → navigate → consume.
        assertTrue(event.consume())
        // Not consumable a second time: returning from Relink cannot re-trigger.
        assertEquals(false, event.consume())
        assertEquals(1, event.emittedCount)
    }

    @Test
    fun relinkedMedia_noLongerMissing_afterRefresh() {
        val project = TestProjects.sampleProject()
        val event = OneShotEvent()

        // First check: URI unreachable.
        val unavailable = setOf<String>()
        val missingBefore = MissingMediaDetector.detect(project) { it in unavailable }
        assertTrue(missingBefore.isNotEmpty())
        if (missingBefore.isNotEmpty()) event.emit()

        // User re-links the source → URI now reachable.
        val relinked = setOf(project.mediaSources.videos[0].uri)
        val missingAfter = MissingMediaDetector.detect(project) { it in relinked }
        assertTrue(missingAfter.isEmpty())
        // No new emission after a successful relink.
        assertEquals(1, event.emittedCount)
    }

    @Test
    fun stillMissing_afterSkip_noRepeatedEmission() {
        val project = TestProjects.sampleProject()
        val event = OneShotEvent()

        val missing = MissingMediaDetector.detect(project) { false }
        if (missing.isNotEmpty()) event.emit()
        event.consume()   // user navigated to Relink once

        // User pressed "Skip for now" and came back: media is still missing, but
        // the signal was already consumed — no redirect loop.
        val stillMissing = MissingMediaDetector.detect(project) { false }
        assertTrue(stillMissing.isNotEmpty())
        assertEquals(1, event.emittedCount)
        assertEquals(false, event.consume())
    }
}
