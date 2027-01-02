package app.clipforge.feature.home

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Cover thumbnails for the Home project list. Deliberately NO image-loading dependency: plain
 * [BitmapFactory] decoded OFF the main thread behind a small byte-bounded [LruCache] keyed by
 * the file path AND a content version. The cover file is always `<projectId>.jpg` — the SAME
 * path after every regeneration — so a path-only key kept serving the pre-edit bitmap until
 * process death. Callers pass the project's `updatedAt` as the version (the cover is rewritten
 * on every project change), so an edited project decodes its FRESH cover.
 */
internal object ProjectThumbnailCache {

    /** ~17 covers at 320px wide; covers are small by construction. */
    private const val MAX_BYTES = 4 * 1024 * 1024

    /** Row display size — never decode more pixels than the 40.dp row needs. */
    private const val TARGET_WIDTH_PX = 256

    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    /** Path + content version → cache key (same path, regenerated file → different key). */
    internal fun key(path: String, version: Long): String = "$path|$version"

    fun get(path: String, version: Long): Bitmap? = cache.get(key(path, version))

    /** Cache-aware decode (call off the main thread); null when unreadable. */
    fun load(path: String, version: Long): Bitmap? {
        val k = key(path, version)
        cache.get(k)?.let { return it }
        val decoded = decodeSampled(path) ?: return null
        cache.put(k, decoded)
        return decoded
    }

    private fun decodeSampled(path: String): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= TARGET_WIDTH_PX) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
}

/**
 * The cover bitmap for [path] (null → show the placeholder). remember is keyed by path AND
 * the content [version] (the project's updatedAt): recompositions with the SAME key reuse the
 * remembered state (no flash to placeholder); a regeneration (new version) starts a fresh
 * load instead of showing the stale pre-edit bitmap.
 */
@Composable
internal fun rememberProjectThumbnail(path: String?, version: Long = 0L): Bitmap? {
    var bitmap by remember(path, version) {
        mutableStateOf(path?.let { ProjectThumbnailCache.get(it, version) })
    }
    LaunchedEffect(path, version) {
        if (path != null && bitmap == null) {
            bitmap = withContext(Dispatchers.IO) { ProjectThumbnailCache.load(path, version) }
        }
    }
    return bitmap
}
