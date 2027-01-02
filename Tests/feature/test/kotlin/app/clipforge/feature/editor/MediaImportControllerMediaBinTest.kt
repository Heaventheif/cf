package app.clipforge.feature.editor

import app.clipforge.core.model.command.AddVideoClipCommand
import app.clipforge.core.model.command.CompositeCommand
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.command.AddAudioClipCommand
import app.clipforge.core.model.command.InsertAtPlayheadCommand
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.serialization.TestProjects
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Media-Bin re-insert logic of [MediaImportController] — the only importer surface that is pure
 * state-machine code (no ContentResolver / probing), so every test here is deterministic. The
 * class still runs under Robolectric because the controller stores an Android Context.
 */
@RunWith(RobolectricTestRunner::class)
class MediaImportControllerMediaBinTest {

    private val dispatcher = UnconfinedTestDispatcher()

    /** Every coroutine scope a harness owns — cancelled in tearDown so no collector outlives a test. */
    private val harnessScopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        harnessScopes.forEach { it.cancel() }
    }

    /** A project with one video, one image and one audio source pre-imported. */
    private fun projectWithBin(): EditorProject {
        val base = TestProjects.sampleProject()
        return base.copy(
            mediaSources = base.mediaSources.copy(
                videos = base.mediaSources.videos + listOf(base.mediaSources.videos.first()),
                images = listOf(
                    ImageSource(
                        id = "img-1", uri = "content://media/external/images/9",
                        displayName = "photo.jpg", width = 4000, height = 3000,
                    ),
                ),
                audio = listOf(
                    AudioSource(
                        id = "aud-1", uri = "content://media/external/audio/5",
                        displayName = "voice.m4a", durationUs = 4_000_000L,
                    ),
                ),
            ),
        )
    }

    private inner class Harness(project: EditorProject, context: android.content.Context) {
        val session = EditingSession(project)
        val commands = mutableListOf<EditingCommand>()
        val state = MutableStateFlow(UiState())
        val selected = mutableListOf<String>()
        val importer = MediaImportController(
            env = editorContextForTest(context),
            session = TestEditorSession.of(session),
            scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher()).also { harnessScopes += it },
            state = state,
            projectId = { project.metadata.projectId },
            edits = FakeEditCommands { cmd -> commands.add(cmd); session.apply(cmd) },
            selection = FakeSelectionAccess(
                onSelect = { id ->
                    id?.let { selected.add(it) }
                    state.value = state.value.copy(selectedClipId = id)
                },
            ),
            playback = FakePlaybackAccess(positionUs = { state.value.positionUs }),
        )
    }

    // Robolectric supplies a working Context (the importer stores one; the
    // media-bin path never touches the ContentResolver).
    private val stubContext = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun harness(project: EditorProject) = Harness(project, stubContext)

    @Test
    fun insertModeWrapsAddAndShiftInOneComposite() = runTest(dispatcher) {
        val h = harness(projectWithBin())
        h.state.value = h.state.value.copy(insertionMode = "insert")

        h.importer.insertFromMediaBin(
            MediaBinEntry("src-1", "sample.mp4", "video", "uri")
        )

        assertEquals(1, h.commands.size)
        // DEFECT #1: insert is ONE undoable InsertAtPlayheadCommand (split straddler +
        // shift later clips + add), not the old add-then-shift composite that moved the
        // newly added clip too.
        val cmd = h.commands.single()
        assertTrue("insert must be ONE insert command", cmd is InsertAtPlayheadCommand)
        // One history entry — a single undo removes the whole insertion.
        assertTrue(h.session.canUndo)
        h.session.undo()
        assertFalse(h.session.canUndo)
        // M22: the media-bin path no longer calls onImported (EditorViewModel.editCommand already
        // refreshed the preview/undo state); the undo above restored the original single clip.
        assertEquals(1, h.session.project.timeline.videoTracks.flatMap { it.clips }.size)
    }

    @Test
    fun insertModeSplitsStraddlingClipOnTheTargetTrack() = runTest(dispatcher) {
        // DEFECT #1 acceptance: inserting 10 s at t=5 s into the 10 s clip-1 yields
        // [0,5] head, new [5,15], tail [15,20] — one undo restores the original.
        val h = harness(projectWithBin())
        h.state.value = h.state.value.copy(insertionMode = "insert", positionUs = 5_000_000L)

        h.importer.insertFromMediaBin(
            MediaBinEntry("src-1", "sample.mp4", "video", "uri")
        )

        val clips = h.session.project.timeline.videoTracks[0].clips.sortedBy { it.timelineStartUs }
        assertEquals(3, clips.size)
        // [0,5] the original head
        assertEquals(0L, clips[0].timelineStartUs)
        assertEquals("clip-1", clips[0].id)
        // [5,15] the NEW clip (10 s source inserted at 5 s)
        assertEquals(5_000_000L, clips[1].timelineStartUs)
        assertNotEquals("clip-1", clips[1].id)
        // [15,20] the tail: right half of clip-1 shifted right by 10 s
        assertEquals(15_000_000L, clips[2].timelineStartUs)
        assertEquals(5_000_000L, clips[2].durationOnTimelineUs)
        // No same-track overlap: head ends exactly where the new clip starts; the tail
        // starts exactly where the new clip ends.
        assertEquals(5_000_000L, clips[0].timelineStartUs + clips[0].durationOnTimelineUs)
        assertEquals(15_000_000L, clips[1].timelineStartUs + clips[1].durationOnTimelineUs)
        // ONE undo step restores the exact original timeline.
        val before = projectWithBin()
        h.session.undo()
        assertEquals(before.timeline, h.session.project.timeline)
    }

    @Test
    fun insertModeSelectsTheNewlyInsertedClip() = runTest(dispatcher) {
        val h = harness(projectWithBin())
        h.state.value = h.state.value.copy(insertionMode = "insert")

        h.importer.insertFromMediaBin(
            MediaBinEntry("src-1", "sample.mp4", "video", "uri")
        )

        // The inserted clip is selected right away (its id comes from the command).
        val insertedId = h.state.value.selectedClipId
        assertNotNull(insertedId)
        // Selection must go through the ViewModel callback (it bumps the selection generation).
        assertEquals(listOf(insertedId), h.selected)
        assertTrue(
            h.session.project.timeline.videoTracks[0].clips.any { it.id == insertedId },
        )
    }

    @Test
    fun overwriteModeClearsRangeThenAdds() = runTest(dispatcher) {
        val h = harness(projectWithBin())
        h.state.value = h.state.value.copy(insertionMode = "overwrite")

        h.importer.insertFromMediaBin(
            MediaBinEntry("img-1", "photo.jpg", "image", "uri")
        )

        assertEquals(1, h.commands.size)
        assertTrue(h.commands.single() is CompositeCommand)
        // The image really landed on the main video track.
        assertTrue(
            h.session.project.timeline.videoTracks.any { track ->
                track.clips.any { it.sourceRef == "img-1" }
            },
        )
    }

    @Test
    fun freePlacementIssuesPlainAdd() = runTest(dispatcher) {
        val h = harness(projectWithBin())
        h.state.value = h.state.value.copy(insertionMode = null)

        h.importer.insertFromMediaBin(
            MediaBinEntry("aud-1", "voice.m4a", "audio", "uri")
        )

        assertEquals(1, h.commands.size)
        assertTrue(h.commands.single() is AddAudioClipCommand)
        assertTrue(h.session.project.timeline.audioTracks.isNotEmpty())
    }

    @Test
    fun unknownSourceIsANoop() = runTest(dispatcher) {
        val h = harness(projectWithBin())

        h.importer.insertFromMediaBin(
            MediaBinEntry("missing", "ghost", "video", "uri")
        )

        assertTrue("no command for an unknown source", h.commands.isEmpty())
        assertFalse(h.session.canUndo)
    }

    @Test
    fun pipReinsertCreatesOwnTrackWithStandardTransform() = runTest(dispatcher) {
        val h = harness(projectWithBin())

        h.importer.insertFromMediaBinAsPip(
            MediaBinEntry("src-1", "sample.mp4", "video", "uri")
        )

        // ONE undo entry: CompositeCommand(AddVideoClipCommand + SetTransformCommand) — the
        // add and the standard PiP transform land together (a single undo removes both).
        assertEquals(1, h.commands.size)
        val cmd = h.commands.single()
        assertTrue(cmd is CompositeCommand)
        val inner = (cmd as CompositeCommand).commands
        assertEquals(2, inner.size)
        assertTrue(inner[0] is AddVideoClipCommand)
        assertTrue(inner[1] is app.clipforge.core.model.command.SetTransformCommand)

        val pipTrack = h.session.project.timeline.videoTracks
            .firstOrNull { it.id.startsWith("pip-") }
        assertNotNull("the clip must live on its OWN pip- track", pipTrack)
        val clip = pipTrack!!.clips.single()
        assertEquals(0.45f, clip.transform.scale)
        assertEquals(0.74f, clip.transform.positionX)
        assertEquals(0.26f, clip.transform.positionY)

        // ONE undo removes the whole PiP (clip + track + transform).
        h.session.undo()
        assertNull("a single undo removes the PiP track", h.session.project.timeline.videoTracks.firstOrNull { it.id.startsWith("pip-") })
    }

    @Test
    fun pipAudioIsRejected() = runTest(dispatcher) {
        val h = harness(projectWithBin())

        h.importer.insertFromMediaBinAsPip(
            MediaBinEntry("aud-1", "voice.m4a", "audio", "uri")
        )

        assertTrue("audio has no picture-in-picture", h.commands.isEmpty())
    }
}
