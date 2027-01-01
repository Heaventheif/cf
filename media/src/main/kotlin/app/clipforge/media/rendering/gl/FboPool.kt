package app.clipforge.media.rendering.gl

import android.opengl.GLES30

/**
 * FboPool (P4 §4.1): reuses framebuffers instead of allocating one per layer per frame. All
 * calls must run on the GL thread. NOT thread-safe by design.
 */
class FboPool(private val maxSize: Int = 4, private val globalMax: Int = 12) {

    /** A framebuffer of one pool; [owner] is the pool that must get it back. */
    class Fbo(val id: Int, val width: Int, val height: Int, var texture: Int, val owner: FboPool)

    private val pool = HashMap<String, MutableList<Fbo>>()
    private var framesServed = 0L
    private var framesReused = 0L

    fun acquire(width: Int, height: Int): Fbo {
        framesServed++
        val key = "${width}x${height}"
        val list = pool.getOrPut(key) { mutableListOf() }
        if (list.isNotEmpty()) {
            framesReused++
            return list.removeAt(list.size - 1)
        }
        return createFbo(width, height)
    }

    /** Hands [fbo] back to the pool that created it; a release through another pool is forwarded. */
    fun release(fbo: Fbo) {
        if (fbo.owner !== this) {
            fbo.owner.release(fbo)
            return
        }
        val key = "${fbo.width}x${fbo.height}"
        val list = pool.getOrPut(key) { mutableListOf() }
        if (list.size >= maxSize) {
            deleteFbo(fbo)
        } else {
            list += fbo
        }
        // Old resolutions must not linger FOREVER, but the old policy
        // ("delete every OTHER size on every release") made multi-size users churn: a renderComposited
        // call that uses BOTH the canvas size AND a source-aspect OES-conversion size evicted one of
        // them on EVERY frame — recreate + delete per frame, exactly the churn this pool exists to
        // prevent.
        evictBeyondBudget()
    }

    /** Deletes every pooled FBO (project closed, surface lost, export done). */
    fun evictAll() {
        pool.values.flatten().forEach { deleteFbo(it) }
        pool.clear()
    }

    /**
     * bounded-total eviction — drops pooled entries (largest pixel footprint first) until the
     * total is within [globalMax].
     */
    private fun evictBeyondBudget() {
        var total = pool.values.sumOf { it.size }
        while (total > globalMax) {
            val victimEntry = pool.entries
                .filter { it.value.isNotEmpty() }
                .maxByOrNull { (_, v) -> v.first().width.toLong() * v.first().height }
                ?: break
            val fbo = victimEntry.value.removeAt(victimEntry.value.size - 1)
            deleteFbo(fbo)
            if (victimEntry.value.isEmpty()) pool.remove(victimEntry.key)
            total--
        }
    }

    private fun createFbo(width: Int, height: Int): Fbo {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        val fbo = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, tex[0], 0,
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glDeleteFramebuffers(1, fbo, 0)
            GLES30.glDeleteTextures(1, tex, 0)
            throw GlProgram.GlException("FBO $width x $height incomplete: status $status")
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return Fbo(fbo[0], width, height, tex[0], this)
    }

    private fun deleteFbo(fbo: Fbo) {
        GLES30.glDeleteFramebuffers(1, intArrayOf(fbo.id), 0)
        GLES30.glDeleteTextures(1, intArrayOf(fbo.texture), 0)
    }
}
