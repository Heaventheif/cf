package app.clipforge.media.rendering.gl

import android.graphics.Bitmap
import android.opengl.GLES30
import app.clipforge.core.model.rendering.BackgroundRemoval.Matte.InputSize
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Cuts one source texture down to the segmentation input and reads it back. GL thread only.
 *
 * The picture is reduced in STEPS (every pass halves it with bilinear filtering, so no source
 * pixel is ever skipped — a single linear tap into a 4K texture aliased the thin details the
 * model needs), then drawn centred into an RGBA8 letterbox FBO of [InputSize]. The pixels go
 * through a pixel-pack buffer: [begin] only starts the copy, [finish] maps it once the GPU has
 * written it, so a playing preview never waits for the GPU.
 */
internal class CutoutReadback {

    private class Scratch(val id: Int, val texture: Int, val width: Int, val height: Int)

    private var program: GlProgram? = null

    /** The halving chain between the source and the letterbox FBO, largest first. */
    private var halves: List<Scratch> = emptyList()
    private var halvesKey = ""
    private var target: Scratch? = null
    private var targetKey = ""

    private val pbos = IntArray(PBO_COUNT)
    private val pboBytes = IntArray(PBO_COUNT)
    private var nextPbo = 0
    private var pending = false
    private var pendingPbo = 0
    private var pendingWidth = 0
    private var pendingHeight = 0
    private var fence = NO_FENCE

    /** Renders [sourceTex] ([srcW] x [srcH]) into the letterbox FBO and starts its read-back. */
    fun begin(sourceTex: Int, srcW: Int, srcH: Int, input: InputSize) {
        val p = ensureProgram()
        GLES30.glDisable(GLES30.GL_BLEND)
        var tex = sourceTex
        for (half in ensureHalves(srcW, srcH, input)) {
            drawInto(p, half.id, 0, 0, half.width, half.height, tex)
            tex = half.texture
        }
        val t = ensureTarget(input)
        // The padding is opaque black on every side of the picture.
        clear(t.id, t.width, t.height)
        drawInto(p, t.id, input.padX, input.padY, input.contentW, input.contentH, tex)

        // The read goes into a pack buffer and returns before the GPU has written it.
        pendingPbo = nextPbo
        nextPbo = (nextPbo + 1) % PBO_COUNT
        val bytes = input.inputW * input.inputH * 4
        if (pbos[pendingPbo] == 0) {
            val ids = IntArray(1)
            GLES30.glGenBuffers(1, ids, 0)
            pbos[pendingPbo] = ids[0]
            pboBytes[pendingPbo] = 0
        }
        if (pboBytes[pendingPbo] != bytes) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbos[pendingPbo])
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, bytes, null, GLES30.GL_STREAM_READ)
            pboBytes[pendingPbo] = bytes
        } else {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbos[pendingPbo])
        }
        GLES30.glReadPixels(0, 0, input.inputW, input.inputH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        deleteFence()
        // A fence is only submitted with a flush; without one the wait below could time out.
        fence = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
        GLES30.glFlush()
        pending = true
        pendingWidth = input.inputW
        pendingHeight = input.inputH
    }

    /**
     * The picture of the last [begin] as a TOP-DOWN bitmap (row 0 = the top of the source), or
     * null when [wait] is false and the GPU has not finished writing it.
     */
    fun finish(wait: Boolean): Bitmap? {
        if (!pending) return null
        if (!isSignaled()) {
            if (!wait) return null
            var waited = 0L
            // Bounded polling: a lost context must never freeze the GL thread.
            while (!isSignaled() && waited < MAX_WAIT_NS) {
                GLES30.glClientWaitSync(fence, GLES30.GL_SYNC_FLUSH_COMMANDS_BIT, WAIT_STEP_NS)
                waited += WAIT_STEP_NS
            }
            if (!isSignaled()) {
                // Dropped: the stage starts a fresh read instead of waiting on this one forever.
                pending = false
                deleteFence()
                return null
            }
        }
        pending = false
        deleteFence()
        val pbo = pbos[pendingPbo]
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo)
        val mapped = runCatching {
            GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER, 0, pboBytes[pendingPbo], GLES30.GL_MAP_READ_BIT)
        }.getOrNull()
        val bitmap = if (mapped == null || mapped.remaining() < pboBytes[pendingPbo]) {
            null
        } else {
            Bitmap.createBitmap(pendingWidth, pendingHeight, Bitmap.Config.ARGB_8888).also {
                it.copyPixelsFromBuffer(mapped)
            }
        }
        if (mapped != null) GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        return bitmap
    }

    /** True while a read-back that was started has not been [finish]ed. */
    val inFlight: Boolean get() = pending

    /** Frees every GL object. Idempotent. */
    fun release() {
        deleteFence()
        if (pbos.any { it != 0 }) GLES30.glDeleteBuffers(PBO_COUNT, pbos, 0)
        pbos.fill(0)
        pboBytes.fill(0)
        pending = false
        halves.forEach { deleteScratch(it) }
        halves = emptyList()
        target?.let { deleteScratch(it) }
        target = null
        program?.release()
        program = null
    }

    private fun isSignaled(): Boolean {
        val r = GLES30.glClientWaitSync(fence, 0, 0)
        return r == GLES30.GL_ALREADY_SIGNALED || r == GLES30.GL_CONDITION_SATISFIED
    }

    private fun deleteFence() {
        if (fence != NO_FENCE) GLES30.glDeleteSync(fence)
        fence = NO_FENCE
    }

    private fun ensureProgram(): GlProgram =
        program ?: GlProgram(DOWNSCALE_VERTEX, DOWNSCALE_FRAGMENT).also {
            it.compile()
            program = it
        }

    /**
     * The halving steps for this source and input: each entry halves the previous size until both
     * sides are within twice the content size (the final bilinear pass then averages at most 2x2).
     */
    private fun ensureHalves(srcW: Int, srcH: Int, input: InputSize): List<Scratch> {
        val sizes = ArrayList<Pair<Int, Int>>()
        var w = srcW
        var h = srcH
        while (w > input.contentW * 2 || h > input.contentH * 2) {
            w = maxOf(1, w / 2)
            h = maxOf(1, h / 2)
            sizes.add(w to h)
        }
        val key = sizes.joinToString(",") { "${it.first}x${it.second}" }
        if (key == halvesKey) return halves
        halves.forEach { deleteScratch(it) }
        halves = sizes.map { createScratch(it.first, it.second) }
        halvesKey = key
        return halves
    }

    private fun ensureTarget(input: InputSize): Scratch {
        val key = "${input.inputW}x${input.inputH}"
        if (key == targetKey) return target!!
        target?.let { deleteScratch(it) }
        return createScratch(input.inputW, input.inputH).also {
            target = it
            targetKey = key
        }
    }

    /** Fills FBO [fbo] with opaque black. */
    private fun clear(fbo: Int, width: Int, height: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }

    /** Draws [tex] over the whole viewport [vx], [vy], [vw] x [vh] of FBO [fbo] (blending is off). */
    private fun drawInto(p: GlProgram, fbo: Int, vx: Int, vy: Int, vw: Int, vh: Int, tex: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(vx, vy, vw, vh)
        p.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        p.setInt("uTexture", 0)
        p.drawQuad()
    }

    private fun createScratch(w: Int, h: Int): Scratch {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val fb = IntArray(1)
        GLES30.glGenFramebuffers(1, fb, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fb[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex[0], 0,
        )
        return Scratch(fb[0], tex[0], w, h)
    }

    private fun deleteScratch(s: Scratch) {
        GLES30.glDeleteFramebuffers(1, intArrayOf(s.id), 0)
        GLES30.glDeleteTextures(1, intArrayOf(s.texture), 0)
    }

    companion object {
        /** Pack buffers rotate so a read still being mapped is never overwritten. */
        private const val PBO_COUNT = 2
        private const val WAIT_STEP_NS = 1_000_000L
        private const val MAX_WAIT_NS = 200_000_000L

        /** glFenceSync returns 0 on error; a real sync object is never 0. */
        private const val NO_FENCE = 0L

        /** Fullscreen quad; the sample is flipped so the read-back rows come out top-down. */
        private const val DOWNSCALE_VERTEX = """
            #version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUV;
            out vec2 vUV;
            void main() {
                vUV = aUV;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        private val DOWNSCALE_FRAGMENT: String = ShaderSources.normalize(
            """
            #version 300 es
            precision mediump float;
            in vec2 vUV;
            uniform sampler2D uTexture;
            out vec4 fragColor;
            void main() {
                fragColor = texture(uTexture, vec2(vUV.x, 1.0 - vUV.y));
            }
            """,
        )
    }
}
