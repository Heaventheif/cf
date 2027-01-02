package app.clipforge.feature.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.clipforge.feature.R
import app.clipforge.media.api.MediaProbing

/**
 * ExportActions: non-UI operations the export screen triggers (Phase 2). Loading project facts
 * and device capabilities, starting the foreground export service, and opening/sharing the
 * finished output live here — outside the Composables, so presentation stays declarative.
 */

/** Loads the project info for [projectId]; null when the project cannot be opened. */
suspend fun loadProjectInfo(repository: ExportRepository, projectId: String): ExportProjectInfo? {
    val project = repository.projectFor(projectId) ?: return null
    return ExportProjectInfo(
        facts = projectFactsOf(project),
        autoFpsLabel = autoFpsLabelOf(project),
    )
}

/** Probes the device capabilities and builds the encoder gate. */
suspend fun loadDeviceGate(prober: MediaProbing): ExportDeviceGate =
    deviceGateOf(prober.deviceCapabilities())

/** Starts the export through the foreground service with the selected options. */
fun launchExport(context: Context, projectId: String, options: ExportOptionsState) {
    val settings = options.toSettings()
    ExportService.start(
        context, projectId,
        resolution = options.resolution,
        fps = options.fps,
        quality = options.quality,
        codec = options.codec,
        audioFormat = options.audioFormat,
        customWidth = settings.customWidth,
        customHeight = settings.customHeight,
    )
}

/** Opens the exported file with the system viewer; returns an error message or null. */
internal fun openOutput(context: Context, uri: String, isAudio: Boolean): String? =
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse(uri), if (isAudio) "audio/wav" else "video/mp4")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
        null
    } catch (e: android.content.ActivityNotFoundException) {
        android.util.Log.w("ClipForgeExport", "No activity can view the exported file", e)
        context.getString(if (isAudio) R.string.error_no_audio_app else R.string.error_no_video_app)
    } catch (e: Exception) {
        e.message
    }

/** Shares the exported file through the system share sheet; returns an error message or null. */
internal fun shareOutput(context: Context, uri: String, isAudio: Boolean): String? =
    try {
        context.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND)
                    .setType(if (isAudio) "audio/wav" else "video/mp4")
                    .putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                context.getString(R.string.share_video),
            ),
        )
        null
    } catch (e: android.content.ActivityNotFoundException) {
        android.util.Log.w("ClipForgeExport", "No activity can share the exported file", e)
        context.getString(R.string.error_no_share_app)
    } catch (e: Exception) {
        e.message
    }
