package app.clipforge.feature.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Main-thread-safe access to the timeline's visual data: video frame
 * thumbnails, image stills and audio waveform peaks.
 */
class TimelineVisuals(env: EditorContext) {
    // The engine providers come through the EditorContext port (DefaultMediaEngine facade
    // under the hood) — the UI layer never instantiates concrete engine classes and never
    // touches an android Context.
    private val env = env
    private val thumbnails = env.thumbnailProvider(env.cacheDir("timeline-thumbs"))

    /** Decoded stills are small (≤160 px) — keep ~4 MiB of them in memory. */
    private val imageCache = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    /**
     * Low #13: in-memory waveform peaks cache — 20 trimmed clips of one audio file used to run
     * 20 parallel disk reads/decodes for the SAME envelope.
     */
    private val waveformCache = object : LruCache<String, FloatArray>(64) {
        override fun sizeOf(key: String, value: FloatArray): Int = 1
    }

    /** One frame of [uri] at [atUs] (video clip in-point). */
    suspend fun videoThumbnail(uri: String, atUs: Long): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching { thumbnails.thumbnail(uri, atUs) }.getOrNull()
        }

    /**
     * Filmstrip frames: decodes every time in [timesUs] with ONE retriever and reports each frame
     * through [onFrame] as soon as it exists (progressive fill-in). [onFrame] ALWAYS runs on
     * the MAIN dispatcher: the callers write Compose snapshot state (SnapshotStateMap /
     * MutableState) inside it, and an IO-thread snapshot write races the Main-thread Canvas
     * reads (ConcurrentModificationException / snapshot corruption) — the old comment claimed
     * thread-safety the callers never had.
     */
    suspend fun videoFrames(
        uri: String,
        timesUs: List<Long>,
        widthPx: Int = FILMSTRIP_FRAME_WIDTH,
        onFrame: (timeUs: Long, bitmap: Bitmap) -> Unit,
    ) {
        val ctx = currentCoroutineContext()
        // Decode on IO and deliver each frame through an UNLIMITED channel consumed in the
        // CALLER's context (Main/Compose). Order is preserved, and the old runBlocking hop
        // (which could not be cancelled while blocked and pinned IO workers) is gone.
        coroutineScope {
            val frames = Channel<Pair<Long, Bitmap>>(Channel.UNLIMITED)
            val producer = launch(Dispatchers.IO) {
                try {
                    thumbnails.thumbnails(uri, timesUs, widthPx, isActive = { ctx.isActive }) { t, bmp ->
                        frames.trySend(t to bmp)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // decode failure: partial/empty filmstrip, as before
                } finally {
                    frames.close()
                }
            }
            for ((t, bmp) in frames) {
                onFrame(t, bmp)
            }
            producer.join()
        }
    }

    /** A scaled still for image clips / overlays (Photo Picker URIs), EXIF-rotated, cached. */
    suspend fun imageThumbnail(uri: String, targetPx: Int = 160): Bitmap? {
        val key = "$uri|$targetPx"
        imageCache.get(key)?.let { return it }
        val bmp = withContext(Dispatchers.IO) {
            runCatching {
                val parsed = android.net.Uri.parse(uri)
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                env.openRead(parsed)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
                var sample = 1
                while (opts.outWidth / (sample * 2) >= targetPx && opts.outHeight / (sample * 2) >= targetPx) {
                    sample *= 2
                }
                val decoded = env.openRead(parsed)?.use {
                    BitmapFactory.decodeStream(it, null,
                        BitmapFactory.Options().apply { inSampleSize = sample })
                } ?: return@runCatching null
                // Same EXIF rule the preview uses, so the strip matches the picture.
                val orientation = env.openRead(parsed)?.use {
                    android.media.ExifInterface(it).getAttributeInt(
                        android.media.ExifInterface.TAG_ORIENTATION,
                        android.media.ExifInterface.ORIENTATION_NORMAL,
                    )
                } ?: android.media.ExifInterface.ORIENTATION_NORMAL
                val degrees = when (orientation) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90,
                    android.media.ExifInterface.ORIENTATION_TRANSPOSE -> 90
                    android.media.ExifInterface.ORIENTATION_ROTATE_180,
                    android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180
                    android.media.ExifInterface.ORIENTATION_ROTATE_270,
                    android.media.ExifInterface.ORIENTATION_TRANSVERSE -> 270
                    else -> 0
                }
                if (degrees == 0) decoded
                else Bitmap.createBitmap(
                    decoded, 0, 0, decoded.width, decoded.height,
                    android.graphics.Matrix().apply { postRotate(degrees.toFloat()) }, false,
                )
            }.getOrNull()
        }
        if (bmp != null) imageCache.put(key, bmp)
        return bmp
    }

    /**
     * Waveform peaks for the clip's [startUs]..+[windowUs] source window, one per bucket, 0..1
     * (empty array on failure → silent lane). P2.10: the decode aborts EARLY when the caller's
     * scope is cancelled (lane scrolled away / disposed) instead of decoding the whole file.
     */
    suspend fun audioPeaks(uri: String, startUs: Long, windowUs: Long, buckets: Int): FloatArray {
        val key = "$uri|$startUs|$windowUs|$buckets"
        waveformCache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            // The context is captured (NOT its isActive snapshot — that froze to true and
            // kept cancelled decodes running); the lambda reads ctx.isActive LIVE so the
            // decode aborts as soon as the caller's scope is cancelled.
            val ctx = currentCoroutineContext()
            val peaks = runCatching {
                env.waveformPeaks(uri, windowUs, buckets, startUs) { ctx.isActive }
            }.getOrDefault(FloatArray(buckets))
            // Cache only real results (not the all-zero array of a cancelled decode).
            if (ctx.isActive && peaks.any { it > 0f }) waveformCache.put(key, peaks)
            peaks
        }
    }

    /**
     * FULL-SOURCE peak envelope (startUs = 0, window = the whole file): cached per
     * (uri, buckets, full duration) — trims never change the key, so the clip slices
     * [sourceInUs..sourceInUs+windowUs] in memory instead of re-decoding the file.
     */
    suspend fun audioSourcePeaks(uri: String, fullDurationUs: Long, buckets: Int): FloatArray =
        audioPeaks(uri, startUs = 0L, windowUs = fullDurationUs, buckets = buckets)

    companion object {
        /** Frame width used for filmstrip tiles (px). */
        const val FILMSTRIP_FRAME_WIDTH = 160
    }
}
