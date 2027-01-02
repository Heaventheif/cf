package app.clipforge.media.rendering.gl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.clipforge.core.model.project.ImageSource
import app.clipforge.media.preview.core.ClipSpec
import app.clipforge.media.probe.frameRateDoubleOr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import java.io.File
import java.nio.ByteBuffer

/**
 * FREEZE FRAME extraction: decodes the EXACT frame of a video source that the PREVIEW would
 * show at a timeline position and returns it as a ready [ImageSource] backed by a JPEG file.
 *
 * OPEN for test doubles only (the interaction controller's freeze-frame tests substitute a
 * fake to observe the extracted file's lifecycle without a real codec — Robolectric has no
 * hardware decoder).
 */
open class FreezeFrameExtractor(private val context: Context) : app.clipforge.media.api.FrameExtractor {

    /**
     * Extracts the freeze frame of [spec] at [timelineUs] as a JPEG at [outFile] and returns the
     * matching [ImageSource] ([imageId] and [displayName] supplied by the caller), or null when
     * the exact frame could not be decoded/written (unreadable source, stalled decoder, no frame
     * covering the target, IO failure).
     */
    override open suspend fun extractToJpeg(
        spec: ClipSpec,
        timelineUs: Long,
        rotationDegrees: Int,
        maxLongSidePx: Int,
        imageId: String,
        displayName: String,
        outFile: File,
    ): ImageSource? = withContext(Dispatchers.IO) {
        val bitmap = decode(spec, timelineUs, rotationDegrees, maxLongSidePx)
            ?: return@withContext null
        try {
            if (!writeJpeg(bitmap, outFile)) return@withContext null
            ImageSource(
                id = imageId,
                // Uri.fromFile: the canonical Android file-URI form ("file:///…").
                // File.toURI().toString() produces "file:/…" (single slash), whose scheme
                // the media-ref persistability check then mis-parsed.
                uri = Uri.fromFile(outFile).toString(),
                displayName = displayName,
                width = bitmap.width,
                height = bitmap.height,
                mimeType = "image/jpeg",
            )
        } finally {
            bitmap.recycle()
        }
    }

    // Decode: MediaExtractor + MediaCodec + ImageReader (one-shot)

    private fun decode(
        spec: ClipSpec,
        timelineUs: Long,
        rotationDegrees: Int,
        maxLongSidePx: Int,
    ): Bitmap? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var reader: ImageReader? = null
        try {
            extractor.setDataSource(context, Uri.parse(spec.mediaKey), null)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true
            } ?: return null
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val width = if (format.containsKey(MediaFormat.KEY_WIDTH)) format.getInteger(MediaFormat.KEY_WIDTH) else 0
            val height = if (format.containsKey(MediaFormat.KEY_HEIGHT)) format.getInteger(MediaFormat.KEY_HEIGHT) else 0
            if (width <= 0 || height <= 0) return null
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            // The shared MediaProber helper reads int-then-float.
            val fps = format.frameRateDoubleOr().roundToInt().coerceIn(1, 240)
            val half = FreezeFrameRule.halfWindowUs(FreezeFrameRule.frameDurationUs(fps))
            // THE preview mapping: speed-aware, clamped to the clip's source window.
            val targetUs = spec.sourceUsAt(timelineUs)

            // Closest sync sample BEFORE the target (preview seek semantics).
            extractor.seekTo(targetUs.coerceAtLeast(0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, READER_MAX_IMAGES)
            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(format, reader.surface, null, 0)
                start()
            }

            var candidate = -1              // held output buffer of the newest in-window frame
            var fedEos = false
            var stallSpins = 0
            val info = MediaCodec.BufferInfo()
            walk@ while (true) {
                // Feed input until we pass the target (VideoFrameDecoder's bounded pump).
                var feeds = 0
                while (!fedEos && feeds < MAX_FEEDS_PER_TURN) {
                    val inIdx = codec.dequeueInputBuffer(if (feeds == 0) 2_000L else 0L)
                    if (inIdx < 0) break
                    val inBuf = codec.getInputBuffer(inIdx) ?: break
                    val n = extractor.readSampleData(inBuf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fedEos = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                    feeds++
                }
                when (val out = codec.dequeueOutputBuffer(info, 10_000L)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        stallSpins++
                        // ~1s of empty dequeues = stalled/corrupt decode → give up
                        // (bounded like VideoFrameDecoder) instead of hanging.
                        if (stallSpins >= MAX_STALL_SPINS) break@walk
                    }
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                else -> if (out >= 0) {
                    stallSpins = 0
                    val pts = info.presentationTimeUs
                    val isEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    // P1.4: EMPTY output buffers (info.size <= 0, pts == 0) are not frames —
                    // an EOS-flagged empty buffer passed FreezeFrameRule.decide as Hold, which
                    // RELEASED the real decoded candidate unrendered and held the empty buffer
                    // (awaitImage then timed out; freeze frames near clip end failed). Empty
                    // buffers are released immediately; a real frame or the EOS carries the
                    // candidate forward, and an empty EOS breaks with the candidate intact.
                    if (info.size <= 0) {
                        codec.releaseOutputBuffer(out, false)
                        if (isEos) break@walk
                    } else {
                        val hold = FreezeFrameRule.decide(pts, targetUs, half) == FreezeFrameRule.Action.Hold
                        if (hold) {
                            // A newer in-window frame: the previous candidate is obsolete.
                            if (candidate >= 0) codec.releaseOutputBuffer(candidate, false)
                            candidate = out
                        } else {
                            // First frame past the window: the candidate is final.
                            codec.releaseOutputBuffer(out, false)
                        }
                        if (!hold || isEos) break@walk
                    }
                }
                }
            }
            if (candidate < 0) return null            // no frame covers the target
            codec.releaseOutputBuffer(candidate, true) // render the winner into the reader

            val image = awaitImage(reader) ?: return null
            val raw = image.use { it.copyToBitmap() }  // copy the pixels, then free the buffer
            val upright = when (rotationDegrees) {
                90, 180, 270 -> raw.rotated(rotationDegrees.toFloat())
                else -> raw
            }
            return capped(upright, maxLongSidePx)
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            reader?.close()
        }
    }

    /** Bounded wait for the rendered frame to surface through the reader. */
    private fun awaitImage(reader: ImageReader): Image? {
        val deadline = System.currentTimeMillis() + IMAGE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val image = runCatching { reader.acquireLatestImage() }.getOrNull()
            if (image != null) return image
            Thread.sleep(POLL_MS)
        }
        return null
    }

    /** Stride-aware RGBA → ARGB_8888 bitmap copy (row stride may be padded). */
    private fun Image.copyToBitmap(): Bitmap {
        val plane = planes[0]
        val buffer = plane.buffer.duplicate()
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val w = width
        val h = height
        val bytes = ByteArray(w * h * 4)
        if (pixelStride == 4) {
            val rowBytes = ByteArray(w * 4)
            for (y in 0 until h) {
                buffer.position(y * rowStride)
                buffer.get(rowBytes, 0, w * 4)
                System.arraycopy(rowBytes, 0, bytes, y * w * 4, w * 4)
            }
        } else {
            var idx = 0
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val p = y * rowStride + x * pixelStride
                    for (b in 0 until 4) bytes[idx++] = buffer.get(p + b)
                }
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            it.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
        }
    }

    private fun Bitmap.rotated(degrees: Float): Bitmap {
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
        if (rotated !== this) recycle()
        return rotated
    }

    /** Downscale to [maxLongSidePx] on the long side (never upscaled). */
    private fun capped(bitmap: Bitmap, maxLongSidePx: Int): Bitmap {
        val longSide = maxOf(bitmap.width, bitmap.height)
        if (longSide <= maxLongSidePx || longSide == 0) return bitmap
        val factor = maxLongSidePx.toFloat() / longSide
        val w = (bitmap.width * factor).toInt().coerceAtLeast(1)
        val h = (bitmap.height * factor).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    // JPEG store (tmp + rename, ThumbnailCoverRenderer convention)

    private fun writeJpeg(bitmap: Bitmap, outFile: File): Boolean {
        outFile.parentFile?.mkdirs()
        val tmp = File(outFile.parentFile, outFile.name + ".tmp")
        return try {
            tmp.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out) }
            if (tmp.renameTo(outFile)) true else {
                tmp.delete()
                false
            }
        } catch (_: Throwable) {
            runCatching { tmp.delete() }
            false
        }
    }

    private companion object {
        /** "quality ~90". */
        const val JPEG_QUALITY = 90
        const val READER_MAX_IMAGES = 2
        const val MAX_FEEDS_PER_TURN = 4
        /** ~1s of empty 10ms dequeues before declaring the decoder stalled. */
        const val MAX_STALL_SPINS = 100
        const val IMAGE_TIMEOUT_MS = 2_000L
        const val POLL_MS = 10L
    }
}
