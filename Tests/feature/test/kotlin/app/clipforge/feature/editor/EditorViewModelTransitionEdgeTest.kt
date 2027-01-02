package app.clipforge.feature.editor

import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.media.monitor.ResourceMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * REGRESSION (transition edge mapping): the Transitions panel's segmented control used to
 * bind false→"Incoming" / true→"Outgoing", while EditorViewModel.setTransition and
 * SetTransitionCommand treat isIncoming=true as transitionInId — so tapping "Incoming"
 * wrote the OUT edge. These tests pin the ViewModel convention the panel now relies on:
 * choosing Incoming (isIncoming=true) writes transitionInId, choosing Outgoing
 * (isIncoming=false) writes transitionOutId, and selectedTransitionOnEdge reads back the
 * same edge it wrote (the chips must highlight the edge the user edited).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class EditorViewModelTransitionEdgeTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** viewModelScope outlives each test method — clear every VM BEFORE resetMain. */
    private val createdViewModels = mutableListOf<EditorViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        // viewModelScope jobs must be DEAD before resetMain() swaps the Main dispatcher
        // (a live collector using Main concurrently with resetMain throws).
        createdViewModels.forEach { it.clearForTest() }
        Dispatchers.resetMain()
        scope.cancel()
    }

    /** The real ViewModel against the fakes (Robolectric context for strings/timelines). */
    private fun viewModel(project: EditorProject): Pair<EditorViewModel, EditingSession> {
        val session = EditingSession(project)
        val vm = EditorViewModel(
            repository = FakeProjectRepository(session),
            preview = FakePreviewController(),
            resourceMonitor = ResourceMonitor(ApplicationProvider.getApplicationContext()),
            settings = FakeSettingsRepository(),
            env = editorContextForTest(ApplicationProvider.getApplicationContext()),
            textBounds = { _, _, _, _ -> null },
            freezeFrame = app.clipforge.media.rendering.gl.FreezeFrameExtractor(
                ApplicationProvider.getApplicationContext(),
            ),
            // Run the refresh Default hop on the test dispatcher: no real background thread
            // can outlive a test and touch Main during tearDown's resetMain().
            dispatchers = EditorDispatchers(io = dispatcher, default = dispatcher),
        )
        createdViewModels.add(vm)
        return vm to session
    }

    private fun selectedClip(session: EditingSession) =
        session.project.timeline.videoTracks[0].clips.first { it.id == "clip-1" }

    private fun waitForRefreshToLand(condition: () -> Boolean) {
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue("refresh never landed after draining the test dispatcher", condition())
    }

    // ───────────────────── The edge convention ─────────────────────

    @Test
    fun `choosing Incoming writes transitionInId and only that edge`() {
        val (vm, session) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")

        vm.setTransition("transition.fade", isIncoming = true)

        val clip = selectedClip(session)
        assertNotNull("Incoming must write transitionInId", clip.transitionInId)
        assertNull("Incoming must not touch the out edge", clip.transitionOutId)
        assertEquals("transition.fade", session.project.transitions.single().typeId)
    }

    @Test
    fun `choosing Outgoing writes transitionOutId and only that edge`() {
        val (vm, session) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")

        vm.setTransition("transition.dissolve", isIncoming = false)

        val clip = selectedClip(session)
        assertNotNull("Outgoing must write transitionOutId", clip.transitionOutId)
        assertNull("Outgoing must not touch the in edge", clip.transitionInId)
        assertEquals("transition.dissolve", session.project.transitions.single().typeId)
    }

    @Test
    fun `both edges coexist and selectedTransitionOnEdge reads the matching one`() {
        val (vm, session) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")
        vm.setTransition("transition.fade", isIncoming = true)
        vm.setTransition("transition.dissolve", isIncoming = false)

        val clip = selectedClip(session)
        assertTrue("each edge must carry its own transition", clip.transitionInId != clip.transitionOutId)
        // The chip highlight reads the SAME edge the user chose (old inverted panel
        // highlighted the opposite edge's transition).
        assertEquals("transition.fade", vm.selectedTransitionOnEdge(isIncoming = true)?.typeId)
        assertEquals("transition.dissolve", vm.selectedTransitionOnEdge(isIncoming = false)?.typeId)
    }

    @Test
    fun `undo and removal target the requested edge only`() {
        val (vm, session) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")
        vm.setTransition("transition.fade", isIncoming = true)
        vm.setTransition("transition.dissolve", isIncoming = false)

        vm.undo()   // undoes the OUT-edge write only
        assertNull(selectedClip(session).transitionOutId)
        assertNotNull("undo of the out edge must keep the in edge", selectedClip(session).transitionInId)

        vm.setTransition(null, isIncoming = true)   // removes the IN-edge transition
        assertNull(selectedClip(session).transitionInId)
        assertNull(selectedClip(session).transitionOutId)
        assertTrue(session.project.transitions.isEmpty())

        vm.undo()   // the removal is undone: fade is back on the IN edge
        assertEquals("transition.fade", vm.selectedTransitionOnEdge(isIncoming = true)?.typeId)
        assertNull(selectedClip(session).transitionOutId)
    }

    @Test
    fun `refreshed clip UI carries the per-edge transition flags (panel default input)`() {
        val (vm, _) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")
        vm.setTransition("transition.fade", isIncoming = true)
        waitForRefreshToLand {
            val c = vm.uiState.value.clips.firstOrNull { it.id == "clip-1" }
            c != null && c.hasTransitionIn && !c.hasTransitionOut
        }
        vm.setTransition("transition.dissolve", isIncoming = false)
        waitForRefreshToLand {
            val c = vm.uiState.value.clips.firstOrNull { it.id == "clip-1" }
            c != null && c.hasTransitionIn && c.hasTransitionOut
        }
    }
}
