package app.clipforge.feature.editor

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.ui.theme.ClipForgeTheme
import app.clipforge.feature.editor.panels.TransitionsPanel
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * REGRESSION (transition edge mapping): drives the REAL [TransitionsPanel] — the segmented
 * control's labels are bound to the ViewModel's isIncoming convention. The old panel bound
 * false→"Incoming" / true→"Outgoing" while setTransition treats isIncoming=true as
 * transitionInId, so tapping "Incoming" silently wrote the OUT edge. These tests click the
 * real labels and assert which edge each choice writes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class TransitionsPanelEdgeMappingTest {

    @get:Rule
    val compose = createComposeRule()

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
            dispatchers = EditorDispatchers(io = dispatcher, default = dispatcher),
        )
        createdViewModels.add(vm)
        return vm to session
    }

    private fun hostPanel(vm: EditorViewModel) {
        compose.setContent {
            ClipForgeTheme {
                val uiState by vm.uiState.collectAsState()
                TransitionsPanel(uiState, vm)
            }
        }
    }

    private fun clipOf(session: EditingSession) =
        session.project.timeline.videoTracks[0].clips.first { it.id == "clip-1" }

    private fun waitForRefreshToLand(condition: () -> Boolean) {
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue("refresh never landed after draining the test dispatcher", condition())
    }

    // ───────────────────── Label → edge binding ─────────────────────

    @Test
    fun `choosing Incoming then a transition writes transitionInId`() {
        val (vm, session) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")
        hostPanel(vm)

        compose.onNodeWithText("Incoming").performClick()
        compose.onNodeWithText("Transition").performClick()
        compose.onNodeWithText("Fade").performClick()

        val clip = clipOf(session)
        assertNotNull("tapping Incoming must write transitionInId", clip.transitionInId)
        assertNull("tapping Incoming must not write transitionOutId", clip.transitionOutId)
        assertEquals("transition.fade", session.project.transitions.last().typeId)
    }

    @Test
    fun `choosing Outgoing then a transition writes transitionOutId`() {
        val (vm, session) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")
        hostPanel(vm)

        compose.onNodeWithText("Outgoing").performClick()
        compose.onNodeWithText("Transition").performClick()
        compose.onNodeWithText("Fade").performClick()

        val clip = clipOf(session)
        assertNotNull("tapping Outgoing must write transitionOutId", clip.transitionOutId)
        assertNull("tapping Outgoing must not write transitionInId", clip.transitionInId)
        assertEquals("transition.fade", session.project.transitions.last().typeId)
    }

    @Test
    fun `default edge follows the clip's existing in-edge transition`() {
        val (vm, session) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")
        vm.setTransition("transition.fade", isIncoming = true)
        // The refreshed ClipUi flags (hasTransitionIn) feed the panel's default selection —
        // wait until they land BEFORE hosting the panel.
        waitForRefreshToLand {
            vm.uiState.value.clips.firstOrNull { it.id == "clip-1" }?.hasTransitionIn == true
        }
        hostPanel(vm)

        // No segmented-control tap: the panel must already sit on the IN edge, so the chip
        // replaces the existing fade instead of opening an out-edge transition.
        compose.onNodeWithText("Transition").performClick()
        compose.onNodeWithText("Dissolve").performClick()

        val clip = clipOf(session)
        assertNotNull(clip.transitionInId)
        assertNull(clip.transitionOutId)
        assertEquals(
            "transition.dissolve",
            session.project.transitions.first { it.id == clip.transitionInId }.typeId,
        )
    }
}
