package app.clipforge.feature.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_SIDE = 2048

/** Upper bound for one segmentation; a model that hangs fails the action instead of holding a thread forever. */
private const val MODEL_TIMEOUT_SECONDS = 60L

/**
 * Cuts the subject out of the photo at [uri] on-device and hands back a transparent PNG, or
 * null when it fails (no subject, the model is not downloaded yet, or the model did not answer
 * in time). Decoding, the model and the PNG encoding run on [Dispatchers.Default]; the caller
 * owns the coroutine (a cancelled caller cancels this call).
 */
internal suspend fun removeBackground(context: Context, uri: Uri): Uri? =
    withContext(Dispatchers.Default) { cutOutSubject(context.applicationContext, uri) }

/** Blocking: decode, segment and write the PNG. Returns its file Uri, or null on any failure. */
private fun cutOutSubject(context: Context, uri: Uri): Uri? {
    val bitmap =
        try {
            decode(context, uri) ?: return null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
    val segmenter = SubjectSegmentation.getClient(
        SubjectSegmenterOptions.Builder().enableForegroundBitmap().build(),
    )
    var cut: Bitmap? = null
    try {
        cut = Tasks.await(segmenter.process(InputImage.fromBitmap(bitmap, 0)), MODEL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .foregroundBitmap
            ?: return null
        return writePng(context, cut)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return null
    } finally {
        // The cut bitmap is ours; it goes even when the PNG could not be written.
        runCatching { cut?.recycle() }
        runCatching { segmenter.close() }
        runCatching { bitmap.recycle() }
    }
}

/** The photo scaled down to [MAX_SIDE] on its longest side; null when it cannot be read. */
private fun decode(context: Context, uri: Uri): Bitmap? = runCatching {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longSide = maxOf(info.size.width, info.size.height)
        if (longSide > MAX_SIDE) {
            decoder.setTargetSize(
                info.size.width * MAX_SIDE / longSide,
                info.size.height * MAX_SIDE / longSide,
            )
        }
    }
}.getOrNull()

private fun writePng(context: Context, cut: Bitmap): Uri {
    val dir = File(context.filesDir, "stickers").apply { mkdirs() }
    val file = File(dir, "cutout-${System.currentTimeMillis()}.png")
    file.outputStream().use { cut.compress(Bitmap.CompressFormat.PNG, 100, it) }
    return Uri.fromFile(file)
}
