package app.clipforge.core.model.rendering

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** ClipForge 3.2 Phase 7: the 3D LUT model, its CPU twin and the half-float encoding. */
class Lut3DTest {

    @Test
    fun `an identity LUT maps every colour to itself`() {
        val lut = Lut3D.identity(2)
        val out = lut.apply(0.25f, 0.5f, 0.75f)
        assertEquals(0.25f, out[0], 1e-6f)
        assertEquals(0.5f, out[1], 1e-6f)
        assertEquals(0.75f, out[2], 1e-6f)
    }

    @Test
    fun `a channel swap LUT swaps the channels and clamps its input`() {
        val lut = Lut3D.identity(2)
        val swapped = Lut3D(2, FloatArray(24) { i -> lut.rgb[(i / 3) * 3 + (2 - i % 3)] })
        val out = swapped.apply(0.2f, 0.4f, 0.6f)
        assertEquals(0.6f, out[0], 1e-6f)
        assertEquals(0.4f, out[1], 1e-6f)
        assertEquals(0.2f, out[2], 1e-6f)
        val clamped = swapped.apply(-1f, 2f, 0.5f)
        assertEquals(1f, clamped[1], 1e-6f)
        assertEquals(0f, clamped[2], 1e-6f)
    }

    @Test
    fun `a LUT with the wrong data size or a non-finite value is refused`() {
        try {
            Lut3D(3, FloatArray(10))
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // expected
        }
        try {
            Lut3D(2, FloatArray(24) { if (it == 5) Float.NaN else 0f })
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `the cube writer and reader round-trip a table`() {
        val lut = Lut3D.identity(4)
        val text = CubeLutParser.write(lut, "My \"LUT\"")
        val back = CubeLutParser.parse(text)
        assertEquals(4, back.size)
        assertTrue(back.rgb.contentEquals(lut.rgb))
        assertTrue(text.contains("TITLE \"My 'LUT'\""))
    }

    @Test
    fun `a cube file with a wrong count or a 1D table is refused`() {
        for (bad in
            listOf(
                "LUT_3D_SIZE 2\n0 0 0\n",
                "LUT_1D_SIZE 2\n0 0 0\n1 1 1\n",
                "LUT_3D_SIZE x\n",
                "LUT_3D_SIZE 2\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 2\n" + "0 0 0\n".repeat(8),
            )) {
            try {
                CubeLutParser.parse(bad)
                fail("expected CubeFormatException for: $bad")
            } catch (e: CubeLutParser.CubeFormatException) {
                // expected
            }
        }
    }

    @Test
    fun `a cube file with comments and blank lines parses`() {
        val text =
            "# comment\nTITLE \"t\"\n\nLUT_3D_SIZE 2\n" +
                (0 until 8).joinToString("\n") { i ->
                    "${i and 1} ${(i shr 1) and 1} ${(i shr 2) and 1}"
                }
        val lut = CubeLutParser.parse(text)
        assertEquals(2, lut.size)
        assertEquals(1f, lut.rgb[3], 0f)
    }

    @Test
    fun `half floats encode the values a LUT holds`() {
        fun bits(v: Float) = floatToHalfBits(v).toInt() and 0xFFFF
        assertEquals(0x0000, bits(0f))
        assertEquals(0x3C00, bits(1f))
        assertEquals(0xBC00, bits(-1f))
        assertEquals(0x3555, bits(0.33333334f))
        assertEquals(0x7C00, bits(Float.POSITIVE_INFINITY))
    }

    // Axis order of the .cube format: red varies fastest, blue slowest.

    @Test
    fun `the identity table is laid out like the reference cube identity`() {
        val lut = Lut3D.identity(2)
        val expected =
            listOf(
                Triple(0f, 0f, 0f), Triple(1f, 0f, 0f), Triple(0f, 1f, 0f), Triple(1f, 1f, 0f),
                Triple(0f, 0f, 1f), Triple(1f, 0f, 1f), Triple(0f, 1f, 1f), Triple(1f, 1f, 1f),
            )
        expected.forEachIndexed { i, (r, g, b) ->
            assertEquals("red of point $i", r, lut.rgb[i * 3], 0f)
            assertEquals("green of point $i", g, lut.rgb[i * 3 + 1], 0f)
            assertEquals("blue of point $i", b, lut.rgb[i * 3 + 2], 0f)
        }
    }

    @Test
    fun `an asymmetric cube file grades each channel from its own axis`() {
        // Point (r, g, b) maps to (0.1 + 0.5 r, 0.2 + 0.25 g, 0.05 + 0.75 b), written in file
        // order (blue slowest, red fastest) exactly as other tools write it.
        val text =
            "LUT_3D_SIZE 2\n" +
                (0 until 8).joinToString("\n") { i ->
                    val r = i and 1
                    val g = (i shr 1) and 1
                    val b = (i shr 2) and 1
                    "${0.1 + 0.5 * r} ${0.2 + 0.25 * g} ${0.05 + 0.75 * b}"
                }
        val lut = CubeLutParser.parse(text)
        val red = lut.apply(1f, 0f, 0f)
        assertEquals(0.6f, red[0], 1e-6f)
        assertEquals(0.2f, red[1], 1e-6f)
        assertEquals(0.05f, red[2], 1e-6f)
        val blue = lut.apply(0f, 0f, 1f)
        assertEquals(0.1f, blue[0], 1e-6f)
        assertEquals(0.2f, blue[1], 1e-6f)
        assertEquals(0.8f, blue[2], 1e-6f)
        val mid = lut.apply(0.5f, 0.5f, 0.5f)
        assertEquals(0.35f, mid[0], 1e-6f)
        assertEquals(0.325f, mid[1], 1e-6f)
        assertEquals(0.425f, mid[2], 1e-6f)
    }

    @Test
    fun `the written file keeps the cube axis order`() {
        val text = CubeLutParser.write(Lut3D.identity(2))
        val dataLines = text.lineSequence().filter { it.firstOrNull()?.isDigit() == true }.toList()
        val expected =
            listOf(
                Triple(0f, 0f, 0f), Triple(1f, 0f, 0f), Triple(0f, 1f, 0f), Triple(1f, 1f, 0f),
                Triple(0f, 0f, 1f), Triple(1f, 0f, 1f), Triple(0f, 1f, 1f), Triple(1f, 1f, 1f),
            )
        assertEquals(expected.size, dataLines.size)
        dataLines.forEachIndexed { i, line ->
            val values = line.split(' ').map { it.toFloat() }
            assertEquals("red of line $i", expected[i].first, values[0], 0f)
            assertEquals("green of line $i", expected[i].second, values[1], 0f)
            assertEquals("blue of line $i", expected[i].third, values[2], 0f)
        }
    }

    @Test
    fun `the identity maps every colour to itself at a realistic size`() {
        val lut = Lut3D.identity(33)
        for ((r, g, b) in listOf(Triple(0f, 0f, 0f), Triple(1f, 1f, 1f), Triple(0.2f, 0.7f, 0.45f))) {
            val out = lut.apply(r, g, b)
            assertEquals(r, out[0], 1e-6f)
            assertEquals(g, out[1], 1e-6f)
            assertEquals(b, out[2], 1e-6f)
        }
    }

    // Resource limits of the parser

    private fun refusesCube(text: String): Boolean =
        try {
            CubeLutParser.parse(text)
            false
        } catch (e: CubeLutParser.CubeFormatException) {
            true
        }

    @Test
    fun `a declared size outside the supported range is refused before a value is read`() {
        assertTrue(refusesCube("LUT_3D_SIZE 256\n" + "0 0 0\n".repeat(100)))
        assertTrue(refusesCube("LUT_3D_SIZE 1000\n"))
        assertTrue(refusesCube("LUT_3D_SIZE 1\n0 0 0\n"))
        assertTrue(refusesCube("LUT_3D_SIZE 66\n" + "0 0 0\n".repeat(10)))
    }

    @Test
    fun `a value count that disagrees with the declared size is refused`() {
        assertTrue(refusesCube("LUT_3D_SIZE 2\n" + "0 0 0\n".repeat(9)))
        assertTrue(refusesCube("LUT_3D_SIZE 3\n" + "0 0 0\n".repeat(26)))
        assertTrue(refusesCube("0 0 0\n".repeat(8) + "LUT_3D_SIZE 2\n"))
        assertTrue(refusesCube("# only a comment\n"))
    }

    @Test
    fun `a value that is not a finite number is a format error`() {
        for (bad in listOf("NaN 0 0", "Infinity 0 0", "x 0 0")) {
            assertTrue(bad, refusesCube("LUT_3D_SIZE 2\n$bad\n" + "0 0 0\n".repeat(7)))
        }
    }
}
