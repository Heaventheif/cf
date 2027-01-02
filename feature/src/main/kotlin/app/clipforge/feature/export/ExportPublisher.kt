package app.clipforge.feature.export

import android.content.Context
import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Phase 3: publishing stage for BOTH export paths (video MP4 → Movies/ClipForge,
 * audio-only WAV → Music/ClipForge). Owns destination naming and the last failure detail
 * so the repository surfaces the real MediaStore rejection.
 */
internal class ExportPublisher(
    private val context: Context,
    private val operationsFactory: (Context) -> MediaStorePublisher.Operations = {
        ContentResolverMediaStoreOperations(it.contentResolver)
    },
    private val now: () -> Date = { Date() },
    private val token: () -> String = { UUID.randomUUID().toString().take(8) },
) {
    /** Last publish failure (null after a success). */
    @Volatile
    var lastPublishFailure: Throwable? = null
        private set

    suspend fun publishVideo(tempFile: File): String? = publishToMediaStore(
        tempFile,
        "ClipForge_${timestamp()}_${token()}.mp4",
        "video/mp4",
        Environment.DIRECTORY_MOVIES + "/ClipForge",
    )

    suspend fun publishAudio(tempFile: File): String? = publishToMediaStore(
        tempFile,
        "ClipForge_${timestamp()}_${token()}.wav",
        "audio/wav",
        Environment.DIRECTORY_MUSIC + "/ClipForge",
    )

    private suspend fun publishToMediaStore(
        tempFile: File,
        fileName: String,
        mimeType: String,
        relativeDir: String,
    ): String? {
        val publisher = MediaStorePublisher(
            operationsFactory(context),
            onCleanupFailure = {
                android.util.Log.e("ClipForgeExport", "Could not clean up a failed pending MediaStore row")
            },
        )
        val uri = publisher.publish(tempFile, fileName, mimeType, relativeDir)
        lastPublishFailure = publisher.lastFailure
        return uri
    }

    /** Failure message for BOTH export paths ("video" / "audio") with the publisher detail. */
    fun failureMessage(kind: String, failure: Throwable?): String {
        val lead = when (kind) {
            "audio" -> "Could not save the exported audio."
            else -> "Could not save the exported video to Movies/ClipForge."
        }
        val detail = failure?.let { it.message ?: it.javaClass.simpleName }
        return lead + (detail?.let { " ($it)" } ?: "")
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(now())
}
