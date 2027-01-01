package app.clipforge.media.source

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.LruCache
import android.net.Uri
import java.io.File
import java.security.MessageDigest

/**
 * On-demand frame thumbnails with a byte-bounded memory LruCache and a clearable disk cache.
 * Never loads whole videos into RAM.
 */
class ThumbnailProvider(
    private val context: Context,
    diskCacheDir: File,
    memoryCacheBytes: Int = DEFAULT_MEMORY_CACHE_BYTES,
) : app.clipforge.media.api.ThumbnailSource {
    private val memoryCache = object : LruCache<String, Bitmap>(memoryCacheBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val diskDir: File = diskCacheDir.apply { mkdirs() }

    /** P3.15: disk-write counter for the bounded-cache prune gate. */
    @Volatile private var diskWriteCount = 0L

    /** Returns a cached thumbnail or extracts one at [timeUs]. Main-safe callers should be off main thread. */
    override fun thumbnail(uriString: String, timeUs: Long, widthPx: Int): Bitmap? {
        val key = cacheKey(uriString, timeUs, widthPx)
        memoryCache.get(key)?.let { return it }

        val diskFile = File(diskDir, "$key.webp")
        if (diskFile.exists()) {
            val decoded = android.graphics.BitmapFactory.decodeFile(diskFile.absolutePath)
            if (decoded != null) {
                memoryCache.put(key, decoded)
                return decoded
            }
        }

        val extracted = extract(uriString, timeUs, widthPx) ?: return null
        memoryCache.put(key, extracted)
        runCatching {
            diskFile.outputStream().use { out ->
                extracted.compress(diskCompressFormat(), 85, out)
            }
        }
        maybePruneDiskCache(diskFile)
        return extracted
    }

    /** P3.15: bounded disk cache — the counter/scan gate lives here (see DiskCachePruner). */
    private fun maybePruneDiskCache(justWritten: File) {
        diskWriteCount++
        if (!app.clipforge.media.cache.DiskCachePruner.shouldPrune(diskWriteCount)) return
        app.clipforge.media.cache.DiskCachePruner.prune(diskDir, protectedFile = justWritten)
    }

    /**
     * Many frames of ONE source with a single [MediaMetadataRetriever] (opening the container per
     * frame made filmstrips crawl).
     */
    override fun thumbnails(
        uriString: String,
        timesUs: List<Long>,
        widthPx: Int,
        isActive: () -> Boolean,
        onFrame: (timeUs: Long, bitmap: Bitmap) -> Unit,
    ) {
        var retriever: MediaMetadataRetriever? = null
        var size: Pair<Int, Int>? = null
        try {
            for (t in timesUs) {
                if (!isActive()) return
                val key = cacheKey(uriString, t, widthPx)
                val inMemory = memoryCache.get(key)
                if (inMemory != null) { onFrame(t, inMemory); continue }
                val diskFile = File(diskDir, "$key.webp")
                if (diskFile.exists()) {
                    val fromDisk = android.graphics.BitmapFactory.decodeFile(diskFile.absolutePath)
                    if (fromDisk != null) {
                        memoryCache.put(key, fromDisk); onFrame(t, fromDisk); continue
                    }
                }
                if (retriever == null) {
                    retriever = MediaMetadataRetriever().apply {
                        setDataSource(context, Uri.parse(uriString))
                    }
                    size = scaledSize(retriever, widthPx)
                }
                val bmp = frameAt(retriever, t, size!!) ?: continue
                memoryCache.put(key, bmp)
                runCatching {
                    diskFile.outputStream().use { out ->
                        bmp.compress(diskCompressFormat(), 80, out)
                    }
                }
                maybePruneDiskCache(diskFile)
                onFrame(t, bmp)
            }
        } catch (_: Exception) {
            // Unreadable source: the caller keeps whatever frames it received.
        } finally {
            runCatching { retriever?.release() }
        }
    }

    private fun extract(uriString: String, timeUs: Long, widthPx: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, Uri.parse(uriString))
            frameAt(retriever, timeUs, scaledSize(retriever, widthPx))
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** Output size that preserves the DISPLAYED aspect ratio (rotation applied). */
    private fun scaledSize(r: MediaMetadataRetriever, widthPx: Int): Pair<Int, Int> {
        val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (w <= 0 || h <= 0) return widthPx to (widthPx * 9 / 16).coerceAtLeast(1)
        val (dw, dh) = if (rot == 90 || rot == 270) h to w else w to h
        val outH = (widthPx.toLong() * dh / dw).toInt().coerceIn(1, widthPx * 4)
        return widthPx to outH
    }

    private fun frameAt(r: MediaMetadataRetriever, timeUs: Long, size: Pair<Int, Int>): Bitmap? {
        // minSdk 36: getScaledFrameAtTime (API 27+) is always available — no legacy
        // getFrameAtTime+manual-scale branch remains.
        return r.getScaledFrameAtTime(
            timeUs.coerceAtLeast(0L),
            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
            size.first,
            size.second,
        )
    }

    private fun cacheKey(uri: String, timeUs: Long, width: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$uri|$timeUs|$width".toByteArray())
            .take(12)
            .joinToString("") { "%02x".format(it) }
        return digest
    }

    /**
     * WEBP_LOSSY is API 30+ — with minSdk 36 it is always available. (Historical note: on the
     * old API 26–29 floor touching the enum constant threw NoSuchFieldError, which sat in a
     * runCatching and failed the disk cache silently on every frame.)
     */
    internal fun diskCompressFormat(): Bitmap.CompressFormat = Bitmap.CompressFormat.WEBP_LOSSY

    companion object {
        const val DEFAULT_MEMORY_CACHE_BYTES = 32 * 1024 * 1024  // 32 MiB
    }
}
