package app.clipforge.feature.editor

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch

/** The Subtitles panel's export pair: the edited cues written as WebVTT or SRT. */
internal class SubtitleExport(val asVtt: () -> Unit, val asSrt: () -> Unit)

/**
 * Every activity-result launcher behind the editor's single add button, plus the subtitle export
 * pair the Subtitles panel owns. Each picker takes the persistable read grant when the provider
 * offers one and never blocks the import when it does not (the media still plays this session; the
 * relink flow handles the rest).
 */
internal class EditorMediaPickers(
    val video: () -> Unit,
    val image: () -> Unit,
    /** A video or photo placed as a small overlay layer (PiP). */
    val overlay: () -> Unit,
    val music: () -> Unit,
    /** The audio track of a picked video, as a music clip. */
    val audioFromVideo: () -> Unit,
    val subtitleFile: () -> Unit,
    /** A photo whose subject is cut out and added as an overlay layer. */
    val cutout: () -> Unit,
    /** True while a cutout is running; the cutout tile stays disabled meanwhile. */
    val cutoutBusy: State<Boolean>,
    val subtitleExport: SubtitleExport,
) {
    /** Runs the picker of [target]; the text, sticker and draw targets open panels instead. */
    fun launch(target: AddTarget) {
        when (target) {
            AddTarget.VIDEO -> video()
            AddTarget.IMAGE -> image()
            AddTarget.TEXT,
            AddTarget.STICKERS,
            AddTarget.DRAW -> Unit
            AddTarget.SUBTITLE_FILE -> subtitleFile()
            AddTarget.MUSIC -> music()
            AddTarget.OVERLAY -> overlay()
            AddTarget.CUTOUT -> cutout()
            AddTarget.AUDIO_FROM_VIDEO -> audioFromVideo()
        }
    }
}

@Composable
internal fun rememberEditorMediaPickers(viewModel: EditorViewModel): EditorMediaPickers {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val failedCutout = app.clipforge.feature.R.string.remove_background_failed
    val cutoutBusy = remember { mutableStateOf(false) }

    fun grant(uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (e: Exception) {
            // The uri stays out of the log: it can carry a private path or a signed token.
            android.util.Log.w(
                "ClipForgeMedia",
                "Persistable URI permission NOT granted (scheme ${uri.scheme?.lowercase() ?: "none"}) — the media " +
                    "imports now, but may need relinking after a restart. (${e.javaClass.simpleName})",
            )
        }
    }

    val pickVideo =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                grant(uri)
                viewModel.importVideo(uri)
            }
        }
    val pickImage =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                grant(uri)
                viewModel.importImage(uri)
            }
        }
    val pickOverlay =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                grant(uri)
                viewModel.importPip(uri)
            }
        }
    val pickAudio =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                grant(uri)
                viewModel.importAudio(uri)
            }
        }
    val pickSubtitles =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                grant(uri)
                viewModel.importSubtitles(uri)
            }
        }
    val saveVtt =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/vtt")) { uri
            ->
            if (uri != null) viewModel.saveSubtitlesTo(uri)
        }
    val saveSrt =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/x-subrip")
        ) { uri ->
            if (uri != null) viewModel.saveSubtitlesTo(uri)
        }
    // The cutout decodes + segments off the main thread, then imports the PNG as a layer.
    val pickCutoutSource =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                cutoutBusy.value = true
                scope.launch {
                    val cut = removeBackground(context.applicationContext, uri)
                    cutoutBusy.value = false
                    if (cut != null) {
                        viewModel.importPip(cut)
                    } else {
                        android.widget.Toast.makeText(
                                context,
                                failedCutout,
                                android.widget.Toast.LENGTH_LONG,
                            )
                            .show()
                    }
                }
            }
        }

    return remember(viewModel) {
        EditorMediaPickers(
            video = {
                pickVideo.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                )
            },
            image = {
                pickImage.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            overlay = {
                pickOverlay.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                )
            },
            music = { pickAudio.launch(arrayOf("audio/*")) },
            audioFromVideo = { pickAudio.launch(arrayOf("video/*")) },
            subtitleFile = {
                pickSubtitles.launch(
                    arrayOf("text/*", "application/x-subrip", "application/octet-stream")
                )
            },
            cutout = {
                pickCutoutSource.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            cutoutBusy = cutoutBusy,
            subtitleExport =
                SubtitleExport(
                    asVtt = { saveVtt.launch("subtitles.vtt") },
                    asSrt = { saveSrt.launch("subtitles.srt") },
                ),
        )
    }
}
