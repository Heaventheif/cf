package app.clipforge.feature.editor

import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.command.CompositeCommand
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.command.RemoveClipCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.serialization.TestProjects
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Controller fixes of this round:
 *
 *  5. PiP import (video, image and Media-Bin re-insert) lands as ONE undo entry — a
 *     CompositeCommand(add + SetTransform), not two separate commands.
 *  6. freezeFrameAtPlayhead() re-checks the target AFTER the (slow) extraction: a clip gone
 *     or a track locked mid-extract deletes the JPEG (no orphan) and never runs the command.
 */
@RunWith(RobolectricTestRunner::class)
class ControllerRoundFixesTest {

    private val dispatcher = UnconfinedTestDispatcher()

    /** Every coroutine scope a harness (or an importer) owns — cancelled in tearDown. */
    private val harnessScopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        harnessScopes.forEach { it.cancel() }
    }

    // ───────────────────── Fakes ─────────────────────

    /**
     * Fake extractor (the seam FreezeFrameExtractor opens for tests): "extracts" by writing a
     * real JPEG to [outFile] — exactly the contract the cleanup code depends on (a non-null
     * return implies the file exists). [midExtraction] runs INSIDE the extraction, after the
     * file was written — the hook that simulates the world changing while the real decoder
     * works (the exact race the cleanup closes).
     */
    private class FakeFreezeExtractor(
        context: android.content.Context,
        var midExtraction: () -> Unit = {},
    ) : app.clipforge.media.rendering.gl.FreezeFrameExtractor(context) {

        var extractions = 0
        var failExtraction = false

        override suspend fun extractToJpeg(
            spec: app.clipforge.media.preview.core.ClipSpec,
            timelineUs: Long,
            rotationDegrees: Int,
            maxLongSidePx: Int,
            imageId: String,
            displayName: String,
            outFile: File,
        ): app.clipforge.core.model.project.ImageSource? {
            extractions++
            if (failExtraction) return null
            outFile.parentFile?.mkdirs()
            outFile.writeText("fake-jpeg-bytes")
            midExtraction()   // the world changes while the (slow) real decoder would work
            return ImageSource(
                id = imageId, uri = android.net.Uri.fromFile(outFile).toString(),
                displayName = displayName, width = 100, height = 100, mimeType = "image/jpeg",
            )
        }
    }

    /** The interaction controller harness: only the seams freezeFrameAtPlayhead touches. */
    private inner class Harness(
        project: EditorProject,
        freezeDir: File,
        selected: app.clipforge.core.model.project.Clip? = null,
    ) {
        val session = EditingSession(project)
        val commands = mutableListOf<EditingCommand>()
        val state = MutableStateFlow(UiState())
        val selectedIds = mutableListOf<String?>()
        val freeze = FakeFreezeExtractor(ApplicationProvider.getApplicationContext())
        private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        private val env = object : EditorContext by editorContextForTest(ctx) {
            override fun importedMediaDir(projectId: String): File = freezeDir
        }
        val controller = TimelineInteractionController(
            session = TestEditorSession.of(session),
            env = env,
            freezeFrame = freeze,
            scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher()).also { harnessScopes += it },
            state = state,
            inspector = TimelineSelectionInspector(),
            edits = FakeEditCommands { cmd -> commands.add(cmd); session.apply(cmd) },
            selection = FakeSelectionAccess(clip = { selected }, onSelect = { selectedIds.add(it) }),
            playback = FakePlaybackAccess(
                positionUs = { state.value.positionUs },
                frameDuration = { 33_333L },
            ),
        )
    }

    private fun newHarness(): Harness {
        val dir = File(
            ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir,
            "freeze-test-${System.nanoTime()}",
        )
        return Harness(TestProjects.sampleProject(), dir)
    }

    // ───────────────────── 5. PiP import: ONE undo entry ─────────────────────

    @Test
    fun `media-bin PiP re-insert yields exactly one undo entry`() = runTest(dispatcher) {
        val base = TestProjects.sampleProject()
        val project = base.copy(
            mediaSources = base.mediaSources.copy(
                images = listOf(
                    ImageSource(
                        id = "img-1", uri = "content://media/external/images/9",
                        displayName = "photo.jpg", width = 4000, height = 3000,
                    ),
                ),
            ),
        )
        val dir = File(
            ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir,
            "pip-test-${System.nanoTime()}",
        )
        val h = Harness(project, dir)
        val importer = MediaImportController(
            env = editorContextForTest(ApplicationProvider.getApplicationContext()),
            session = TestEditorSession.of(h.session),
            scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher()).also { harnessScopes += it },
            state = h.state,
            projectId = { project.metadata.projectId },
            edits = FakeEditCommands { cmd -> h.commands.add(cmd); h.session.apply(cmd) },
            selection = FakeSelectionAccess(),
            playback = FakePlaybackAccess(positionUs = { h.state.value.positionUs }),
        )

        importer.insertFromMediaBinAsPip(
            MediaBinEntry("src-1", "sample.mp4", "video", "content://video/1"),
        )

        // ONE command dispatched…
        assertEquals(1, h.commands.size)
        // …and it is the composite (add + transform), so ONE undo removes the whole PiP.
        val cmd = h.commands.single()
        assertTrue("PiP import must be one CompositeCommand, got ${cmd::class.simpleName}", cmd is CompositeCommand)
        val inner = (cmd as CompositeCommand).commands
        assertEquals(2, inner.size)
        assertTrue(inner[0] is app.clipforge.core.model.command.AddVideoClipCommand)
        assertTrue(inner[1] is app.clipforge.core.model.command.SetTransformCommand)
        // ONE undo removes BOTH the clip and the transform (the track disappears with it).
        val tracksBefore = h.session.project.timeline.videoTracks.size
        h.session.undo()
        assertEquals(tracksBefore - 1, h.session.project.timeline.videoTracks.size)
    }

    // ───────────────────── 6. Freeze-frame cleanup ─────────────────────

    @Test
    fun `freeze frame with the clip deleted mid-extract deletes the orphan jpeg`() =
        runTest(dispatcher) {
            val h = newHarness()
            // Playhead inside the 10 s clip.
            h.state.value = h.state.value.copy(positionUs = 5_000_000L)

            // THE race, as one extraction: the clip is deleted WHILE the extraction runs
            // (the fake's mid-extraction hook, after the JPEG was already written). The
            // pre-check passed (the clip existed), so the extraction genuinely produced a
            // file — the POST-extraction re-check must then abort, run no command and
            // DELETE the JPEG.
            h.freeze.midExtraction = {
                h.session.apply(RemoveClipCommand("clip-1"))
            }
            h.controller.freezeFrameAtPlayhead()

            assertEquals("no command may run for a clip deleted mid-extract", 0, h.commands.size)
            assertEquals("the extraction ran (the pre-check passed)", 1, h.freeze.extractions)
            val leftover = orphanFreezeJpegs()
            assertTrue(
                "an orphan freeze JPEG survived a mid-extract clip deletion: $leftover",
                leftover.isEmpty(),
            )
        }

    @Test
    fun `freeze frame with the track locked mid-extract deletes the jpeg`() =
        runTest(dispatcher) {
            val h = newHarness()
            h.state.value = h.state.value.copy(positionUs = 5_000_000L)

            // The track is LOCKED while the extraction runs (after the pre-check passed and
            // after the JPEG was written): the post-extraction re-check must abort, run no
            // command and delete the JPEG — the same state a concurrent project reload that
            // lands a locked track would leave behind.
            h.freeze.midExtraction = { h.session.apply(LockTrackForTest("track-1")) }
            h.controller.freezeFrameAtPlayhead()

            assertEquals("no command may run when the track locked mid-extract", 0, h.commands.size)
            assertEquals("the extraction ran (the pre-check passed)", 1, h.freeze.extractions)
            assertTrue("no JPEG may survive", orphanFreezeJpegs().isEmpty())
        }

    @Test
    fun `freeze frame with a clip selected outside the playhead freezes the clip under it`() =
        runTest(dispatcher) {
            // Two clips on track-1; clip-1 (selected) ends at 4s, clip-2 starts at 4s.
            val base = TestProjects.sampleProject()
            val first = base.timeline.videoTracks[0].clips[0].copy(sourceOutUs = 4_000_000L)
            val second = first.copy(
                id = "clip-2", sourceInUs = 4_000_000L, sourceOutUs = 10_000_000L,
                timelineStartUs = 4_000_000L,
            )
            val project = base.copy(
                timeline = base.timeline.copy(
                    videoTracks = listOf(
                        base.timeline.videoTracks[0].copy(clips = listOf(first, second)),
                    ),
                ),
            )
            val dir = File(
                ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir,
                "freeze-test-${System.nanoTime()}",
            )
            val h = Harness(project, dir, selected = first)
            h.state.value = h.state.value.copy(positionUs = 6_000_000L)
            h.controller.freezeFrameAtPlayhead()

            val cmd = h.commands.singleOrNull()
            assertTrue("expected a FreezeFrameCommand, got ${h.commands.map { it::class.simpleName }}", cmd is app.clipforge.core.model.command.FreezeFrameCommand)
            assertEquals("clip-2", (cmd as app.clipforge.core.model.command.FreezeFrameCommand).clipId)
            assertEquals(6_000_000L, cmd.freezeAtTimelineUs)
        }

    @Test
    fun `freeze frame finds a PiP video clip on the second video track`() =
        runTest(dispatcher) {
            // Video 2 (a PiP track) holds the only clip under the playhead; track-1 is empty.
            val base = TestProjects.sampleProject()
            val pip = base.timeline.videoTracks[0].clips[0].copy(
                id = "pip-clip", trackId = "track-2", timelineStartUs = 0L,
            )
            val project = base.copy(
                timeline = base.timeline.copy(
                    videoTracks = listOf(
                        base.timeline.videoTracks[0].copy(clips = emptyList()),
                        base.timeline.videoTracks[0].copy(id = "track-2", clips = listOf(pip)),
                    ),
                ),
            )
            val dir = File(
                ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir,
                "freeze-test-${System.nanoTime()}",
            )
            val h = Harness(project, dir)
            h.state.value = h.state.value.copy(positionUs = 3_000_000L)
            h.controller.freezeFrameAtPlayhead()

            val cmd = h.commands.singleOrNull()
            assertTrue("expected a FreezeFrameCommand, got ${h.commands.map { it::class.simpleName }}", cmd is app.clipforge.core.model.command.FreezeFrameCommand)
            assertEquals("pip-clip", (cmd as app.clipforge.core.model.command.FreezeFrameCommand).clipId)
            assertEquals(3_000_000L, cmd.freezeAtTimelineUs)
        }

    /** Test command: locks one video track (a lock landing during an extraction). */
    private class LockTrackForTest(private val trackId: String) : EditingCommand {
        override val description = "lock $trackId (test)"
        private var before: EditorProject? = null

        override fun execute(project: EditorProject): EditorProject {
            before = project
            return project.copy(
                timeline = project.timeline.copy(
                    videoTracks = project.timeline.videoTracks.map {
                        if (it.id == trackId) it.copy(locked = true) else it
                    },
                ),
            )
        }

        override fun undo(project: EditorProject): EditorProject = before ?: project
    }

    /** Every freeze JPEG left under the fake freeze dirs (must be empty after cleanups). */
    private fun orphanFreezeJpegs(): List<File> =
        ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
            .listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("freeze-test-") }
            .flatMap { it.listFiles()?.toList() ?: emptyList() }
            .filter { it.isFile }
}
