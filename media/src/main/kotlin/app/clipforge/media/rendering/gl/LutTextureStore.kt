package app.clipforge.media.rendering.gl

import android.opengl.GLES30
import app.clipforge.core.model.rendering.CubeLutParser
import app.clipforge.core.model.rendering.floatToHalfBits
import java.io.InputStream
import java.nio.ShortBuffer

/** One uploaded 3D LUT: its GL texture name and the grid size the shader needs for the lookup. */
internal class UploadedLut(val texture: Int, val size: Int)

/**
 * The 3D LUT textures of one GL context. A table is parsed and uploaded once per id, as a
 * filterable 16-bit float texture (32-bit float textures are not filterable in ES 3.0 without an
 * extension); a LUT that cannot be loaded is reported once and never retried until [releaseGl]. All
 * calls run on the render thread.
 */
internal class LutTextureStore(private val open: (String) -> InputStream?) {
    private val uploaded = HashMap<String, UploadedLut>()
    private val failed = HashSet<String>()

    /**
     * The uploaded table for [lutId], or null when it cannot be read (the shader then skips the
     * effect).
     */
    fun load(lutId: String): UploadedLut? {
        uploaded[lutId]?.let {
            return it
        }
        if (lutId in failed) return null
        val lut =
            try {
                val text =
                    open(lutId)?.bufferedReader()?.use { it.readText() }
                        ?: throw CubeLutParser.CubeFormatException(
                            "LUT '$lutId' is not stored on this device."
                        )
                CubeLutParser.parse(text)
            } catch (e: Exception) {
                android.util.Log.w("ClipForgeLut", "LUT '$lutId' could not be loaded: ${e.message}")
                failed += lutId
                return null
            }
        val texture = upload(lut.rgb, lut.size)
        if (texture == 0) {
            failed += lutId
            return null
        }
        return UploadedLut(texture, lut.size).also { uploaded[lutId] = it }
    }

    private fun upload(rgb: FloatArray, size: Int): Int {
        val texels = size * size * size
        val half = ShortBuffer.allocate(texels * 3)
        for (v in rgb) half.put(floatToHalfBits(v))
        half.position(0)
        val name = IntArray(1)
        GLES30.glGenTextures(1, name, 0)
        if (name[0] == 0) return 0
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, name[0])
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGB16F,
            size,
            size,
            size,
            0,
            GLES30.GL_RGB,
            GLES30.GL_HALF_FLOAT,
            half,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        for (axis in
            intArrayOf(
                GLES30.GL_TEXTURE_WRAP_S,
                GLES30.GL_TEXTURE_WRAP_T,
                GLES30.GL_TEXTURE_WRAP_R,
            )) {
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, axis, GLES30.GL_CLAMP_TO_EDGE)
        }
        if (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
            GLES30.glDeleteTextures(1, name, 0)
            return 0
        }
        return name[0]
    }

    /** Deletes every texture; the next [load] uploads again (after a context change). */
    fun releaseGl() {
        uploaded.values.forEach { GLES30.glDeleteTextures(1, intArrayOf(it.texture), 0) }
        uploaded.clear()
        failed.clear()
    }
}
