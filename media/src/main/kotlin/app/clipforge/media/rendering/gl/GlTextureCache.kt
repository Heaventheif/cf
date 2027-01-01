package app.clipforge.media.rendering.gl

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils

/**
 * GlTextureCache (P4 §4.1): uploads source bitmaps (images/logos/text) to GL textures ONCE and
 * reuses the id across frames — "prevent needless texture/bitmap re-creation, invalidate the
 * cache when text/image/effect changes". Not thread-safe: GL thread only.
 *
 * The bound is BYTES (default 64 MiB), not entries — 24 canvas-sized text bitmaps could
 * pin ~190 MiB of GL memory on a 1080p project with many captions. The entry cap stays as a
 * secondary bound.
 */
class GlTextureCache(
    private val maxEntries: Int = 24,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    /**
     * Texture-id + upload seam. Production uses GL; unit tests (no EGL context) count
     * allocations — the point of the cache-key fix is that an EDIT must not allocate a new
     * GL texture.
     */
    private val gl: Gl = Gl.Default,
) {

    /** The GL calls this cache makes; injectable for JVM tests. */
    interface Gl {
        fun genTexture(): Int
        fun deleteTexture(id: Int)

        /** Flips [bitmap] (GL v=0 = bottom vs Bitmap row 0 = top) and uploads it to [id]. */
        fun upload(id: Int, bitmap: Bitmap)

        companion object {
            /** The real implementation (GL thread only). */
            val Default: Gl = object : Gl {
                override fun genTexture(): Int {
                    val t = IntArray(1)
                    GLES30.glGenTextures(1, t, 0)
                    return t[0]
                }

                override fun deleteTexture(id: Int) {
                    GLES30.glDeleteTextures(1, intArrayOf(id), 0)
                }

                override fun upload(id: Int, bitmap: Bitmap) {
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
                    // The composite shader samples v=0 as the image BOTTOM (GL convention);
                    // Bitmap row 0 is the image TOP, so flip once at upload (cached by version).
                    val flipped = Bitmap.createBitmap(
                        bitmap, 0, 0, bitmap.width, bitmap.height,
                        android.graphics.Matrix().apply { postScale(1f, -1f) }, false,
                    )
                    // 4-arg overload: GLUtils derives the (internal)format and type from the bitmap.
                    GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, flipped, 0)
                    if (flipped !== bitmap) flipped.recycle()
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                }
            }
        }
    }

    data class Entry(val textureId: Int, val version: Long, val width: Int, val height: Int) {
        /** RGBA8 footprint (the GL-side allocation this cache exists to bound). */
        val bytes: Long get() = width.toLong() * height * 4L
    }

    private val cache = LinkedHashMap<String, Entry>(16, 0.75f, true) // LRU
    private var uploads = 0L
    private var reuses = 0L
    /** Running GL byte total (Low #16: trim() used to re-sum every entry on every iteration). */
    private var totalBytes = 0L

    /**
     * Returns the texture id for [key], uploading [bitmap] only when the [version] differs from
     * the cached one (content actually changed).
     */
    fun obtain(key: String, bitmap: Bitmap?, version: Long): Entry? {
        if (bitmap == null) return drop(key)
        val cached = cache[key]
        if (cached != null && cached.version == version) {
            reuses++
            cache[key] = cached      // touch for LRU order
            return cached
        }
        val id = cached?.textureId ?: gl.genTexture()
        gl.upload(id, bitmap)
        uploads++
        val entry = Entry(id, version, bitmap.width, bitmap.height)
        cache[key] = entry
        totalBytes = cache.values.sumOf { it.bytes }
        trim()
        return entry
    }

    /**
     * Cache hit check WITHOUT an upload: when the [version] matches, the texture for [key] is
     * current and the caller can skip producing the bitmap at all (e.g. skip a disk image decode —
     * the whole point of the cache).
     */
    fun peek(key: String, version: Long): Entry? {
        val cached = cache[key]
        if (cached != null && cached.version == version) {
            reuses++
            cache[key] = cached      // touch for LRU order
            return cached
        }
        return null
    }

    fun drop(key: String): Entry? {
        val removed = cache.remove(key) ?: return null
        gl.deleteTexture(removed.textureId)
        totalBytes = cache.values.sumOf { it.bytes }
        return null
    }

    /** Frees every texture (project switch / editor closed — plan §4.1 test). */
    fun evictAll() {
        cache.values.forEach { gl.deleteTexture(it.textureId) }
        cache.clear()
        totalBytes = 0L
    }

    fun stats(): Pair<Long, Long> = uploads to reuses

    private fun trim() {
        // LRU-order eviction: eldest first (the LinkedHashMap iteration order) until BOTH bounds
        // hold — entry count AND the GL byte footprint.
        val it = cache.entries.iterator()
        while ((cache.size > maxEntries || totalBytes > maxBytes) && it.hasNext()) {
            val eldest = it.next()
            gl.deleteTexture(eldest.value.textureId)
            it.remove()
            totalBytes = (totalBytes - eldest.value.bytes).coerceAtLeast(0L)
        }
    }

    companion object {
        /** GL memory bound (RGBA8): 64 MiB of pinned texture data at most. */
        const val DEFAULT_MAX_BYTES = 64L * 1024 * 1024
    }
}
