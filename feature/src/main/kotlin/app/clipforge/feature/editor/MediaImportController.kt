package app.clipforge.feature.editor

import app.clipforge.core.model.command.AddAudioClipCommand
import app.clipforge.core.model.command.AddVideoClipCommand
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.VideoSource
import app.clipforge.feature.R
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * MediaImportController: the media-import pipeline extracted from EditorViewModel — video
 * / image / PiP / audio probing, SRT/VTT subtitle import and the Media-Bin re-insert dispatch.
 */
class MediaImportController(
    private val env: EditorContext,
    private val session: EditorSessionAccess,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<UiState>,
    /** Id of the loaded editor project; imports are refused when it changes. */
    private val projectId: () -> String?,
    private val edits: EditorEditCommands,
    private val selection: EditorSelectionAccess,
    private val playback: EditorPlaybackAccess,
    /** Dispatcher for media probing/I-O; tests inject a TestDispatcher. */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    /** Subtitle file import/export lives in its own controller; these methods delegate. */
    private val subtitles = SubtitleImportController(
        env = env,
        session = session,
        scope = scope,
        state = state,
        projectId = projectId,
        edits = edits,
        ioDispatcher = ioDispatcher,
    )

    /** Writes the serialized subtitles to [uri] (user-picked via CreateDocument). */
    fun saveSubtitlesTo(uri: android.net.Uri) = subtitles.saveSubtitlesTo(uri)

    /** Imports an SRT/VTT file as cues on the subtitle track (undoable). */
    fun importSubtitles(uri: android.net.Uri) = subtitles.importSubtitles(uri)

    /**
     * Imports a video into the CURRENT project (editor-level import for empty or existing
     * projects).
     */
    fun importVideo(uri: android.net.Uri, pip: Boolean = false) {
        val pid = projectId() ?: return
        scope.launch {
            state.update { it.copy(importing = true, errorMessage = null) }
            try {
                val probe = env.prober().probe(uri.toString())
                val pickedName = kotlinx.coroutines.withContext(ioDispatcher) { env.displayNameOf(uri) }
                if (!probe.isSupported) {
                    state.update { it.copy(
                        errorMessage = probe.unsupportedReason ?: env.string(R.string.error_file_unusable),
                    ) }
                    return@launch
                }
                // The session for this project must be active (loadProject guaranteed it).
                if (session.liveProject() == null || session.activeSessionProjectId() != pid) {
                    state.update { it.copy(
                        errorMessage = env.string(R.string.error_session_lost),
                    ) }
                    return@launch
                }
                val source = VideoSource(
                    id = newSourceId("src"),
                    uri = uri.toString(),
                    displayName = pickedName
                        ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "video.mp4" } ?: "video.mp4",
                    durationUs = probe.durationUs,
                    width = probe.width,
                    height = probe.height,
                    fps = probe.fps,
                    rotationDegrees = probe.rotationDegrees,
                    hasAudio = probe.hasAudio,
                    mimeType = probe.videoMimeType ?: "video/mp4",
                )
                val sessionProject = session.liveProject()
                if (pip && sessionProject != null) {
                    // ONE undoable step: add + the standard PiP transform as a CompositeCommand.
                    // The clip id is known WITHOUT executing: the Add commands stamp their id once
                    // per instance and REUSE it on every execute, so a dry-run on a scratch copy
                    // of the project yields the id the real (composite) execute will use.
                    val pipTrackId = newPipTrackId()
                    val add = AddVideoClipCommand(
                        source, trackId = pipTrackId,
                        timelineStartUs = playback.currentPositionUs(),
                    )
                    add.execute(sessionProject.copy())   // dry-run: stamps addedClipId, result discarded
                    val clipId = add.addedClipId() ?: return@launch
                    edits.edit(
                        app.clipforge.core.model.command.CompositeCommand(
                            "add PiP clip ${source.displayName}",
                            listOf(
                                add,
                                app.clipforge.core.model.command.SetTransformCommand(
                                    clipId,
                                    STANDARD_PIP_PLACEMENT,
                                ),
                            ),
                        ),
                    )
                } else {
                    // Respect the placement mode + live playhead (same contract as Media Bin).
                    val start = playback.currentPositionUs()
                    val cmd = withPlacementMode(
                        AddVideoClipCommand(source, timelineStartUs = start),
                        targetTrackId = "track-1", startUs = start, clipDurationUs = probe.durationUs,
                    )
                    edits.edit(cmd)
                    selectInsertedClip(cmd)
                }
                // NOTE: no onImported(loadIntoPreview) here — editCommand already ran
                // refreshFromSession() + reloadPreview() on the SAME session project, so a
                // second full derived-state rebuild duplicated the work (and raced the first
                // one's generation guard).
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Exception) {
                // A throwing probe must show an error, not crash viewModelScope.
                state.update { it.copy(errorMessage = env.string(R.string.error_file_unusable)) }
            } finally {
                // EVERY exit path clears the spinner — the old early returns (unsupported
                // probe, lost session, a dry-run that stamped no clip id) leaked
                // importing=true and permanently disabled the import UI.
                state.update { it.copy(importing = false) }
            }
        }
    }

    /**
     * PIP entry point: ONE picker for video or image. When the MIME does not decide, PROBE the
     * content (off the main thread — real I/O): a supported video probe routes to the video PiP;
     * anything else falls to the image path, whose own header decode validates it.
     */
    fun importPip(uri: android.net.Uri) {
        val mime = env.mimeTypeOf(uri).orEmpty()
        if (mime.startsWith("video/")) {
            importVideo(uri, pip = true)
            return
        }
        if (mime.startsWith("image/")) {
            importImage(uri, asOverlay = false, pip = true)
            return
        }
        // The probe is slow: a project switched meanwhile must not receive this import.
        val pid = projectId() ?: return
        scope.launch {
            state.update { it.copy(importing = true, errorMessage = null) }
            val probe = try {
                kotlinx.coroutines.withContext(ioDispatcher) {
                    runCatching {
                        env.prober().probe(uri.toString())
                    }.getOrNull()
                }
            } finally {
                // Reset BEFORE delegating: the delegate owns the flag from here, and a later
                // reset would hide the spinner while its own import is still running.
                state.update { it.copy(importing = false) }
            }
            if (projectId() != pid) {
                state.update { it.copy(errorMessage = env.string(R.string.error_session_lost)) }
                return@launch
            }
            if (probe != null && probe.isSupported && probe.videoMimeType != null) {
                importVideo(uri, pip = true)
            } else {
                importImage(uri, asOverlay = false, pip = true)
            }
        }
    }

    /** Imports an audio file as a new audio clip at the playhead. */
    fun importAudio(uri: android.net.Uri) {
        val pid = projectId() ?: return
        scope.launch {
            state.update { it.copy(importing = true, errorMessage = null) }
            try {
                val probe = env.prober().probe(uri.toString())
                val pickedName = kotlinx.coroutines.withContext(ioDispatcher) { env.displayNameOf(uri) }
                if (!probe.isSupported || !probe.hasAudio) {
                    // Prefer the prober's concrete reason (missing track, unknown codec, open
                    // failure) over the generic "cannot use this audio file" string so the user
                    // can tell a permission/URI problem from an unsupported format.
                    val detail = probe.unsupportedReason
                        ?: if (!probe.hasAudio) "No audio track found in this file." else null
                    state.update { it.copy(
                        errorMessage = detail ?: env.string(R.string.error_audio_unusable),
                    ) }
                    return@launch
                }
                if (session.activeSessionProjectId() != pid) {
                    state.update { it.copy(
                        errorMessage = env.string(R.string.error_session_lost),
                    ) }
                    return@launch
                }
                val source = AudioSource(
                    id = newSourceId("asrc"),
                    uri = uri.toString(),
                    displayName = pickedName
                        ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "audio" } ?: "audio",
                    durationUs = probe.durationUs,
                    mimeType = probe.audioMimeType ?: "audio/mpeg",
                )
                edits.edit(AddAudioClipCommand(source, timelineStartUs = playback.currentPositionUs()))
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                state.update { it.copy(
                    errorMessage = e.message?.takeIf { it.isNotBlank() }
                        ?: env.string(R.string.error_audio_unusable),
                ) }
            } finally {
                // A throwing probe (provider gone mid-query) must not strand importing=true.
                state.update { it.copy(importing = false) }
            }
        }
    }

    /**
     * Imports an image into the CURRENT project from the editor: placed as a still clip on the
     * main video track at the playhead (append when the playhead is past the end).
     */
    fun importImage(
        uri: android.net.Uri,
        asOverlay: Boolean = false,
        pip: Boolean = false,
        placement: app.clipforge.core.model.project.Transform = STANDARD_PIP_PLACEMENT,
    ) {
        val isGif = env.mimeTypeOf(uri) == "image/gif" || uri.path?.endsWith(".gif", true) == true
        if (isGif && !asOverlay) {
            val pid = projectId() ?: return
            scope.launch {
                state.update { it.copy(importing = true, errorMessage = null) }
                val video = try {
                    kotlinx.coroutines.withContext(ioDispatcher) { env.gifAsVideo(uri) }
                } finally {
                    state.update { it.copy(importing = false) }
                }
                when {
                    projectId() != pid ->
                        state.update { it.copy(errorMessage = env.string(R.string.error_session_lost)) }
                    video != null -> importVideo(video, pip = pip)
                    else -> importStillImage(uri, asOverlay, pip, placement)
                }
            }
            return
        }
        importStillImage(uri, asOverlay, pip, placement)
    }

    /**
     * Adds the still image at [uri] to the project's media sources WITHOUT a clip (the cutout
     * background) and hands the source to [onReady] on the main thread.
     */
    fun importImageSource(
        uri: android.net.Uri,
        onReady: (app.clipforge.core.model.project.ImageSource) -> Unit,
    ) {
        val pid = projectId() ?: return
        scope.launch {
            state.update { it.copy(importing = true, errorMessage = null) }
            try {
                probeImage(uri, pid)?.let(onReady)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                state.update { it.copy(
                    errorMessage = env.string(R.string.error_image_import, e.message ?: e.javaClass.simpleName),
                ) }
            } finally {
                state.update { it.copy(importing = false) }
            }
        }
    }

    /** Reads the picked image's size and name off the main thread; null (with an error shown) when unusable. */
    private suspend fun probeImage(uri: android.net.Uri, pid: String): app.clipforge.core.model.project.ImageSource? {
        val (w, h) = kotlinx.coroutines.withContext(ioDispatcher) { readImageSize(env, uri) }
        val pickedName = kotlinx.coroutines.withContext(ioDispatcher) { env.displayNameOf(uri) }
        if (w <= 0 || h <= 0) {
            state.update { it.copy(
                errorMessage = env.string(R.string.error_image_unreadable),
            ) }
            return null
        }
        if (session.activeSessionProjectId() != pid) {
            state.update { it.copy(
                errorMessage = env.string(R.string.error_session_lost),
            ) }
            return null
        }
        return app.clipforge.core.model.project.ImageSource(
            id = newSourceId("img"),
            uri = uri.toString(),
            displayName = pickedName
                ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "image" } ?: "image",
            width = w,
            height = h,
            // getType can THROW (provider gone / grant revoked / an OEM provider that
            // refuses the query — Robolectric's unregistered URIs throw too) — a mime
            // sniff must never fail the whole import when a safe default exists.
            mimeType = env.mimeTypeOf(uri) ?: "image/jpeg",
        )
    }

    private fun importStillImage(
        uri: android.net.Uri,
        asOverlay: Boolean,
        pip: Boolean,
        placement: app.clipforge.core.model.project.Transform,
    ) {
        val pid = projectId() ?: return
        scope.launch {
            state.update { it.copy(importing = true, errorMessage = null) }
            try {
                val source = probeImage(uri, pid) ?: return@launch
                val project = session.liveProject()
                // Through editCommand — the ONE gated path.
                if (asOverlay) {
                    edits.edit(
                        app.clipforge.core.model.command.AddOverlayClipCommand(
                            source, timelineStartUs = playback.currentPositionUs(),
                        ),
                    )
                } else if (pip && project != null) {
                    // ONE undoable step (same composite contract as the video PiP import).
                    val pipTrackId = newPipTrackId()
                    val add = app.clipforge.core.model.command.AddImageClipCommand(
                        source,
                        trackId = pipTrackId,
                        timelineStartUs = playback.currentPositionUs(),
                    )
                    add.execute(project.copy())   // dry-run: stamps addedClipId, result discarded
                    val clipId = add.addedClipId() ?: return@launch
                    edits.edit(
                        app.clipforge.core.model.command.CompositeCommand(
                            "add PiP image ${source.displayName}",
                            listOf(
                                add,
                                // The caller's placement (default STANDARD_PIP_PLACEMENT); the
                                // parameter used to be ignored in favor of a hardcoded copy.
                                app.clipforge.core.model.command.SetTransformCommand(clipId, placement),
                            ),
                        ),
                    )
                } else {
                    edits.edit(
                        app.clipforge.core.model.command.AddImageClipCommand(
                            source,
                            timelineStartUs = playback.currentPositionUs().coerceAtMost(
                                session.liveProject()?.timeline?.durationUs ?: 0L,
                            ),
                        ),
                    )
                }
                // NOTE: no onImported(loadIntoPreview) — editCommand already refreshed the
                // session UI state (same rationale as importVideo).
            } catch (ce: kotlinx.coroutines.CancellationException) {
                // M22: cancellation is not an import failure — never show it as an error banner.
                throw ce
            } catch (e: Exception) {
                state.update { it.copy(
                    errorMessage = env.string(R.string.error_image_import, e.message ?: e.javaClass.simpleName),
                ) }
            } finally {
                // Every exit path clears the spinner (the early returns above used to leak
                // importing=true when they skipped the old tail write).
                state.update { it.copy(importing = false) }
            }
        }
    }

    /** Re-inserts an already imported source at the playhead (Media Bin). */
    fun insertFromMediaBin(entry: MediaBinEntry) {
        val pid = projectId() ?: return
        val project = session.liveProject() ?: return
        val start = playback.currentPositionUs()
        when (entry.kind) {
            // Through editCommand — the ONE gated path (the direct repository.edit calls bypassed the
            // TrackLockGate on the TARGET track of the placement composite).
            "video" -> project.mediaSources.videos.firstOrNull { it.id == entry.sourceId }?.let { src ->
                val cmd = withPlacementMode(
                    AddVideoClipCommand(src, timelineStartUs = start),
                    targetTrackId = "track-1", startUs = start, clipDurationUs = src.durationUs,
                )
                edits.edit(cmd)
                selectInsertedClip(cmd)
            }
            "image" -> project.mediaSources.images.firstOrNull { it.id == entry.sourceId }?.let { src ->
                val cmd = withPlacementMode(
                    app.clipforge.core.model.command.AddImageClipCommand(src, timelineStartUs = start),
                    targetTrackId = "track-1", startUs = start,
                    clipDurationUs = app.clipforge.core.model.command.AddImageClipCommand.DEFAULT_IMAGE_DURATION_US,
                )
                edits.edit(cmd)
                selectInsertedClip(cmd)
            }
            "audio" -> project.mediaSources.audio.firstOrNull { it.id == entry.sourceId }?.let { src ->
                val cmd = withPlacementMode(
                    AddAudioClipCommand(src, timelineStartUs = start),
                    targetTrackId = "audio-1", startUs = start, clipDurationUs = src.durationUs,
                )
                edits.edit(cmd)
                selectInsertedClip(cmd)
            }
        }
        // M22: no onImported(loadIntoPreview) — editCommand already refreshed the session UI
        // state and reloaded the preview (same rationale as importVideo).
    }

    /**
     * re-insert an already-imported source as a small PiP layer (own video track + the standard
     * PiP transform) — same picker-free path the new-media import uses. ONE undoable composite.
     */
    fun insertFromMediaBinAsPip(entry: MediaBinEntry) {
        val project = session.liveProject() ?: return
        val start = playback.currentPositionUs()
        val pipTrackId = "pip-${System.nanoTime()}"
        val add: EditingCommand = when (entry.kind) {
            "video" -> project.mediaSources.videos.firstOrNull { it.id == entry.sourceId }?.let { src ->
                AddVideoClipCommand(src, trackId = pipTrackId, timelineStartUs = start)
            }
            "image" -> project.mediaSources.images.firstOrNull { it.id == entry.sourceId }?.let { src ->
                app.clipforge.core.model.command.AddImageClipCommand(src, trackId = pipTrackId, timelineStartUs = start)
            }
            else -> null   // audio has no picture-in-picture
        } ?: return
        // Dry-run on a scratch copy stamps the Add command's clip id (reused on the real
        // execute inside the composite) — add + PiP transform land as ONE undo entry.
        add.execute(project.copy())
        val clipId = when (add) {
            is AddVideoClipCommand -> add.addedClipId()
            is app.clipforge.core.model.command.AddImageClipCommand -> add.addedClipId()
            else -> null
        } ?: return
        edits.edit(
            app.clipforge.core.model.command.CompositeCommand(
                "insert PiP ${entry.label}",
                listOf(
                    add,
                    app.clipforge.core.model.command.SetTransformCommand(
                        clipId,
                        app.clipforge.core.model.project.Transform(positionX = 0.74f, positionY = 0.26f, scale = 0.45f),
                    ),
                ),
            ),
        )
        // M22: no redundant onImported here (see insertFromMediaBin).
    }

    /** Downloads [input]'s link into this project's media folder, then imports it. */
    fun downloadMedia(input: String) {
        val pid = session.activeSessionProjectId() ?: return
        if (state.value.importing) return
        val link = MediaDownloader.extractLink(input)
        if (link == null) {
            state.update { it.copy(errorMessage = env.string(R.string.error_bad_link)) }
            return
        }
        state.update { it.copy(importing = true, errorMessage = null) }
        scope.launch {
            try {
                val media = kotlinx.coroutines.withContext(ioDispatcher) {
                    MediaDownloader.download(link, env.importedMediaDir(pid))
                }
                if (session.activeSessionProjectId() != pid) {
                    media.file.delete()
                    state.update { it.copy(importing = false) }
                    return@launch
                }
                val uri = android.net.Uri.fromFile(media.file)
                state.update { it.copy(importing = false) }
                when {
                    media.mimeType.startsWith("audio/") -> importAudio(uri)
                    media.mimeType.startsWith("image/") -> importImage(uri)
                    else -> importVideo(uri)
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                state.update {
                    it.copy(
                        importing = false,
                        errorMessage = env.string(R.string.error_download, e.message ?: e.javaClass.simpleName),
                    )
                }
            }
        }
    }

    /** Selects the clip an INSERT placement just added (the command exposes its id). */
    private fun selectInsertedClip(cmd: EditingCommand) {
        val id = (cmd as? app.clipforge.core.model.command.InsertAtPlayheadCommand)?.insertedClipId
            ?: return
        selection.selectClip(id)
    }

    /**
     * Wraps a placement command with the active insertion mode: "insert" splits the straddling
     * clip on the target track at the playhead, shifts later clips right and adds the new clip
     * as ONE undoable step; "overwrite" clears the target range first.
     */
    private fun withPlacementMode(
        addCommand: EditingCommand,
        targetTrackId: String,
        startUs: Long,
        clipDurationUs: Long,
    ): EditingCommand = when (state.value.insertionMode) {
        "insert" -> app.clipforge.core.model.command.InsertAtPlayheadCommand(
            trackId = targetTrackId,
            startUs = startUs,
            newClipDurationUs = clipDurationUs,
            add = addCommand,
        )
        "overwrite" -> app.clipforge.core.model.command.CompositeCommand(
            "overwrite at playhead",
            listOf(
                app.clipforge.core.model.command.DeleteRangeOnTrackCommand(
                    targetTrackId, startUs, startUs + clipDurationUs,
                ),
                addCommand,
            ),
        )
        else -> addCommand
    }
}
