package app.clipforge.feature.editor

import app.clipforge.core.model.subtitles.SubtitleWriter
import app.clipforge.feature.R
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * SubtitleImportController: SRT/VTT subtitle import and export (extracted from
 * MediaImportController to keep the media import pipeline small).
 */
internal class SubtitleImportController(
    private val env: EditorContext,
    private val session: EditorSessionAccess,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<UiState>,
    private val projectId: () -> String?,
    private val edits: EditorEditCommands,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    /** Pure read model used to serialize subtitle cues (no text measurement needed). */
    private val inspector = TimelineSelectionInspector()

    /** Writes the serialized subtitles to [uri] (user-picked via CreateDocument). */
    fun saveSubtitlesTo(uri: android.net.Uri) {
        scope.launch {
            // Same guard as the image import: a throwing getType (provider gone / grant
            // revoked / Robolectric's unregistered URIs) must not fail the SAVE — the
            // extension fallback below still decides the format.
            val type = env.mimeTypeOf(uri)
            val format = if ((type ?: "").contains("vtt", ignoreCase = true) ||
                uri.toString().endsWith(".vtt", ignoreCase = true)
            ) {
                SubtitleWriter.Format.VTT
            } else {
                SubtitleWriter.Format.SRT
            }
            val text = inspector.subtitlesAsText(session.currentProject(), format)
            if (text == null) {
                state.update { it.copy(errorMessage = env.string(R.string.error_no_cues_to_save)) }
                return@launch
            }
            // try/catch: an openWrite()/write() I/O failure (provider revoked the grant
            // mid-save, disk full) crashed the whole viewModelScope — surface it as the
            // SAME "could not save" message instead.
            val written = try {
                kotlinx.coroutines.withContext(ioDispatcher) {
                    env.openWrite(uri)?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                    } != null
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!written) {
                state.update { it.copy(errorMessage = env.string(R.string.error_subtitle_write)) }
            }
        }
    }

    /** Imports an SRT/VTT file as cues on the subtitle track (undoable). */
    fun importSubtitles(uri: android.net.Uri) {
        val pid = projectId() ?: return
        scope.launch {
            state.update { it.copy(importing = true, errorMessage = null) }
            try {
                var tooLarge = false
                val content = try {
                    kotlinx.coroutines.withContext(ioDispatcher) {
                        env.openRead(uri)?.use { stream ->
                            val bytes = readCapped(stream, MAX_SUBTITLE_BYTES)
                            tooLarge = bytes == null
                            bytes?.toString(Charsets.UTF_8)
                        }
                    }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                }
                if (content == null) {
                    state.update { it.copy(
                        errorMessage = env.string(
                            if (tooLarge) R.string.error_subtitle_too_large
                            else R.string.error_subtitle_unreadable,
                        ),
                    ) }
                    return@launch
                }
                if (session.activeSessionProjectId() != pid) {
                    state.update { it.copy(
                        errorMessage = env.string(R.string.error_session_lost),
                    ) }
                    return@launch
                }
                val parsed = app.clipforge.core.model.subtitles.SubtitleParser.parse(content)
                if (parsed.isEmpty) {
                    state.update { it.copy(
                        errorMessage = env.string(R.string.error_subtitle_no_cues),
                    ) }
                    return@launch
                }
                edits.edit(
                    app.clipforge.core.model.command.ImportSubtitlesCommand(parsed.cues),
                )
            } finally {
                // A throwing parse must not strand importing=true.
                state.update { it.copy(importing = false) }
            }
        }
    }
}
