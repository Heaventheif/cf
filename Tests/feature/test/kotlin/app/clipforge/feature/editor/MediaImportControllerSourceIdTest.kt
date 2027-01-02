package app.clipforge.feature.editor

import app.clipforge.core.model.command.AddImageClipCommand
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Source-id uniqueness of [MediaImportController]: the old
 * `src-<pid8>-<millis%100000>` scheme collided for imports inside the same 100k-millis window
 * (back-to-back inserts, concurrent pickers) — the second import silently replaced the first
 * source. The UUID scheme cannot collide; source references (clips → sourceRef) stay intact.
 *
 * Synchronization note: the controller receives the test dispatcher through its
 * `ioDispatcher` seam, so every import runs on the test scheduler and is drained with
 * `advanceUntilIdle()` — no sleeps or wall-clock waiting.
 */
@RunWith(RobolectricTestRunner::class)
class MediaImportControllerSourceIdTest {

    private val dispatcher = UnconfinedTestDispatcher()

    /** Captures every command's source + counts imports in flight for deterministic waiting. */
    private inner class Harness(project: EditorProject, context: android.content.Context) {
        val session = EditingSession(project)
        val commands = mutableListOf<EditingCommand>()
        val state = MutableStateFlow(UiState())
        val importer = MediaImportController(
            env = editorContextForTest(context),
            session = TestEditorSession.of(session),
            // Both the import coroutines and their probing I/O run on the test dispatcher.
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            state = state,
            projectId = { project.metadata.projectId },
            edits = FakeEditCommands { cmd -> commands.add(cmd); session.apply(cmd) },
            selection = FakeSelectionAccess(),
            playback = FakePlaybackAccess(positionUs = { state.value.positionUs }),
            ioDispatcher = dispatcher,
        )

        /** Runs one import to completion on the test dispatcher. */
        fun importImageSync(uri: android.net.Uri) {
            importer.importImage(uri)
            dispatcher.scheduler.advanceUntilIdle()
        }

        fun importAudioSync(uri: android.net.Uri) {
            importer.importAudio(uri)
            dispatcher.scheduler.advanceUntilIdle()
        }

        /** Launches two imports back to back, then drains the shared test dispatcher. */
        fun awaitBothImportsDone() {
            importer.importImage(android.net.Uri.parse("content://media/external/images/9"))
            importer.importImage(android.net.Uri.parse("content://media/external/images/9"))
            dispatcher.scheduler.advanceUntilIdle()
        }
    }

    private val stubContext = ApplicationProvider.getApplicationContext<android.content.Context>()

    /**
     * importImage reads the image's REAL dimensions through the ContentResolver
     * (BitmapFactory bounds + EXIF orientation), so the content URI must serve actual image
     * bytes. Robolectric's ShadowContentResolver only serves REGISTERED URIs — a SUPPLIER is
     * registered (not a single stream): every openInputStream gets a FRESH stream, so the
     * bounds read, the EXIF read and CONCURRENT imports never share one exhausted instance.
     * A 1×1 PNG suffices — the importer only needs width>0 && height>0 to accept the source
     * (its EXIF read is best-effort by design).
     */
    @org.junit.Before
    fun serveImageBytes() {
        val onePixelPng = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        )
        org.robolectric.Shadows.shadowOf(stubContext.contentResolver)
            .registerInputStreamSupplier(android.net.Uri.parse("content://media/external/images/9")) {
                java.io.ByteArrayInputStream(onePixelPng)
            }
    }

    private fun harness() = Harness(TestProjects.sampleProject(), stubContext)

    // --- The ID scheme itself ---

    @Test
    fun `two image imports in the same millisecond get distinct source ids`() = runTest(dispatcher) {
        val h = harness()
        // Same URI, back-to-back: the two probes resolve within one clock tick yet must
        // get distinct ids, otherwise the second AddImageClipCommand replaces the first
        // source.
        h.importImageSync(android.net.Uri.parse("content://media/external/images/9"))
        h.importImageSync(android.net.Uri.parse("content://media/external/images/9"))

        val adds = h.commands.filterIsInstance<AddImageClipCommand>()
        assertEquals(2, adds.size)
        val ids = adds.map { it.source.id }
        assertNotEquals("source ids must be unique for concurrent imports", ids[0], ids[1])

        // The UUID scheme: prefix + 36-char uuid (dashes lowercase-hex).
        ids.forEach { id ->
            assertTrue("id '$id' must keep the img- prefix", id.startsWith("img-"))
            assertEquals(
                "id '$id' must carry a full UUID after the prefix",
                36,
                id.removePrefix("img-").length,
            )
        }
        // BOTH sources live in the project (no silent replacement).
        assertEquals(2, h.session.project.mediaSources.images.map { it.id }.distinct().size)
    }

    @Test
    fun `image source references stay intact after two imports`() = runTest(dispatcher) {
        val h = harness()
        h.importImageSync(android.net.Uri.parse("content://media/external/images/9"))
        h.importImageSync(android.net.Uri.parse("content://media/external/images/9"))

        val imageIds = h.session.project.mediaSources.images.map { it.id }.toSet()
        // Image clips land on the video tracks; the sample project's own src-1 clip is excluded.
        val imageClipRefs = h.session.project.timeline.videoTracks
            .flatMap { it.clips }
            .filter { it.sourceRef != "src-1" }
            .map { it.sourceRef }
        // Every placed image clip's sourceRef points at a REAL imported source.
        assertTrue(imageClipRefs.all { it in imageIds })
        assertEquals(2, imageClipRefs.size)
    }

    @Test
    fun `media bin reinsert uses the recorded id untouched`() = runTest(dispatcher) {
        val h = harness()
        h.importImageSync(android.net.Uri.parse("content://media/external/images/9"))
        val importedId = h.session.project.mediaSources.images.single().id

        // Re-insert from the bin: the entry's sourceId IS the imported id.
        h.importer.insertFromMediaBin(
            MediaBinEntry(importedId, "image", "image", "content://media/external/images/9"),
        )

        // Free placement mode (null) issues the PLAIN AddImageClipCommand.
        val reinsert = h.commands.filterIsInstance<AddImageClipCommand>().last()
        assertEquals(importedId, reinsert.source.id)
        // Same source object → NO duplicate entry in the project.
        assertEquals(1, h.session.project.mediaSources.images.size)
    }

    // --- Audio import refusal ---

    @Test
    fun `audio import is refused without a command when probing fails`() =
        runTest(dispatcher) {
            val h = harness()
            val sourcesBefore = h.session.project.mediaSources
            h.importAudioSync(android.net.Uri.parse("content://media/external/audio/5"))
            // Robolectric's MediaExtractor/MediaMetadataRetriever cannot open the content URI
            // (no stream is registered for it): probing fails and the import is REFUSED — no
            // command, no new source, no crash. (The old body hedged with
            // `if (commands were issued) …` and therefore also passed when the import SUCCEEDED.)
            assertEquals("a failed audio probe must not dispatch a command", 0, h.commands.size)
            assertEquals("a failed audio probe must not add a source", sourcesBefore, h.session.project.mediaSources)
        }

    // --- Concurrent imports ---

    @Test
    fun `simultaneous imports never share an id`() = runTest(dispatcher) {
        val h = harness()
        // Launch TWO imports without awaiting in between — the concurrent-import shape.
        h.awaitBothImportsDone()
        val ids = h.commands.filterIsInstance<AddImageClipCommand>().map { it.source.id }
        assertEquals(2, ids.size)
        assertEquals("concurrent imports must never share an id", 2, ids.distinct().size)
    }
}
