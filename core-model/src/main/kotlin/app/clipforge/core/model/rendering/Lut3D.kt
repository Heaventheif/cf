package app.clipforge.core.model.rendering

import kotlin.math.max
import kotlin.math.min

/**
 * A 3D colour lookup table: the output colour for every point of an N x N x N grid over the 0..1
 * RGB domain. The grid is stored with red as the innermost (fastest) index, green in the middle
 * and blue outermost — the data order of the `.cube` format (Adobe / IRIDAS) and the memory order
 * of a 3D texture whose x axis is red, so a parsed file fills the array as it is read and the
 * texture is sampled at (r, g, b) directly.
 */
class Lut3D(val size: Int, val rgb: FloatArray) {

    init {
        require(size in MIN_SIZE..MAX_SIZE) { "LUT size $size is outside $MIN_SIZE..$MAX_SIZE." }
        require(rgb.size == size * size * size * 3) {
            "LUT data has ${rgb.size} values, expected ${size * size * size * 3}."
        }
        require(rgb.all { it.isFinite() }) { "LUT data contains a non-finite value." }
    }

    /**
     * Trilinear lookup for input [r], [g], [b] in 0..1 (clamped), written into [out] as r, g, b.
     * This is the CPU twin of the shader's linear-filtered 3D texture sample.
     */
    fun apply(r: Float, g: Float, b: Float, out: FloatArray = FloatArray(3)): FloatArray {
        val n = size - 1
        val x = (r.coerceIn(0f, 1f) * n).toDouble()
        val y = (g.coerceIn(0f, 1f) * n).toDouble()
        val z = (b.coerceIn(0f, 1f) * n).toDouble()
        val i0 = min(n, x.toInt())
        val j0 = min(n, y.toInt())
        val k0 = min(n, z.toInt())
        val i1 = min(n, i0 + 1)
        val j1 = min(n, j0 + 1)
        val k1 = min(n, k0 + 1)
        val fx = (x - i0).toFloat()
        val fy = (y - j0).toFloat()
        val fz = (z - k0).toFloat()
        for (c in 0..2) {
            val c000 = rgb[index(i0, j0, k0, c)]
            val c100 = rgb[index(i1, j0, k0, c)]
            val c010 = rgb[index(i0, j1, k0, c)]
            val c110 = rgb[index(i1, j1, k0, c)]
            val c001 = rgb[index(i0, j0, k1, c)]
            val c101 = rgb[index(i1, j0, k1, c)]
            val c011 = rgb[index(i0, j1, k1, c)]
            val c111 = rgb[index(i1, j1, k1, c)]
            val c00 = c000 + (c100 - c000) * fx
            val c10 = c010 + (c110 - c010) * fx
            val c01 = c001 + (c101 - c001) * fx
            val c11 = c011 + (c111 - c011) * fx
            out[c] = (c00 + (c10 - c00) * fy) * (1f - fz) + (c01 + (c11 - c01) * fy) * fz
        }
        return out
    }

    /** Index of channel [c] at red [i], green [j], blue [k]; red varies fastest. */
    private fun index(i: Int, j: Int, k: Int, c: Int): Int = ((k * size + j) * size + i) * 3 + c

    companion object {
        const val MIN_SIZE = 2

        /**
         * 65 is the largest size phone GPUs are given a 3D texture for (65³ × 3 half floats is
         * under 2 MB); a 256 table would need hundreds of megabytes to parse and upload.
         */
        const val MAX_SIZE = 65

        /** A LUT that maps every colour to itself. */
        fun identity(size: Int = 2): Lut3D {
            val data = FloatArray(size * size * size * 3)
            var p = 0
            for (k in 0 until size) for (j in 0 until size) for (i in 0 until size) {
                data[p++] = i.toFloat() / max(1, size - 1)
                data[p++] = j.toFloat() / max(1, size - 1)
                data[p++] = k.toFloat() / max(1, size - 1)
            }
            return Lut3D(size, data)
        }
    }
}
