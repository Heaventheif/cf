package app.clipforge.feature.home

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.clipforge.core.model.command.AddImageClipCommand
import app.clipforge.core.model.command.AddVideoClipCommand
import app.clipforge.core.model.command.InitialProjectSetup
import app.clipforge.core.model.command.SetCanvasSizeCommand
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.ProjectArchivePort
import app.clipforge.core.model.ProjectRepository
import app.clipforge.core.model.ProjectSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import app.clipforge.core.model.probe.ProbeResult
import app.clipforge.core.model.project.EditorProject
import app.clipforge.feature.R

/**
 * Home ViewModel: minimal projects list (no search/favorites/templates), instant project
 * creation, delete/rename. All state via StateFlow.
 */
class HomeViewModel(
    application: Application,
    private val repository: ProjectRepository,
    private val archivePort: ProjectArchivePort,
    /**
     * P3.14: injected media prober (AppDependencies supplies the app-wide instance) —
     * A prober was rebuilt on EVERY video creation, re-instantiating
     * the MediaCodec/MediaMetadataRetriever machinery each time.
     */
    private val mediaProber: app.clipforge.media.api.MediaProbing,
) : AndroidViewModel(application) {

    data class UiState(
        val loading: Boolean = false,   // was `true` and never cleared -> the home screen spun forever
        val newlyCreatedId: String? = null,
        val message: String? = null,
        /**
         * The busy banner for multi-GB archive ZIP operations — "Archiving…/Importing…" so the
         * (possibly minutes- long) SAF stream never looks like a frozen app.
         */
        val busy: Boolean = false,
        /** Archive success feedback (media count + skipped files) — consumed by the Home snackbar. */
        val archiveResult: ProjectArchivePort.ArchiveResult? = null,
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState

    /**
     * Assembles each new project's initial state on a STANDALONE session whose history is
     * throwaway.
     */
    private val initialSetup = InitialProjectSetup()

    val projects: StateFlow<List<ProjectSummary>> = repository.observeSummaries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Instant Project Creation: create + add media + open, no wizard. */
    fun createProjectFromVideo(uri: Uri) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loading = true)
            try {
                val probe = mediaProber.probe(uri.toString())
                if (!probe.isSupported) {
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        message = probe.unsupportedReason ?: getApplication<Application>().getString(app.clipforge.feature.R.string.error_file_unusable),
                    )
                    return@launch
                }
                // The initial state is BUILT first on a standalone EditingSession (its history is throwaway —
                // the creation steps must not end up on the Undo stack) and only the finished project is
                // handed to the repository, which opens the live session with an EMPTY history.
                val pickedName = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    app.clipforge.feature.editor.queryDisplayName(getApplication<Application>().contentResolver, uri)
                }
                val project = initialSetup.build(autoName()) { fresh ->
                    val source = VideoSource(
                        id = "src-${fresh.metadata.projectId.take(8)}",
                        uri = uri.toString(),
                        displayName = pickedName ?: probe.displayName(),
                        durationUs = probe.durationUs,
                        width = probe.width,
                        height = probe.height,
                        fps = probe.fps,
                        rotationDegrees = probe.rotationDegrees,
                        hasAudio = probe.hasAudio,
                        mimeType = probe.videoMimeType ?: "video/mp4",
                    )
                    listOf(AddVideoClipCommand(source))
                }
                repository.createInitial(project)
                _uiState.value = _uiState.value.copy(loading = false, newlyCreatedId = project.metadata.projectId)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                // Parity with createProjectFromImage: a failed create must show
                // a message, not crash the process (I/O errors surface here).
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    message = getApplication<Application>().getString(app.clipforge.feature.R.string.error_create_project, e.message ?: e.javaClass.simpleName),
                )
            }
        }
    }

    /**
     * New project whose canvas is an IMAGE: the canvas takes the picture's size (EXIF orientation
     * respected) and the picture becomes the first clip.
     */
    fun createProjectFromImage(uri: Uri) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loading = true)
            try {
                val (w, h) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    readImageSize(uri)
                }
                if (w <= 0 || h <= 0) {
                    _uiState.value = _uiState.value.copy(loading = false, message = getApplication<Application>().getString(app.clipforge.feature.R.string.error_image_unreadable))
                    return@launch
                }
                // Standalone session first, repository second — see createProjectFromVideo. The picture
                // becomes the first clip and sets the canvas; nothing of it lands on the Undo stack.
                val pickedName = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    app.clipforge.feature.editor.queryDisplayName(getApplication<Application>().contentResolver, uri)
                }
                val project = initialSetup.build(autoName()) { fresh ->
                    val source = ImageSource(
                        id = "img-${fresh.metadata.projectId.take(8)}",
                        uri = uri.toString(),
                        displayName = pickedName ?: uri.lastPathSegment ?: "image",
                        width = w,
                        height = h,
                        // Same guard as MediaImportController: a throwing getType (provider gone /
                        // grant revoked) must not fail project creation when a safe default exists.
                        mimeType = runCatching {
                            getApplication<Application>().contentResolver.getType(uri)
                        }.getOrNull() ?: "image/jpeg",
                    )
                    // Canvas = the image, long side capped at 1920 (keeps preview/export light).
                    val scale = minOf(1f, 1920f / maxOf(w, h))
                    listOf(
                        AddImageClipCommand(source),
                        SetCanvasSizeCommand((w * scale).toInt(), (h * scale).toInt()),
                    )
                }
                repository.createInitial(project)
                _uiState.value = _uiState.value.copy(loading = false, newlyCreatedId = project.metadata.projectId)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    message = getApplication<Application>().getString(app.clipforge.feature.R.string.error_create_project, e.message ?: e.javaClass.simpleName),
                )
            }
        }
    }

    /** Displayed (EXIF-rotated) image size without decoding the pixels. */
    private fun readImageSize(uri: Uri): Pair<Int, Int> {
        val cr = getApplication<Application>().contentResolver
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
        var w = opts.outWidth
        var h = opts.outHeight
        val orientation = runCatching {
            cr.openInputStream(uri)?.use {
                android.media.ExifInterface(it).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL,
                )
            }
        }.getOrNull()
        if (orientation == android.media.ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == android.media.ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == android.media.ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == android.media.ExifInterface.ORIENTATION_TRANSVERSE
        ) { val t = w; w = h; h = t }
        return w to h
    }

    fun deleteProject(id: String) {
        viewModelScope.launch {
            // P3.12: a repository failure (SQLite full/disk I/O) surfaces as a UI message,
            // never a crash that kills the Home list mid-gesture.
            try {
                repository.delete(id)   // deletes app files only, never user media.
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(message = e.message ?: getApplication<Application>().getString(app.clipforge.feature.R.string.error_delete_failed))
            }
        }
    }

    fun renameProject(id: String, name: String) {
        viewModelScope.launch {
            try {
                repository.rename(id, name)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(message = e.message ?: getApplication<Application>().getString(app.clipforge.feature.R.string.error_rename_failed))
            }
        }
    }

    fun consumeNewlyCreated() {
        _uiState.value = _uiState.value.copy(newlyCreatedId = null)
    }

    /** Archives [projectId] (project + media) to [uri] as a .clipforge zip. */
    fun archiveProject(projectId: String, uri: Uri) {
        viewModelScope.launch {
            // multi-GB SAF streams take minutes — show a busy banner.
            _uiState.value = _uiState.value.copy(busy = true)
            var result: ProjectArchivePort.ArchiveResult? = null
            try {
                val app = getApplication<Application>()
                // Flush the ACTIVE session first: loadSnapshot reads the file on disk, so an
                // edit whose debounced autosave had not landed yet (or whose last flush failed)
                // would otherwise be archived as the OLDER state while reporting success.
                // saveNow persists the live session without swapping it; a failed flush throws
                // and the archive is reported as failed instead of shipping stale content.
                repository.saveNow()
                // P3.12: READ-ONLY load for archiving — archiveProject must never mutate the
                // repository's ACTIVE editing session (open() flushes/swaps it); loadSnapshot
                // reads the file without touching the session at all.
                val project = snapshotForArchive(projectId)
                archiveOutput(uri).use { out -> result = archivePort.archive(project, out) }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                // M31: cancellation (scope cleared) is not an archive failure.
                discardPartialArchive(uri)
                throw ce
            } catch (e: Exception) {
                discardPartialArchive(uri)
                _uiState.value = _uiState.value.copy(message = e.message ?: getApplication<Application>().getString(app.clipforge.feature.R.string.error_archive_failed))
            }
            // COMPLETION FEEDBACK (Phase 4): the archive used to end in silence — the banner
            // vanished and nothing said whether the file was complete or files were skipped.
            result?.let { r -> _uiState.value = _uiState.value.copy(archiveResult = r) }
            _uiState.value = _uiState.value.copy(busy = false)
        }
    }

    /** The project to archive, or an exception the user sees: an unreadable project used to end in silence. */
    private suspend fun snapshotForArchive(projectId: String): EditorProject =
        repository.loadSnapshot(projectId)
            ?: throw java.io.IOException(getApplication<Application>().getString(R.string.error_archive_failed))

    /** The stream to write the archive to; a provider that hands back none is a reported failure. */
    private fun archiveOutput(uri: Uri): java.io.OutputStream =
        getApplication<Application>().contentResolver.openOutputStream(uri, "w")
            ?: throw java.io.IOException("The selected location could not be opened for writing.")

    /** The archive's bytes; a provider that hands back no stream is a reported failure, not a silent no-op. */
    private fun archiveInput(uri: Uri): java.io.InputStream =
        getApplication<Application>().contentResolver.openInputStream(uri)
            ?: throw java.io.IOException(getApplication<Application>().getString(R.string.error_import_failed))

    /** Best effort: a failed archive must not stay behind looking like a backup. */
    private fun discardPartialArchive(uri: Uri) {
        runCatching {
            android.provider.DocumentsContract.deleteDocument(
                getApplication<Application>().contentResolver, uri,
            )
        }
    }

    /** Imports a .clipforge archive as a NEW project. */
    fun importArchive(uri: Uri) {
        viewModelScope.launch {
            // Same busy banner as archiving (the import streams and re-links every media file).
            _uiState.value = _uiState.value.copy(busy = true)
            try {
                archiveInput(uri).use { stream ->
                    val result = archivePort.import(stream, repository)
                    _uiState.value = _uiState.value.copy(newlyCreatedId = result.project.metadata.projectId)
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(message = e.message ?: getApplication<Application>().getString(app.clipforge.feature.R.string.error_import_failed))
            }
            _uiState.value = _uiState.value.copy(busy = false)
        }
    }

    fun consumeMessage() {
        _uiState.value = _uiState.value.copy(message = null)
    }

    /** Consumed once the Home snackbar has shown the archive completion. */
    fun consumeArchiveResult() {
        _uiState.value = _uiState.value.copy(archiveResult = null)
    }

    /**
     * Locale-aware default name, unique per day: "Project Dec 17", "Project Dec 17 (2)"…
     * (date-only, Locale.US names collided every same-day project into one identical name).
     */
    private suspend fun autoName(): String {
        val date = java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault())
            .format(java.util.Date())
        // Phase 4.3: the auto name is LOCALIZED (the hardcoded "Project <date>" showed
        // English in the Arabic locale).
        val base = getApplication<Application>().getString(
            app.clipforge.feature.R.string.project_auto_name, date,
        )
        val existing = runCatching {
            repository.observeSummaries().first()
        }.getOrDefault(emptyList()).map { it.name }.toSet()
        if (base !in existing) return base
        var n = 2
        while ("$base ($n)" in existing) n++
        return "$base ($n)"
    }

    private fun app.clipforge.core.model.probe.ProbeResult.displayName(): String =
        uri.substringAfterLast('/').ifBlank { "video.mp4" }

    companion object {
        fun factory(
            app: Application,
            repository: ProjectRepository,
            archivePort: ProjectArchivePort,
            mediaProber: app.clipforge.media.api.MediaProbing,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return HomeViewModel(app, repository, archivePort, mediaProber) as T
            }
        }
    }
}
