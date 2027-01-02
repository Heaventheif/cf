package app.clipforge.feature.editor

import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Transform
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * The preview's tap rule: a tap on a MOVABLE layer is an explicit intent to place it, so its
 * Transform tool opens at once (the only mode that draws the on-canvas frame). A tap on the main
 * video merely selects it — no tool opens and the preview stays free of frames.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class EditorPreviewTapTest {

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

    /** One main video plus a small text layer parked near the left edge. */
    private fun project(): EditorProject {
        val base = TestProjects.sampleProject()
        val text =
            TextClip(
                id = "text-1",
                trackId = "text-1",
                text = "hi",
                sourceInUs = 0L,
                sourceOutUs = 3_000_000L,
                timelineStartUs = 0L,
                style = TextStyle(fontSizeSp = 28f, bold = true),
                transform = Transform(positionX = 0.05f, scale = 0.2f),
            )
        return base.copy(
            timeline =
                base.timeline.copy(
                    textTracks = listOf(TextTrack(id = "text-1", clips = listOf(text)))
                )
        )
    }

    private fun viewModel(project: EditorProject): EditorViewModel =
        EditorViewModel(
                repository = FakeProjectRepository(EditingSession(project)),
                preview = FakePreviewController(),
                resourceMonitor = ResourceMonitor(ApplicationProvider.getApplicationContext()),
                settings = FakeSettingsRepository(),
                env = editorContextForTest(ApplicationProvider.getApplicationContext()),
                textBounds = { _, _, _, _ -> null },
                freezeFrame =
                    app.clipforge.media.rendering.gl.FreezeFrameExtractor(
                        ApplicationProvider.getApplicationContext()
                    ),
                dispatchers = EditorDispatchers(io = dispatcher, default = dispatcher),
            )
            .also { createdViewModels.add(it) }

    @Test
    fun `tapping a movable layer selects it and opens its transform tool`() {
        val vm = viewModel(project())
        vm.tapLayerAtCanvasPoint(0.05f, 0.5f)
        assertEquals("text-1", vm.uiState.value.selectedClipId)
        assertEquals(Tools.TRANSFORM, vm.uiState.value.activeTool)
    }

    @Test
    fun `tapping the main video selects it without opening any tool`() {
        val vm = viewModel(project())
        val videoId = TestProjects.sampleProject().timeline.videoTracks.first().clips.first().id
        vm.tapLayerAtCanvasPoint(0.9f, 0.5f)
        assertEquals(videoId, vm.uiState.value.selectedClipId)
        assertEquals(videoId, vm.uiState.value.canvasClipId)
        assertNull(vm.uiState.value.activeTool)
    }

    @Test
    fun `a second tap on the selected layer cycles to the layer beneath without closing transform`() {
        val vm = viewModel(project())
        vm.tapLayerAtCanvasPoint(0.05f, 0.5f)
        assertEquals(Tools.TRANSFORM, vm.uiState.value.activeTool)
        // The same point again: the hit-test cycles to the next layer under the finger.
        vm.tapLayerAtCanvasPoint(0.05f, 0.5f)
        assertEquals(vm.uiState.value.canvasClipId, vm.uiState.value.selectedClipId)
        assertEquals(Tools.TRANSFORM, vm.uiState.value.activeTool)
    }
}
