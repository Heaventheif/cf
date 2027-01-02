package app.clipforge.feature.editor

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.ui.theme.ClipForgeTheme
import app.clipforge.feature.R
import app.clipforge.feature.editor.panels.AudioPanel
import app.clipforge.feature.editor.panels.LayersPanel
import app.clipforge.feature.editor.panels.TrimPanel
import app.clipforge.media.monitor.ResourceMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The folded tool panels: each long panel shows one header line per group and unfolds a group on
 * tap (or at once when the clip already uses it). Covers the real composables through the same
 * harness as PanelRoundFixesTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class PanelSectionsTest {

    @get:Rule val compose = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val createdViewModels = mutableListOf<EditorViewModel>()
    private val context
        get() = ApplicationProvider.getApplicationContext<android.content.Context>()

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

    private fun viewModel(project: EditorProject): EditorViewModel =
        EditorViewModel(
                repository = FakeProjectRepository(EditingSession(project)),
                preview = FakePreviewController(),
                resourceMonitor = ResourceMonitor(context),
                settings = FakeSettingsRepository(),
                env = editorContextForTest(context),
                textBounds = { _, _, _, _ -> null },
                freezeFrame = app.clipforge.media.rendering.gl.FreezeFrameExtractor(context),
                dispatchers = EditorDispatchers(io = dispatcher, default = dispatcher),
            )
            .also { createdViewModels.add(it) }

    private fun videoProject(): EditorProject = TestProjects.sampleProject()

    private fun musicProject(fadeInUs: Long = 0L): EditorProject {
        val base = TestProjects.sampleProject()
        val clip =
            AudioClip(
                id = "a1",
                trackId = "a1",
                sourceRef = "music",
                sourceOutUs = 4_000_000L,
                timelineStartUs = 0L,
                fadeInUs = fadeInUs,
            )
        return base.copy(
            timeline =
                base.timeline.copy(
                    audioTracks = listOf(AudioTrack(id = "a1", clips = listOf(clip)))
                )
        )
    }

    private fun show(
        vm: EditorViewModel,
        content:
            @androidx.compose.runtime.Composable
            (app.clipforge.feature.editor.UiState) -> Unit,
    ) {
        compose.setContent {
            ClipForgeTheme {
                val uiState by vm.uiState.collectAsState()
                content(uiState)
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `layers panel shows one line per group and unfolds the cutout group on tap`() {
        val vm = viewModel(videoProject())
        val videoId = videoProject().timeline.videoTracks.first().clips.first().id
        vm.selectClip(videoId)
        show(vm) { LayersPanel(it, vm) }
        val groups =
            listOf(
                    R.string.blend_mode,
                    R.string.mask,
                    R.string.chroma_key,
                    R.string.background_removal,
                )
                .map { context.getString(it) }
        // Folded: every header is there, exactly once, and no inner control text is composed.
        groups.forEach { label ->
            compose.onAllNodesWithText(label).assertCountEquals(1)
            compose.onNodeWithText(label).assertIsDisplayed()
        }
        val inner = context.getString(R.string.background_removal_unavailable)
        compose.onAllNodesWithText(inner).assertCountEquals(0)
        compose.onNodeWithText(context.getString(R.string.background_removal)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(inner).assertIsDisplayed()
    }

    @Test
    fun `layers panel opens a group at once when the clip already uses it`() {
        val project = videoProject()
        val vm = viewModel(project)
        val videoId = project.timeline.videoTracks.first().clips.first().id
        vm.selectClip(videoId)
        vm.setBlendMode(app.clipforge.core.model.rendering.BlendModes.BlendMode.MULTIPLY)
        show(vm) { LayersPanel(it, vm) }
        // Blend is in use: its header shows the remove action without a tap.
        compose.onNodeWithText(context.getString(R.string.remove_blend_mode)).assertIsDisplayed()
    }

    @Test
    fun `trim panel folds the frame nudges away until opened`() {
        val project = videoProject()
        val vm = viewModel(project)
        vm.selectClip(project.timeline.videoTracks.first().clips.first().id)
        show(vm) { TrimPanel(it, vm) }
        compose.onNodeWithText(context.getString(R.string.frame_level_trim)).assertIsDisplayed()
        compose.onAllNodesWithText("−10f").assertCountEquals(0)
        compose.onNodeWithText(context.getString(R.string.frame_level_trim)).performClick()
        compose.waitForIdle()
        // One row per edge: the start and the end nudge groups.
        compose.onAllNodesWithText("−10f").assertCountEquals(2)
    }

    @Test
    fun `audio panel starts on the volume and opens fades only when wanted`() {
        val vm = viewModel(musicProject())
        vm.selectClip("a1")
        show(vm) { AudioPanel(it, vm) }
        compose.onNodeWithText(context.getString(R.string.volume)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.fades)).assertIsDisplayed()
        compose.onAllNodesWithText(context.getString(R.string.fade_in)).assertCountEquals(0)
        compose.onNodeWithText(context.getString(R.string.fades)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(context.getString(R.string.fade_in)).assertIsDisplayed()
    }

    @Test
    fun `audio panel opens the fades group at once for a clip that already fades`() {
        val vm = viewModel(musicProject(fadeInUs = 1_000_000L))
        vm.selectClip("a1")
        show(vm) { AudioPanel(it, vm) }
        compose.onNodeWithText(context.getString(R.string.fade_in)).assertIsDisplayed()
    }

    @Test
    fun `audio panel without a selection explains itself instead of offering imports`() {
        val vm = viewModel(musicProject())
        show(vm) { AudioPanel(it, vm) }
        compose
            .onNodeWithText(context.getString(R.string.select_clip_for_volume))
            .assertIsDisplayed()
        compose.onAllNodesWithText(context.getString(R.string.volume)).assertCountEquals(0)
    }
}
