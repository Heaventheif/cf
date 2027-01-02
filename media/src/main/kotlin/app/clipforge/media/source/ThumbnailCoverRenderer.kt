package app.clipforge.media.source

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import app.clipforge.core.model.project.ProjectCover
import app.clipforge.core.model.project.ProjectCoverKind
import app.clipforge.core.model.project.ProjectCoverRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The real [ProjectCoverRenderer] (the seam is declared in :core-model because :data must not
 * depend on :media): renders a widthPx-wide JPEG project cover at
 * <filesDir>/projects/<id>.jpg.
 */
class ThumbnailCoverRenderer(
    context: Context,
    diskCacheDir: File = File(context.cacheDir, "cover-thumbs"),
) : ProjectCoverRenderer {

    private val appContext: Context = context.applicationContext
    private val provider = ThumbnailProvider(appContext, diskCacheDir)

    override suspend fun render(target: File, cover: ProjectCover, widthPx: Int): Boolean =
        withContext(Dispatchers.IO) {
            val bitmap = when (cover.kind) {
                ProjectCoverKind.VIDEO -> provider.thumbnail(
                    cover.sourceUri, cover.sourceInUs, widthPx,
                )
                ProjectCoverKind.IMAGE -> decodeImage(cover.sourceUri, widthPx)
            } ?: return@withContext false

            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            try {
                tmp.outputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                }
                if (tmp.renameTo(target)) true else {
                    tmp.delete()
                    false
                }
            } catch (_: Exception) {
                tmp.delete()
                false
            }
        }

    /**
     * Upright bitmap at (roughly) [widthPx], sampled during decode (never holding the
     * full-resolution pixels), never upscaled.
     */
    private fun decodeImage(uriString: String, widthPx: Int): Bitmap? = runCatching {
        val uri = Uri.parse(uriString)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        appContext.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val orientation = readOrientation(uri)
        val swap = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE,
            -> true
            else -> false
        }
        val displayWidth = if (swap) bounds.outHeight else bounds.outWidth

        var sample = 1
        while (displayWidth / (sample * 2) >= widthPx) sample *= 2

        val decoded = appContext.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null

        val upright = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE ->
                rotated(decoded, 90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> rotated(decoded, 180f)
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE ->
                rotated(decoded, 270f)
            else -> decoded
        }
        if (upright.width <= widthPx) upright
        else {
            val outH = (widthPx.toLong() * upright.height / upright.width).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(upright, widthPx, outH, true)
        }
    }.getOrNull()

    private fun readOrientation(uri: Uri): Int = runCatching {
        appContext.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun rotated(bitmap: Bitmap, degrees: Float): Bitmap {
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    private companion object {
        const val JPEG_QUALITY = 85
    }
}
