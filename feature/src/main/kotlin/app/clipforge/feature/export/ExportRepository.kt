package app.clipforge.feature.export

import android.content.Context
import android.os.Environment
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.export.BackendResult
import app.clipforge.core.model.export.ExportErrorCodes
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.project.EditorProject
import app.clipforge.feature.R
import app.clipforge.media.api.AudioMixdownPort
import app.clipforge.media.api.AudioSourceException
import app.clipforge.media.api.ExportBackendKind
import app.clipforge.media.api.ExportPreflightPort
import app.clipforge.media.api.ExportServicePort
import app.clipforge.media.api.ExportValidationPort
import app.clipforge.media.api.MediaProbing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * ExportRepository: single source of truth for export state and the workflow coordinator.
 * It owns lifecycle, state transitions, cancellation, progress mirrors and temp cleanup,
 * and delegates the stages to focused collaborators (Phase 3):
 * [ExportPreparation], [ExportExecution], [ExportOutputValidation], [ExportPublisher] and
 * [AudioOnlyExport]. A project is never silently exported with missing layers: features the
 * Transformer backend cannot render FORCE the GL backend.
 *
 * Phase 1.2: NO process-wide singleton — the composition root (AppDependencies.exportRepository)
 * constructs the ONE instance and injects it into ExportScreen / ExportService. Tests construct
 * their own instance directly (no reflective `shared` reset anymore).
 */
open class ExportRepository(
    private val context: Context,
    private val prober: MediaProbing,
    private val projectRepository: ProjectRepository,
    private val exportEngine: ExportServicePort,
    private val validator: ExportValidationPort,
    private val preflight: ExportPreflightPort,
    private val audioMixdown: AudioMixdownPort,
    /** Scope that owns the export job; tests inject a dispatcher-controlled scope. */
    private val repositoryScope: kotlinx.coroutines.CoroutineScope =
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
        ),
) {

    enum class State { IDLE, RUNNING, COMPLETED, FAILED, CANCELLED }

    data class ExportState(
        val state: State = State.IDLE,
        val progress: Float = 0f,          // 0..1
        val message: String = "",
        val outputFileUri: String? = null,
        val errorReason: String? = null,
        /** Phase 4.3: the stable localization key for [errorReason] (null = raw message). */
        val errorCode: String? = null,
        val startedAtMs: Long = 0L,
        /** Backend chosen by the router (P0 transparency in the UI). */
        val backend: ExportBackendKind? = null,
        /** Pre-flight advisories (layer pressure, software encoding, …). */
        val warnings: List<String> = emptyList(),
        /** The project this state belongs to. */
        val projectId: String? = null,
        /**
         * True when the video was saved but its AUDIO TRACK could not be attached (the "silent export"
         * case). The completed screen shows a prominent notice instead of a plain "Export complete".
         */
        val audioMissing: Boolean = false,
        /**
         * P3.14: true when THIS completed export is an audio-only WAV — the completed screen's
         * open/share actions must use the ACTUAL exported format, not the options panel's
         * current (user-changeable AFTER completion) setting.
         */
        val isAudioOnly: Boolean = false,
    )

    private val _state = MutableStateFlow(ExportState())
    val state: StateFlow<ExportState> = _state

    /**
     * The settings of the most recent export — retry / "start again" reuses them so the user's
     * resolution / fps / quality choices survive a failed export and re-entry into the screen.
     */
    @Volatile var lastSettings: ExportSettings? = null
        private set

    // The job reference must be assigned for cancel() to work.
    @Volatile private var exportJob: kotlinx.coroutines.Job? = null

    /**
     * fix: the state check and the RUNNING transition are ONE atomic step (see
     * [ExportLaunchGate]).
     */
    private val gate = ExportLaunchGate()
    private val exportLock = gate   // endExport serializes state writes with the gate

    private val publisher = ExportPublisher(context)
    private val execution = ExportExecution(exportEngine)
    private val outputValidation = ExportOutputValidation(validator)
    private val preparation = ExportPreparation(
        projectRepository = projectRepository,
        preflight = preflight,
        prober = prober,
        freeBytes = { exportFreeBytes() },
        projectFor = { id -> projectFor(id) },
    )
    private val audioOnly = AudioOnlyExport(
        context = context,
        audioMixdown = audioMixdown,
        publisher = publisher,
        freeBytes = { exportFreeBytes() },
    )

    /** Marks the export NOT running — called on every terminal path. */
    private fun endExport(transform: (ExportState) -> ExportState) {
        synchronized(exportLock) {
            _state.value = transform(_state.value)
        }
    }

    /** The project for [projectId] (active session if open, else from disk). */
    /**
     * The project an export reads: the live session for the ACTIVE project, else the saved
     * file. Read-only for the second case — opening the project here used to flush and swap
     * the repository's active editing session as a side effect of exporting or inspecting.
     */
    suspend fun projectFor(projectId: String): EditorProject? {
        return if (projectRepository.activeSessionProjectId() == projectId) {
            projectRepository.activeSession()?.project
        } else {
            projectRepository.loadSnapshot(projectId)
        }
    }

    /**
     * Launches the export as a tracked job; cancel() cancels it. The second launch while RUNNING
     * is REJECTED (returns the running job) — the caller surfaces "already exporting" from the
     * state.
     */
    fun launchExport(
        projectId: String,
        settings: ExportSettings = ExportSettings(),
        onProgress: (finished: Int, total: Int, message: String) -> Unit,
    ): kotlinx.coroutines.Job {
        synchronized(exportLock) {
            // Check + transition atomically (the REAL gate — unit-tested in ExportConcurrencyTest). A
            // previous export still running: refuse rather than double-run.
            if (!gate.tryLaunch()) {
                // REFUSED: lastSettings must keep describing the RUNNING export — the old
                // assignment above the gate overwrote it with the REFUSED settings, so the
                // screen showed options the active export was not using.
                return exportJob ?: kotlinx.coroutines.Job().apply { cancel() }
            }
            lastSettings = settings
            _state.value = ExportState(
                state = State.RUNNING,
                startedAtMs = System.currentTimeMillis(),
                projectId = projectId,
            )
            val job = repositoryScope.launch { runExport(projectId, settings, onProgress) }
            exportJob = job
            return job
        }
    }

    /** Runs the full export for [projectId]; [onProgress] mirrors to the notification. */
    internal suspend fun runExport(
        projectId: String,
        settings: ExportSettings = ExportSettings(),
        onProgress: (finished: Int, total: Int, message: String) -> Unit,
    ) {
        try {
            // 1-2. Save the project, load it, resolve AUTO fps and run pre-flight.
            val prepared = preparation.prepare(projectId, settings) {
                onProgress(0, 0, context.getString(R.string.preparing_export))
            }
            val ready = when (prepared) {
                is ExportPreparation.Outcome.Failed -> {
                    fail(prepared.reason, prepared.code)
                    return
                }
                is ExportPreparation.Outcome.Ready -> prepared
            }
            val project = ready.project
            val resolvedSettings = ready.settings

            // 2b. Audio-only export: the same AudioMixdown, written as a standalone WAV.
            if (resolvedSettings.audioOnly) {
                runAudioOnly(projectId, project, onProgress)
                return
            }

            // 4. Export to app temp file.
            val tempFile = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")
            val plan = ready.preflightResult
            val expectedDurationUs = plan.expectedDurationUs
            // Does this timeline owe the output an audio track?
            val expectAudio = plan.expectsAudio
            // ROUTING (before any encoding starts): the ONE decision between the two backends.
            val routing = plan.routing

            _state.update {
                it.copy(
                    state = State.RUNNING,
                    backend = routing.backend,
                    warnings = routing.warnings,
                    message = routing.reason,
                )
            }
            onProgress(0, 1, context.getString(R.string.export_stage_exporting, 0))

            // Cancellation hook for the GL path (the Transformer path is
            // cancellable through its own suspendCancellableCoroutine).
            val callerContext = currentCoroutineContext()
            val executed = execution.run(
                routing = routing,
                project = project,
                settings = resolvedSettings,
                output = tempFile,
                isCancelled = { !callerContext.isActive },
                onProgress = { fraction ->
                    val message = context.getString(
                        R.string.export_stage_exporting, (fraction * 100).toInt(),
                    )
                    _state.update {
                        it.copy(
                            state = State.RUNNING,
                            progress = fraction * 0.95f,
                            message = message,
                        )
                    }
                    onProgress((fraction * 100).toInt(), 100, message)
                },
                onFallback = { reason ->
                    _state.update {
                        it.copy(
                            backend = ExportBackendKind.GL_COMPOSITION,
                            progress = 0f,
                            message = "Retrying with the GL composition engine… ($reason)",
                        )
                    }
                },
            )
            val outcome: BackendResult = executed.outcome
            val usedBackend = executed.backendUsed
            // A backend may return "cancelled" as a plain failure — the real
            // verdict is the coroutine's own state.
            currentCoroutineContext().ensureActive()
            // Validation then checks video only; the user sees a NAMED warning in the completed state
            // instead of a failed export.
            val audioWarn = executed.audioWarning
            val requireAudio = expectAudio && audioWarn == null
            when (outcome) {
                is BackendResult.Failure -> {
                    tempFile.delete()
                    // The engine WRAPS backend exceptions (an audio-source failure among them)
                    // into Failure.cause instead of rethrowing — the AudioSourceException
                    // catch below would never fire for video exports and the localized errorCode
                    // was lost. Recover it here.
                    val audioCode = (outcome.cause as? AudioSourceException)?.code
                    fail(outcome.reason, audioCode)
                    return
                }
                BackendResult.Success, is BackendResult.AudioWarning -> Unit
            }
            onProgress(1, 2, context.getString(R.string.export_stage_validating))

            // 5. Validate the output separately from execution.
            val verdict = outputValidation.validate(
                outputPath = tempFile.absolutePath,
                expectedDurationUs = expectedDurationUs,
                frameRate = resolvedSettings.effectiveNominalFps,
                requireAudio = requireAudio,
            )
            val durationWarnings = when (verdict) {
                is ExportOutputValidation.Verdict.Rejected -> {
                    tempFile.delete()
                    fail(verdict.reason, ExportErrorCodes.OUTPUT_VALIDATION)
                    return
                }
                is ExportOutputValidation.Verdict.Accepted -> verdict.warnings
            }
            // The audio-mux degradation warning rides along with the duration
            // warnings so the user always SEES it next to the completed file.
            val allWarnings = durationWarnings + listOfNotNull(audioWarn)

            // 6. Copy to Movies/ClipForge; the publisher commits the row only
            // after the bytes have been copied and verified.
            onProgress(2, 3, context.getString(R.string.export_stage_publishing))
            val finalUri = publisher.publishVideo(tempFile)
            if (finalUri == null) {
                // The multi-hundred-MB temp file must not survive a failed publish —
                // cacheDir fills with orphaned exports otherwise.
                tempFile.delete()
                fail(
                    publisher.failureMessage("video", publisher.lastPublishFailure),
                    ExportErrorCodes.PUBLISH_FAILED,
                )
                return
            }
            // Keep the source file until publication is confirmed.
            tempFile.delete()

            _state.value = ExportState(
                state = State.COMPLETED,
                progress = 1f,
                backend = usedBackend,
                warnings = allWarnings,
                projectId = projectId,
                audioMissing = audioWarn != null,
                message = buildString {
                    append(
                        if (usedBackend == ExportBackendKind.GL_COMPOSITION) {
                            "Export complete (GL composition)"
                        } else {
                            "Export complete"
                        },
                    )
                    allWarnings.forEach { append(" ").append(it) }
                },
                outputFileUri = finalUri,
            )
            onProgress(2, 2, "Complete")
        } catch (_: CancellationException) {
            cleanupTemp()
            endExport { it.copy(state = State.CANCELLED, message = "Export cancelled") }
        } catch (e: AudioSourceException) {
            cleanupTemp()
            fail(e.message ?: "Export failed unexpectedly.", e.code)
        } catch (e: Exception) {
            cleanupTemp()
            fail(e.message ?: "Export failed unexpectedly.")
        } finally {
            // The gate is released on EVERY terminal path — success, failure, cancellation, or a crash
            // between state writes. Nothing can leave the repository stuck in RUNNING.
            synchronized(exportLock) {
                if (_state.value.state == State.RUNNING) {
                    _state.update {
                        it.copy(
                            state = State.FAILED,
                            message = "Export failed",
                            errorReason = _state.value.errorReason ?: "Export ended without a result.",
                        )
                    }
                }
            }
            gate.endLaunching()
        }
    }

    private suspend fun runAudioOnly(
        projectId: String,
        project: EditorProject,
        onProgress: (finished: Int, total: Int, message: String) -> Unit,
    ) {
        val outcome = audioOnly.run(project) { fraction, message ->
            // The final 100% callback fires before the COMPLETED state is written; a
            // blind update here would put it back to RUNNING and the finally guard
            // would then report the successful WAV as "Export failed".
            // Under the same gate as every other transition (cancel / reset race the mixdown).
            endExport {
                if (it.state == State.RUNNING) it.copy(state = State.RUNNING, progress = fraction, message = message)
                else it
            }
            onProgress((fraction * 100).toInt(), 100, message)
        }
        when (outcome) {
            is AudioOnlyExport.Outcome.Failed -> fail(outcome.reason, outcome.code)
            is AudioOnlyExport.Outcome.Success -> {
                endExport {
                    ExportState(
                        state = State.COMPLETED,
                        progress = 1f,
                        projectId = projectId,
                        message = outcome.message,
                        outputFileUri = outcome.outputUri,
                        isAudioOnly = true,   // P3.14: the completed artifact IS the audio WAV
                    )
                }
            }
        }
    }

    fun cancel() {
        exportJob?.cancel()
    }

    /** Returns to IDLE so the screen can offer a fresh start. */
    fun reset() {
        synchronized(exportLock) {
            // Reset while RUNNING would orphan the lock AND the job: refuse.
            if (_state.value.state != State.RUNNING) {
                _state.value = ExportState()
            }
        }
    }

    /**
     * Called when the Export screen is ENTERED for [projectId]. A terminal state
     * (COMPLETED/FAILED/CANCELLED) left over from a DIFFERENT project is cleared — the user must
     * not see project A's completion/failure UI on project B's screen.
     */
    fun ensureProjectScope(projectId: String) {
        synchronized(exportLock) {
            if (ExportProjectScope.shouldResetFor(_state.value, projectId)) {
                _state.value = ExportState()
            }
        }
    }

    private fun fail(reason: String, code: String? = null) {
        endExport {
            it.copy(
                state = State.FAILED,
                message = "Export failed",
                errorReason = reason,
                errorCode = code,
            )
        }
    }

    private fun cleanupTemp() {
        context.cacheDir.listFiles()?.filter { it.name.startsWith("export_") }?.forEach { it.delete() }
    }

    /**
     * The publish-failure message for BOTH export paths ("video" / "audio"): the leading
     * sentence plus — when the publisher recorded a failure — its detail in parentheses.
     */
    internal fun publishFailureMessage(kind: String, failure: Throwable?): String =
        publisher.failureMessage(kind, failure)

    /**
     * The honest free-space budget for an export: the MIN of the cacheDir volume (temp
     * encode/mix files) and the SHARED EXTERNAL volume the published output lands on
     * (MediaStore Movies//Music/ClipForge — NOT the app-specific dir the old check read).
     *
     * Volume lookup order: StorageManager's primary volume directory → the shared external
     * storage root → the app-specific external dir. When NO output volume can be determined
     * the budget falls back to cacheDir alone — an unknown volume must never fabricate 0
     * bytes (the old `?: 0L` refused EVERY export whenever getExternalFilesDir(null) was
     * null, e.g. during external-storage teardown on some OEMs).
     */
    open fun exportFreeBytes(): Long {
        val cacheFree = context.cacheDir.usableSpace
        val outputFree = outputVolumeFreeBytes() ?: return cacheFree
        return minOf(outputFree, cacheFree)
    }

    /** Free bytes on the shared external (MediaStore) volume; null when undeterminable. */
    private fun outputVolumeFreeBytes(): Long? {
        runCatching {
            val sm = context.getSystemService(Context.STORAGE_SERVICE)
                as? android.os.storage.StorageManager
            val primaryDir = sm?.storageVolumes
                ?.firstOrNull { it.isPrimary }?.directory
            val dir = primaryDir ?: Environment.getExternalStorageDirectory()
            if (dir != null) return android.os.StatFs(dir.absolutePath).availableBytes
        }
        return runCatching {
            context.getExternalFilesDir(null)?.freeSpace
        }.getOrNull()
    }
}

/**
 * The PURE cross-project stale-state rule (same pattern as [ExportLaunchGate]: no Android
 * types, JVM unit-tested in ExportProjectScopeTest, used by
 * [ExportRepository.ensureProjectScope]).
 */
object ExportProjectScope {
    fun shouldResetFor(current: ExportRepository.ExportState, enteringProjectId: String): Boolean =
        current.projectId != null &&
            current.projectId != enteringProjectId &&
            current.state != ExportRepository.State.RUNNING
}
