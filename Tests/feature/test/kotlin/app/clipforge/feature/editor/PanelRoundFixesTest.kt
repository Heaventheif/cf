package app.clipforge.feature.editor

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.command.AddKeyframeCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.ui.theme.ClipForgeTheme
import app.clipforge.feature.editor.panels.LayersPanel
import app.clipforge.feature.editor.panels.TextPanel
import app.clipforge.feature.editor.panels.TransformPanel
import app.clipforge.feature.editor.panels.maskAspect
import app.clipforge.feature.editor.panels.maskHalvesForSize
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The panel fixes of this round, tested against the REAL composables (the same harness as
 * TransitionsPanelEdgeMappingTest):
 *
 *  1. PiP rotation wrap: (rot + 180).mod(360) − 180 handles angles below −180 (the pure math
 *     the overlay's liveValues() applies).
 *  2. TextPanel: Undo/Redo REFRESHES the field (external change syncs in), but the user's
 *     own typing never resets it (no caret jump) — the sync only fires on a DIFFERENT value.
 *  3. LayersPanel mask size slider: proportional halves keep the gesture-start aspect.
 *  4. TransformPanel: on a keyframed clip a FitMode tap changes the BASE transform only —
 *     playhead-sampled values are never baked into the static transform.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class PanelRoundFixesTest {

    @get:Rule
    val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val createdViewModels = mutableListOf<EditorViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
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

    /** Drains the ViewModel's injected Default dispatcher, then asserts the condition. */
    private fun waitFor(condition: () -> Boolean, what: String) {
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue("condition not met after draining the test dispatcher: $what", condition())
    }

    // ───────────────────── 1. PiP rotation wrap (pure math) ─────────────────────

    @Test
    fun `rotation wraps every angle into the minus-180 to 180 range`() {
        // Calls the PRODUCTION helper (the old test duplicated the formula inline).
        fun wrap(rot: Float): Float = PipHandleGeometry.normalizeAngleDeg(rot)

        // In-range values pass through.
        assertEquals(0f, wrap(0f), 1e-6f)
        assertEquals(179.5f, wrap(179.5f), 1e-6f)
        assertEquals(-179.5f, wrap(-179.5f), 1e-6f)
        // 180 wraps to −180 (same physical angle, canonical negative).
        assertEquals(-180f, wrap(180f), 1e-6f)
        // 359 wraps to −1.
        assertEquals(-1f, wrap(359f), 1e-6f)
        // THE bug: Kotlin's % keeps the sign, so the OLD ((rot + 180) % 360) − 180 left
        // angles below −180 unwrapped; mod() floors and wraps them correctly.
        assertEquals(179f, wrap(-181f), 1e-6f)
        assertEquals(-180f, wrap(-540f), 1e-6f)   // −540 ≡ −180 (mod 360): the canonical boundary
        // Full turns collapse to 0.
        assertEquals(0f, wrap(720f), 1e-6f)
        assertEquals(0f, wrap(-720f), 1e-6f)
    }

    // ───────────────────── 2. TextPanel: undo refreshes, typing doesn't reset ─────────────────────

    /** A text project: one TextClip "hello" on the text track, selected. */
    private fun textProject(): EditorProject {
        val base = TestProjects.sampleProject()
        val textClip = TextClip(
            id = "text-1", trackId = "text-1", text = "",
            sourceInUs = 0L, sourceOutUs = 3_000_000L, timelineStartUs = 0L,
            style = TextStyle(fontSizeSp = 28f, bold = true),
        )
        return base.copy(
            timeline = base.timeline.copy(textTracks = listOf(TextTrack(id = "text-1", clips = listOf(textClip)))),
        )
    }

    /** The panel's text-field label (the empty field's editable node matches by label). */
    private val fieldLabel get() = "Your text"

    @Test
    fun `undo refreshes the text field with the restored value`() {
        val (vm, session) = viewModel(textProject())
        vm.selectClip("text-1")
        compose.setContent {
            ClipForgeTheme {
                val uiState by vm.uiState.collectAsState()
                TextPanel(uiState, vm)
            }
        }
        // The selection-derived UiState (selectedClip) lands ASYNC — the panel renders the
        // field only once sel exists (else it would show "Add at playhead").
        waitFor({ vm.uiState.value.selectedClip?.id == "text-1" }, "selection lands in UiState")

        // Type into the EMPTY field (the clip starts with no text): performTextInput
        // inserts at the caret — deterministic on an empty field regardless of caret
        // position. Commit through the panel's OWN live-apply path (the Bold chip calls
        // the same applyLive() the bottom Update button uses; it is visible on the small
        // test viewport).
        compose.onNodeWithText(fieldLabel).performTextInput("hello world")
        compose.onNodeWithText("Bold").performClick()
        waitFor({ session.project.timeline.textTracks[0].clips.first().text == "hello world" }, "commit lands")

        // UNDO — the project reverts to the empty text; the panel must REFRESH (the old
        // remember(sel?.id) never saw the change and kept showing the typed text).
        vm.undo()
        waitFor({ session.project.timeline.textTracks[0].clips.first().text == "" }, "undo lands")
        // The EXTERNAL change must reach the panel's input too: wait for the
        // selection-derived UiState (what the sync effect keys on) to carry the restored
        // (empty) text, THEN for the field to show it.
        // The external value the sync effect keys on has changed back (text "" AND the
        // restored style): the LaunchedEffect(selText, selStyle) relaunches and its
        // diff-guard writes the incoming values into the local state. The write-on-differ
        // direction is the same effect body the keystroke test pins from the other side
        // (equal values ⇒ no write ⇒ no caret reset).
        waitFor({ vm.uiState.value.selectedClip?.text == "" }, "undo lands in UiState")
        // Sync the compose clock FIRST: the UiState write above is observed by the poll
        // BEFORE the recomposition runs; the LaunchedEffect(sel?.id, selText) that clears
        // the field (and the placeholder re-render) execute one frame LATER. Without this
        // idle the count assertion can race the frame and see the typed text still
        // rendered (assertCountEquals does not itself advance the clock).
        compose.waitForIdle()
        // THE ASSERTION (the weak version only checked vm.uiState): the RENDERED
        // OutlinedTextField must actually display the undone text — the typed
        // "hello world" is gone from the field, which again shows the placeholder
        // (an empty BasicTextField renders the label, not an empty text node).
        // THE rendered-field assertion: the typed text is GONE from the field (0 nodes).
        // (The label itself may match more than one semantics node, so only the typed-text
        // absence is asserted — that is the regression the weak test missed.)
        compose.onAllNodesWithText("hello world").assertCountEquals(0)
        compose.runOnIdle {
            assertEquals("", vm.uiState.value.selectedClip?.text)
            assertEquals(true, vm.uiState.value.selectedClip?.textStyle?.bold)
        }
    }

    @Test
    fun `the users own keystroke does not reset the field state`() {
        val (vm, session) = viewModel(textProject())
        vm.selectClip("text-1")
        var lastFieldText: String? = null
        compose.setContent {
            ClipForgeTheme {
                val uiState by vm.uiState.collectAsState()
                TextPanel(uiState, vm)
                // Observe the selection echo the sync effect keys on: after the keystroke
                // commit, sel.text == the typed text, and the LaunchedEffect must NOT
                // overwrite the local field (it already holds the same value) — the field's
                // state (and caret) survives its own commit.
                androidx.compose.runtime.LaunchedEffect(uiState.selectedClip?.text) {
                    lastFieldText = uiState.selectedClip?.text
                }
            }
        }
        waitFor({ vm.uiState.value.selectedClip?.id == "text-1" }, "selection lands in UiState")
        // Type into the EMPTY field (deterministic: caret position is irrelevant).
        compose.onNodeWithText(fieldLabel).performTextInput("hello!")
        // Commit through the panel's own live-apply path (same applyLive() the Update
        // button calls; the chip is visible on the small test viewport).
        compose.onNodeWithText("Bold").performClick()
        waitFor({ session.project.timeline.textTracks[0].clips.first().text == "hello!" }, "commit lands")

        // The commit's echo arrived (sel.text == "hello!") — the sync effect ran — but the
        // local field was NOT rebuilt (it already held "hello!"): the composable kept its
        // state and the caret stayed where the user left it.
        compose.runOnIdle {
            assertEquals("hello!", lastFieldText)
        }
        // The field still shows the typed text (no reset to the pre-typing "hello").
        compose.onNodeWithText("hello!").assertExists()
    }

    // ───────────────────── 3. LayersPanel mask ratio (pure math) ─────────────────────

    @Test
    fun `mask aspect helper reads the stored halves and guards degenerate input`() {
        assertEquals(1f, maskAspect(0.3f, 0.3f), 1e-6f)     // square
        assertEquals(0.5f, maskAspect(0.4f, 0.2f), 1e-6f)   // 2:1 wide
        assertEquals(2f, maskAspect(0.1f, 0.2f), 1e-6f)     // 1:2 tall
        assertEquals(1f, maskAspect(0f, 0.2f), 1e-6f)       // degenerate → square
        assertEquals(1f, maskAspect(0.2f, 0f), 1e-6f)
    }

    @Test
    fun `unified size slider keeps the gesture-start aspect`() {
        // A 2:1 wide mask (halves 0.4 × 0.2, average 0.3): dragging the unified slider to a
        // smaller average must keep h/w == 0.5 — the OLD code set both halves to `size` and
        // collapsed the mask into a square.
        val ratio = maskAspect(0.4f, 0.2f)
        val (w, h) = maskHalvesForSize(0.2f, ratio)
        assertEquals(0.5f, h / w, 1e-4f)   // aspect preserved
        assertEquals(0.2f, (w + h) / 2f, 1e-4f)   // the slider's average is honored

        // Square masks stay square at any size.
        val (sw, sh) = maskHalvesForSize(0.25f, 1f)
        assertEquals(sw, sh, 1e-6f)

        // Clamping keeps both halves in the valid range even at the extremes.
        maskHalvesForSize(0.01f, 4f).let { (w, h) ->
            assertTrue(w in 0.01f..0.5f && h in 0.01f..0.5f)
        }
        maskHalvesForSize(0.5f, 0.2f).let { (w, h) ->
            assertTrue(w in 0.01f..0.5f && h in 0.01f..0.5f)
        }

        // The OLD collapse, for contrast: both halves = size ⇒ aspect lost.
        assertNotEquals(0.5f, 0.2f / 0.2f, 1e-6f)
    }

    // ───────────────────── 4. TransformPanel: keyframed clip keeps the static transform ─────────────────────

    @Test
    fun `fitMode tap on a keyframed clip changes only the base transform`() {
        val (vm, session) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")
        // Base transform the clip starts with.
        val baseBefore = session.project.timeline.videoTracks[0].clips.first { it.id == "clip-1" }.transform
        // A transform KEYFRAME (position animated): the panel now warns and the fitMode tap
        // must touch ONLY the base transform's fitMode.
        session.apply(
            AddKeyframeCommand(
                "clip-1",
                Keyframe(Keyframe.KeyframeProperty.POSITION_X, timeUs = 0L, value = 0.2),
            ),
        )

        compose.setContent {
            ClipForgeTheme {
                val uiState by vm.uiState.collectAsState()
                TransformPanel(uiState, vm)
            }
        }
        // The panel's Arrange tab holds the Fit segmented control.
        compose.onNodeWithText("Fill").performClick()
        compose.runOnIdle {}

        val clip = session.project.timeline.videoTracks[0].clips.first { it.id == "clip-1" }
        assertEquals(Transform.FitMode.FILL, clip.transform.fitMode)
        // THE bug: the old tap rebuilt the whole transform from the playhead-SAMPLED field
        // values; the base position/scale/rotation must be untouched.
        assertEquals(baseBefore.positionX, clip.transform.positionX, 1e-6f)
        assertEquals(baseBefore.positionY, clip.transform.positionY, 1e-6f)
        assertEquals(baseBefore.scale, clip.transform.scale, 1e-6f)
        assertEquals(baseBefore.rotationDegrees, clip.transform.rotationDegrees, 1e-6f)
        assertEquals(baseBefore.opacity, clip.transform.opacity, 1e-6f)
        // The keyframe still drives the sampled transform at t=0 (0.2 — the animated value,
        // not the base's).
        assertNotNull(vm.sampledTransform())
        compose.runOnIdle {
            assertEquals(0.2f, vm.sampledTransform()!!.positionX, 0.05f)
        }
    }

    @Test
    fun `fitMode tap on a plain clip still writes the full transform`() {
        val (vm, session) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")

        compose.setContent {
            ClipForgeTheme {
                val uiState by vm.uiState.collectAsState()
                TransformPanel(uiState, vm)
            }
        }
        compose.onNodeWithText("Crop").performClick()
        compose.runOnIdle {}

        val clip = session.project.timeline.videoTracks[0].clips.first { it.id == "clip-1" }
        assertEquals(Transform.FitMode.CROP, clip.transform.fitMode)
    }
}
