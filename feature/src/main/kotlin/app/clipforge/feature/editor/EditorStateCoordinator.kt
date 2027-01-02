package app.clipforge.feature.editor

import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EditorProject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/** Host callbacks of [EditorStateCoordinator] (grouped to keep the constructor small). */
internal data class EditorStateHost(
    val currentPositionUs: () -> Long,
    val cancelTransientIfOther: (String?) -> Unit,
)

/**
 * EditorStateCoordinator: owns selection, the async UI-state projection of the live
 * session and the generation guards that protect selection/refresh races.
 */
internal class EditorStateCoordinator(
    private val session: EditorSessionAccess,
    private val inspector: TimelineSelectionInspector,
    private val scope: CoroutineScope,
    private val defaultDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<UiState>,
    private val host: EditorStateHost,
) : EditorSelectionAccess {

    private val currentPositionUs: () -> Long get() = host.currentPositionUs
    private val cancelTransientIfOther: (String?) -> Unit get() = host.cancelTransientIfOther

    /** Guards the async derived-state refresh below. */
    private val refreshGeneration = AtomicLong(0L)

    /**
     * Bumped on EVERY selection change (selectClip). The async refresh captures the
     * generation at launch; at commit time a CHANGED generation means the user touched the
     * selection while the derived state was being computed.
     */
    private val selectionGeneration = AtomicLong(0L)

    /** The Default-dispatcher projections of one refresh (selection-INDEPENDENT parts only). */
    private data class DerivedUi(
        val tracks: List<TrackLane>,
        val activeTexts: List<ActiveText>,
    )

    override fun selectClip(clipId: String?) {
        val project = session.currentProject() ?: return
        val pos = currentPositionUs()
        // A stale tap must not leave a dangling selection: validate against the live project.
        val validId = clipId?.takeIf { inspector.findClip(project, it) != null }
        // Selection change (including clear) bumps the generation for in-flight refreshes.
        noteSelectionChanged()
        // Selecting another clip cancels any live drag on the previous one.
        cancelTransientIfOther(validId)
        state.update { st ->
            withTransformUi(
                st.copy(
                    selectedClipId = validId,
                    clips = clipUis(project, validId),
                ),
                project, validId, pos,
            )
        }
        syncTrimWindow()
    }

    override fun selectedClipId(): String? = state.value.selectedClipId

    override fun selectedClip(): Clip? {
        val id = state.value.selectedClipId ?: return null
        val project = session.currentProject() ?: return null
        return inspector.findClip(project, id)
    }

    /** Re-reads the live session project and refreshes all derived UI state. */
    fun refreshFromSession() {
        val project = session.liveProject() ?: return
        val sel = state.value.selectedClipId
        val total = project.timeline.renderedDurationUs
        val selStillExists = sel == null || inspector.findClip(project, sel) != null
        val pos = currentPositionUs().coerceIn(0L, total)
        val selId = if (selStillExists) sel else null
        val gen = refreshGeneration.incrementAndGet()
        val selGen = selectionGeneration.get()
        scope.launch {
            val derived = withContext(defaultDispatcher) {
                DerivedUi(
                    inspector.trackLanes(project),
                    inspector.activeTextsAt(project, pos),
                )
            }
            if (refreshGeneration.get() != gen) return@launch   // superseded
            state.update { st ->
                // The live selection is read inside the update lambda so the generation
                // check and the write form ONE atomic state transition.
                val liveSel = if (selectionGeneration.get() != selGen) {
                    st.selectedClipId?.takeIf { inspector.findClip(project, it) != null }
                } else {
                    selId
                }
                withTransformUi(
                    st.copy(
                        durationUs = total,
                        positionUs = pos,
                        hasProject = inspector.hasContent(project),
                        selectedClipId = liveSel,
                        projectName = project.metadata.name,
                        tracks = derived.tracks,
                        clips = inspector.clipUis(project, liveSel),
                        activeTexts = derived.activeTexts,
                        canvasAspect = if (project.canvas.height > 0)
                            project.canvas.width.toFloat() / project.canvas.height else 16f / 9f,
                        canvasWidth = project.canvas.width,
                        canvasHeight = project.canvas.height,
                    ),
                    project, liveSel, pos,
                )
            }
            syncTrimWindow()
            refreshUndoState()
        }
    }

    /**
     * Publishes a freshly loaded project. Bumping the generation supersedes any in-flight
     * refresh that would otherwise commit stale derived state over the loaded timeline.
     */
    suspend fun loadProjectState(project: EditorProject) {
        refreshGeneration.incrementAndGet()
        val firstVideoClip = project.timeline.videoTracks.firstOrNull()?.clips?.firstOrNull()
        val (total, lanes, uis) = withContext(defaultDispatcher) {
            Triple(
                project.timeline.renderedDurationUs,
                inspector.trackLanes(project),
                inspector.clipUis(project, state.value.selectedClipId),
            )
        }
        val selId = state.value.selectedClipId?.takeIf { inspector.findClip(project, it) != null }
        val pos = currentPositionUs().coerceIn(0L, total)
        state.update { st ->
            withTransformUi(
                st.copy(
                    durationUs = total,
                    trimInUs = 0L,
                    trimOutUs = firstVideoClip?.let { it.sourceOutUs - it.sourceInUs } ?: 0L,
                    hasProject = inspector.hasContent(project),
                    missingMedia = false,
                    projectName = project.metadata.name,
                    selectedClipId = selId,
                    canvasAspect = if (project.canvas.height > 0)
                        project.canvas.width.toFloat() / project.canvas.height else 16f / 9f,
                    canvasWidth = project.canvas.width,
                    canvasHeight = project.canvas.height,
                    tracks = lanes,
                    clips = uis,
                ),
                project, selId, pos,
            )
        }
        syncTrimWindow()
        // Reopened projects restore undo history in open(); reflect it immediately.
        refreshUndoState()
    }

    /** The clip the trim tool edits: the selected one, else the first video clip. */
    private fun trimTargetClip(): Clip? =
        selectedClip() ?: session.currentProject()?.timeline?.videoTracks?.firstOrNull()?.clips?.firstOrNull()

    /** Resets the relative trim window to the trim target's current source range. */
    fun syncTrimWindow() {
        val c = trimTargetClip()
        val window = c?.let { it.sourceOutUs - it.sourceInUs } ?: 0L
        state.update { it.copy(
            trimInUs = 0L, trimOutUs = window, trimWindowUs = window,
        ) }
    }

    fun refreshUndoState() {
        val undo = session.undoState()
        state.update { it.copy(
            canUndo = undo.canUndo,
            canRedo = undo.canRedo,
            sessionRevision = undo.sessionRevision,
        ) }
    }

    /**
     * Stamps the freshly computed [UiState.selectedTransformUi] into
     * [state] — the single choke point every selection/position update goes through.
     */
    fun withTransformUi(
        state: UiState,
        project: EditorProject?,
        selectedId: String?,
        positionUs: Long,
    ): UiState = state.copy(
        selectedTransformUi = inspector.transformUiFor(project, selectedId, positionUs),
    )

    /** Bumps the selection generation so an in-flight refresh leaves a newer selection alone. */
    private fun noteSelectionChanged() {
        selectionGeneration.incrementAndGet()
    }

    fun trackLanes(project: EditorProject): List<TrackLane> =
        inspector.trackLanes(project)

    fun clipUis(project: EditorProject, selectedId: String?): List<ClipUi> =
        inspector.clipUis(project, selectedId)

    fun findClip(project: EditorProject, clipId: String): Clip? =
        inspector.findClip(project, clipId)
}
