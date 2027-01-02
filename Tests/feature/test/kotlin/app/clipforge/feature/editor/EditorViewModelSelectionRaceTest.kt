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
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * P1.5 REGRESSION: the async `refreshFromSession()` selection race.
 *
 * `edit()` → `refreshFromSession()` captures `selectedClipId` BEFORE hopping to
 * `Dispatchers.Default` for the derived-state math; the callers (`splitAtPlayhead`,
 * `duplicateSelectedClip`, …) then call `selectClip(newId)` SYNCHRONOUSLY on Main. When the
 * Default hop returned, the old code overwrote `_uiState` with the STALE pre-edit selection —
 * the freshly selected clip reverted to the old one. The fix: the refresh commits read the
 * LATEST `selectedClipId` (validated against the project) right before writing the state.
 *
 * The race is reproduced DETERMINISTICALLY: `selectClip(newId)` is called while the refresh's
 * Default-dispatcher work is still in flight, and the selection must still be `newId` after the
 * refresh lands (`Dispatchers.Default` is a REAL dispatcher — the hop genuinely suspends).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class EditorViewModelSelectionRaceTest {

    private val dispatcher = UnconfinedTestDispatcher()

    /** Refresh work is queued, not eager: tests advance it AFTER the synchronous selection call. */
    private val refreshDispatcher = StandardTestDispatcher()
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

    /**
     * The preview contract the race tests depend on (GlPreviewController.seekTo → Effect.ClockSeek):
     * the live position flow moves SYNCHRONOUSLY with the seek — playhead-anchored edits
     * (split/freeze/trim at playhead) read it right after seekTo returns. The shared no-op
     * fake leaves positionUs at 0 and splitAtPlayhead refuses every split ("playhead outside
     * the clip").
     */
    private class ContractFakePreview : FakePreviewController() {
        override fun seekTo(us: Long, precise: Boolean) {
            positionUs.value = us
        }
    }

    /** The real ViewModel against the fakes (Robolectric context for strings/timelines). */
    private fun viewModel(project: EditorProject): Pair<EditorViewModel, EditingSession> {
        val session = EditingSession(project)
        val vm = EditorViewModel(
            repository = FakeProjectRepository(session),
            preview = ContractFakePreview(),
            resourceMonitor = ResourceMonitor(ApplicationProvider.getApplicationContext()),
            settings = FakeSettingsRepository(),
            env = editorContextForTest(ApplicationProvider.getApplicationContext()),
            textBounds = { _, _, _, _ -> null },
            freezeFrame = app.clipforge.media.rendering.gl.FreezeFrameExtractor(
                ApplicationProvider.getApplicationContext(),
            ),
            dispatchers = EditorDispatchers(io = refreshDispatcher, default = refreshDispatcher),
        )
        createdViewModels.add(vm)
        return vm to session
    }

    /**
     * The sample project with its video source pointed at a REAL local file — the load path's
     * MissingMediaDetector probes URIs through the ContentResolver, and the sample's
     * `content://` URI is unreachable under Robolectric (the load would take the
     * missing-media branch and never seed the UI state).
     */
    private fun reachableSampleProject(): EditorProject {
        val tmp = kotlin.io.path.createTempFile("probe", ".mp4")
        tmp.toFile().deleteOnExit()
        tmp.toFile().writeBytes(ByteArray(64))
        val base = TestProjects.sampleProject()
        return base.copy(
            mediaSources = base.mediaSources.copy(
                videos = base.mediaSources.videos.map {
                    it.copy(uri = tmp.toUri().toString())
                },
            ),
        )
    }

    // ───────────────────── The race ─────────────────────

    @Test
    fun `splitAtPlayhead keeps the right half selected after the async refresh lands`() {
        val (vm, session) = viewModel(reachableSampleProject())
        // The production load path: seeds durationUs (seekTo clamps against it) and the UI state.
        vm.loadProject("project-1")
        waitForRefreshToLand { vm.uiState.value.durationUs == 10_000_000L }
        // A 10s clip on the timeline; select it, put the playhead mid-clip.
        vm.selectClip("clip-1")
        vm.seekTo(4_000_000L)
        val rightHalfId = "clip-1~4000000"

        vm.splitAtPlayhead()   // edit() → refresh launches (Default hop pending) → selectClip(right)

        // The refresh's Default hop is REAL work: by now selectClip(newId) ran on Main. Wait
        // for the refresh coroutine to finish and then verify the selection SURVIVED.
        waitForRefreshToLand { vm.uiState.value.clips.size == 2 }
        assertEquals(rightHalfId, vm.uiState.value.selectedClipId)
        // The right half genuinely exists (the split executed).
        assertTrue(session.project.timeline.videoTracks.flatMap { it.clips }.any { it.id == rightHalfId })
        // And the timeline now shows TWO clips.
        assertEquals(2, vm.uiState.value.clips.size)
    }

    @Test
    fun `duplicateSelectedClip keeps the copy selected after the async refresh lands`() {
        val (vm, session) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")
        vm.duplicateSelectedClip()

        val dupId = session.project.timeline.videoTracks.flatMap { it.clips }
            .map { it.id }.first { it != "clip-1" }

        waitForRefreshToLand { vm.uiState.value.clips.size == 2 }
        assertEquals(dupId, vm.uiState.value.selectedClipId)
        assertEquals(2, vm.uiState.value.clips.size)
    }

    @Test
    fun `an ordinary edit keeps the existing selection`() {
        val (vm, _) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")
        waitForRefreshToLand { vm.uiState.value.selectedClipId == "clip-1" && vm.uiState.value.clips.isNotEmpty() }
        assertEquals("clip-1", vm.uiState.value.selectedClipId)
    }

    @Test
    fun `deleting the selected clip clears the selection when the refresh lands`() {
        val (vm, _) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")
        vm.deleteSelectedClip()
        waitForRefreshToLand { vm.uiState.value.clips.size == 0 }
        assertEquals(null, vm.uiState.value.selectedClipId)
        assertEquals(0, vm.uiState.value.clips.size)
    }

    // ───────────────────── P1.5: the cleared-selection resurrection race ─────────────────────

    @Test
    fun `clearing the selection while a refresh is in flight STAYS cleared`() {
        // THE regression: an in-flight refresh captured the pre-clear selection (clip-1);
        // the user then tapped empty canvas (selectClip(null)); when the refresh's
        // Default hop landed, the old code fell back to the stale capture and RE-SELECTED clip-1.
        val (vm, _) = viewModel(reachableSampleProject())
        vm.loadProject("project-1")
        waitForRefreshToLand { vm.uiState.value.durationUs == 10_000_000L }
        vm.selectClip("clip-1")
        waitForRefreshToLand { vm.uiState.value.selectedClipId == "clip-1" }

        // Launch a refresh and clear the selection WHILE its Default hop is in flight —
        // no edit command runs, so nothing can re-select on its own. undo() on a fresh
        // session is a no-op history-wise but still triggers syncClipAfterHistory →
        // refreshFromSession, the exact async path that used to resurrect the stale id.
        vm.undo()                      // launches the async refresh (captures selection = clip-1)
        vm.selectClip(null)            // the user clears the selection before the hop lands
        waitForRefreshToLand { vm.uiState.value.clips.isNotEmpty() }
        // The queued refresh has fully landed (advanceUntilIdle); no late commit may resurrect.
        assertEquals("a cleared selection must not be resurrected by an in-flight refresh",
            null, vm.uiState.value.selectedClipId)
    }

    @Test
    fun `clearing the selection then refreshing without a newer tap keeps it cleared`() {
        val (vm, _) = viewModel(TestProjects.sampleProject())
        vm.selectClip("clip-1")
        waitForRefreshToLand { vm.uiState.value.selectedClipId == "clip-1" }
        vm.selectClip(null)
        vm.undo()   // syncClipAfterHistory → refreshFromSession (a fresh async refresh)
        waitForRefreshToLand { vm.uiState.value.clips.isNotEmpty() }
        assertEquals(null, vm.uiState.value.selectedClipId)
    }

    @Test
    fun `rapid selection switching keeps the LAST selection after the refresh lands`() {
        val (vm, _) = viewModel(reachableSampleProject())
        vm.loadProject("project-1")
        waitForRefreshToLand { vm.uiState.value.durationUs == 10_000_000L }
        vm.seekTo(4_000_000L)
        vm.splitAtPlayhead()   // creates clip-1~4000000; auto-selects the right half
        waitForRefreshToLand { vm.uiState.value.clips.size == 2 }

        // Rapid back-and-forth while refreshes land:
        vm.selectClip("clip-1")
        vm.selectClip("clip-1~4000000")
        vm.selectClip("clip-1")
        vm.selectClip("clip-1~4000000")   // the FINAL selection wins
        waitForRefreshToLand { vm.uiState.value.selectedClipId == "clip-1~4000000" }
        assertEquals("clip-1~4000000", vm.uiState.value.selectedClipId)
        // The final state's clips are stamped for the SAME selection:
        assertEquals(1, vm.uiState.value.clips.count { it.selected })
    }

    @Test
    fun `a selection of a deleted clip is not resurrected by a delayed refresh`() {
        val (vm, _) = viewModel(reachableSampleProject())
        vm.loadProject("project-1")
        waitForRefreshToLand { vm.uiState.value.durationUs == 10_000_000L }
        vm.selectClip("clip-1")
        vm.deleteSelectedClip()
        // The deletion's refresh is in flight; the user taps a clip id that no longer exists
        // (stale tap on the removed clip) — the selection must clear, not resurrect.
        vm.selectClip("clip-1")
        waitForRefreshToLand { vm.uiState.value.clips.isEmpty() }
        assertEquals(null, vm.uiState.value.selectedClipId)
    }

    @Test
    fun `delayed updates preserve a VALID selection`() {
        val (vm, _) = viewModel(reachableSampleProject())
        vm.loadProject("project-1")
        waitForRefreshToLand { vm.uiState.value.durationUs == 10_000_000L }
        vm.selectClip("clip-1")
        waitForRefreshToLand { vm.uiState.value.selectedClipId == "clip-1" && vm.uiState.value.clips.isNotEmpty() }
        // A delayed project update (e.g. an autosave-driven refresh) while the selection is
        // untouched: the selection SURVIVES (no unnecessary clearing).
        vm.seekTo(2_000_000L)
        waitForRefreshToLand { vm.uiState.value.selectedClipId == "clip-1" }
        assertEquals("clip-1", vm.uiState.value.selectedClipId)
    }

    /**
     * Runs every queued refresh on the injected test dispatcher, then asserts the condition.
     * The race is reproduced deterministically: selection calls run synchronously on Main
     * (Unconfined) BEFORE advanceUntilIdle() lets the queued refresh commit.
     */
    private fun waitForRefreshToLand(condition: () -> Boolean) {
        refreshDispatcher.scheduler.advanceUntilIdle()
        assertTrue("refresh never landed after draining the test dispatcher", condition())
    }
}
