package app.clipforge.media.rendering.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** QuadMathTest: locks the pure twin of the vertex-shader quad math. */
class QuadMathTest {

    private val aspect169 = 1920f / 1080f   // 1.7778
    private val aspect916 = 1080f / 1920f

    /** Full-size layer, no rotation: corners at 0/1 on both axes. */
    @Test
    fun `full-size layer corners span the canvas`() {
        for (posX in listOf(-1f, 1f)) for (posY in listOf(-1f, 1f)) {
            val v = QuadMath.transform(posX, posY, 0f, 0f, 1f, 1f, 0f, aspect169)
            assertTrue("x=${v.x}", v.x >= -0.001f && v.x <= 1.001f)
            assertTrue("y=${v.y}", v.y >= -0.001f && v.y <= 1.001f)
        }
        assertEquals(
            1f,
            QuadMath.transform(1f, 1f, 0f, 0f, 1f, 1f, 0f, aspect169).x,
            1e-5f,
        )
        assertEquals(
            1f,
            QuadMath.transform(1f, 1f, 0f, 0f, 1f, 1f, 0f, aspect169).y,
            1e-5f,
        )
    }

    /**
     * Half-size centered PiP: dest is (left, 1-bottom, w, h) — the renderer's uDest for the rect
     * (0.25,0.25)-(0.75,0.75). The quad spans 0.25..0.75.
     */
    @Test
    fun `half-size centered layer spans its dest rect`() {
        // GL y-up dest for a centered half-size rect: y = 1 - bottom = 0.25.
        val v = QuadMath.transform(1f, 1f, 0.25f, 0.25f, 0.5f, 0.5f, 0f, aspect169)
        assertEquals(0.75f, v.x, 1e-5f)
        assertEquals(0.75f, v.y, 1e-5f)
        val v2 = QuadMath.transform(-1f, -1f, 0.25f, 0.25f, 0.5f, 0.5f, 0f, aspect169)
        assertEquals(0.25f, v2.x, 1e-5f)
        assertEquals(0.25f, v2.y, 1e-5f)
    }

    /** Offset layer: rect centre is dest.xy + dest.zw/2, not the canvas centre. */
    @Test
    fun `offset layer is centered on its dest rect`() {
        // dest x=0.25, y=0.5, w=0.5, h=0.4 → center (0.5, 0.7).
        val v = QuadMath.transform(0f, 0f, 0.25f, 0.5f, 0.5f, 0.4f, 0f, aspect169)
        assertEquals(0.5f, v.x, 1e-5f)
        assertEquals(0.7f, v.y, 1e-5f)
    }

    /**
     * Rotation 90 on a 16:9 canvas must be a rigid pixel-space rotation: the canvas-space offset,
     * converted to PIXELS, is exactly the 90° rotation of the original pixel vector — no shear, no
     * stretch.
     */
    @Test
    fun `rotation 90 on 16x9 is rigid in pixel space`() {
        val w = 1920f
        val h = 1080f
        val cx = 0.5f
        val cy = 0.5f
        val v = QuadMath.transform(1f, 1f, 0f, 0f, 1f, 1f, 90f, aspect169)
        // Original corner offset in pixels: (0.5*W, 0.5*H).
        val ox = 0.5f * w
        val oy = 0.5f * h
        // GLSL 90°: (y, -x) in the compensated space → expect (0.5*H, -0.5*W)
        // pixels relative to the center (see VERTEX_SHADER: mat2(cos,-sin,sin,cos)).
        val expectedX = 0.5f * h
        val expectedY = -0.5f * w
        assertEquals(expectedX, (v.x - cx) * w, 0.5f)   // sub-pixel tolerance
        assertEquals(expectedY, (v.y - cy) * h, 0.5f)
    }

    @Test
    fun `rotation 45 of a small layer is rigid (no shear) on 16x9`() {
        val w = 1920f
        val h = 1080f
        // Half-size quad centered on the canvas: dest (0.25, 0.25, 0.5, 0.5).
        val ox = 0.25f * w
        val oy = 0.25f * h
        val originalLen = kotlin.math.hypot(ox.toDouble(), oy.toDouble())
        val v = QuadMath.transform(1f, 1f, 0.25f, 0.25f, 0.5f, 0.5f, 45f, aspect169)
        val outLen = kotlin.math.hypot(((v.x - 0.5f) * w).toDouble(), ((v.y - 0.5f) * h).toDouble())
        assertEquals(originalLen, outLen, 0.5)   // sub-pixel tolerance
    }

    /** Same rigidity check on a portrait canvas (9:16). */
    @Test
    fun `rotation 45 is rigid on 9x16 too`() {
        val w = 1080f
        val h = 1920f
        val v = QuadMath.transform(1f, 1f, 0f, 0f, 1f, 1f, 45f, aspect916)
        val ox = 0.5f * w
        val oy = 0.5f * h
        val originalLen = kotlin.math.hypot(ox.toDouble(), oy.toDouble())
        val outLen = kotlin.math.hypot(((v.x - 0.5f) * w).toDouble(), ((v.y - 0.5f) * h).toDouble())
        assertEquals(originalLen, outLen, 0.5)
    }

    /** Texel step: one texel of the ACTUAL texture, not the crop span. */
    @Test
    fun `texelStep is one over the texture pixel size`() {
        val step = QuadMath.texelStep(1920, 1080)
        assertEquals(1f / 1920f, step.x, 1e-9f)
        assertEquals(1f / 1080f, step.y, 1e-9f)
        // Degenerate sizes never divide by zero.
        assertEquals(1f, QuadMath.texelStep(0, 0).x, 1e-9f)
        assertEquals(1f, QuadMath.texelStep(0, 0).y, 1e-9f)
    }

    /** uDest.zw must scale the quad — full canvas vs half-size differ. */
    @Test
    fun `quad scales with dest size`() {
        val full = QuadMath.transform(1f, 1f, 0f, 0f, 1f, 1f, 0f, aspect169)
        val half = QuadMath.transform(1f, 1f, 0.25f, 0.25f, 0.5f, 0.5f, 0f, aspect169)
        assertEquals(0.5f * (full.x - 0.5f), half.x - 0.5f, 1e-5f)
        assertEquals(0.5f * (full.y - 0.5f), half.y - 0.5f, 1e-5f)
    }

    // cornerSdf / cornerRadiusPp (rounded-corner isotropy). The twin mirrors the CANONICAL
    // rounded-box SDF (with the trailing -r): center -> -b, corner-circle center -> -r, arc -> 0,
    // exact outside.

    /** Layer rect on a 16:9 canvas: 0.5 x 0.28 normalized (960x302 px). */
    private val cw = 0.5f
    private val ch = 0.28f
    private val frac = 0.3f

    /** pp-space box of the layer: halfX/halfY and the corner radius. */
    private val halfX = cw * 0.5f * aspect169
    private val halfY = ch * 0.5f
    private val rPp = QuadMath.cornerRadiusPp(frac, cw, ch, aspect169)

    /** pp box coords -> layer UV. */
    private fun uvAt(ppX: Float, ppY: Float) = Pair(
        0.5f + ppX / (cw * aspect169),
        0.5f + ppY / ch,
    )

    /**
     * ISOTROPY: points on a circle around the corner-circle center at radius s (outside the arc)
     * all measure dist == s - r — for EVERY angle.
     */
    @Test
    fun `corner sdf is isotropic in pixels on 16x9`() {
        val ccX = halfX - rPp
        val ccY = halfY - rPp
        val s = rPp + 0.05f
        for (deg in listOf(0f, 15f, 30f, 45f, 60f, 75f, 90f)) {
            val rad = Math.toRadians(deg.toDouble())
            val (ux, uy) = uvAt(
                ccX + s * kotlin.math.cos(rad).toFloat(),
                ccY + s * kotlin.math.sin(rad).toFloat(),
            )
            val dist = QuadMath.cornerSdf(ux, uy, cw, ch, rPp, aspect169)
            assertEquals("angle $deg deg must measure s - r", s - rPp, dist, 1e-5f)
        }
    }

    @Test
    fun `the old non-compensated sdf was anisotropic`() {
        val rNorm = frac * kotlin.math.min(cw, ch)
        /** The exact old shader formula, normalized canvas units. */
        fun oldSdf(uvX: Float, uvY: Float): Float {
            val pX = (uvX - 0.5f) * cw
            val pY = (uvY - 0.5f) * ch
            val qX = kotlin.math.abs(pX) - cw / 2f + rNorm
            val qY = kotlin.math.abs(pY) - ch / 2f + rNorm
            val mX = kotlin.math.max(qX, 0f)
            val mY = kotlin.math.max(qY, 0f)
            return kotlin.math.sqrt(mX * mX + mY * mY) + kotlin.math.min(kotlin.math.max(qX, qY), 0f)
        }
        val ccX = halfX - rPp
        val ccY = halfY - rPp
        val d = 0.04f   // a pixel offset from the circle center
        val (uxH, uyH) = uvAt(ccX + d, ccY)          // along x
        val (uxV, uyV) = uvAt(ccX, ccY + d)          // along y — same PIXEL length
        assertTrue(
            "the old formula measured the same pixels differently (bug)",
            kotlin.math.abs(oldSdf(uxH, uyH) - oldSdf(uxV, uyV)) > 1e-3f,
        )
        // And the FIXED twin measures them identically.
        assertEquals(
            QuadMath.cornerSdf(uxH, uyH, cw, ch, rPp, aspect169),
            QuadMath.cornerSdf(uxV, uyV, cw, ch, rPp, aspect169),
            1e-6f,
        )
    }

    /**
     * Canonical SDF landmarks (the trailing -r term): center -> -b, corner-circle center -> -r,
     * the arc -> 0 — each exact.
     */
    @Test
    fun `sdf landmarks are exact with the canonical -r term`() {
        // Box center: distance to the straight edge == -halfY (shorter half).
        assertEquals(-halfY, QuadMath.cornerSdf(0.5f, 0.5f, cw, ch, rPp, aspect169), 1e-5f)
        // Corner-circle center: exactly -r.
        val (cux, cuy) = uvAt(halfX - rPp, halfY - rPp)
        assertEquals(-rPp, QuadMath.cornerSdf(cux, cuy, cw, ch, rPp, aspect169), 1e-5f)
        // A point ON the arc (radially out from the circle center): 0.
        val (aux, auy) = uvAt(halfX - rPp + rPp * 0.70710678f, halfY - rPp + rPp * 0.70710678f)
        assertEquals(0f, QuadMath.cornerSdf(aux, auy, cw, ch, rPp, aspect169), 1e-5f)
        // (Old space: halfSize (0.25, 0.14), r 0.084, circle center in box units (0.166, 0.056) -> uv
        // (0.832, 0.7).)
        val oldCircleCenterUvX = 0.5f + (0.25f - 0.084f) / 0.5f
        val oldCircleCenterUvY = 0.5f + (0.14f - 0.084f) / 0.28f
        val oldQx = kotlin.math.abs((oldCircleCenterUvX - 0.5f) * cw) - 0.25f + 0.084f
        val oldQy = kotlin.math.abs((oldCircleCenterUvY - 0.5f) * ch) - 0.14f + 0.084f
        val oldTruncAtCircleCenter =
            kotlin.math.sqrt(kotlin.math.max(oldQx, 0f) * kotlin.math.max(oldQx, 0f) +
                kotlin.math.max(oldQy, 0f) * kotlin.math.max(oldQy, 0f)) +
                kotlin.math.min(kotlin.math.max(oldQx, oldQy), 0f)
        assertEquals(0f, oldTruncAtCircleCenter, 1e-6f)
        // The canonical twin at the SAME point: -r (fully covered).
        assertEquals(
            -0.084f,
            QuadMath.cornerSdf(oldCircleCenterUvX, oldCircleCenterUvY, cw, ch, 0.084f, 1f),
            1e-5f,
        )
    }

    /** Square canvas: the compensation is a no-op (aspect 1). */
    @Test
    fun `corner sdf on a square canvas needs no compensation`() {
        val r = QuadMath.cornerRadiusPp(0.25f, 0.4f, 0.4f, 1f)
        assertEquals(0.25f * 0.4f, r, 1e-6f)
        // Center point: inside by the full half-size (canonical SDF).
        assertEquals(-0.2f, QuadMath.cornerSdf(0.5f, 0.5f, 0.4f, 0.4f, r, 1f), 1e-6f)
        // Corner-circle center: -r.
        val (cux, cuy) = Pair(0.5f + (0.2f - r) / 0.4f, 0.5f + (0.2f - r) / 0.4f)
        assertEquals(-r, QuadMath.cornerSdf(cux, cuy, 0.4f, 0.4f, r, 1f), 1e-6f)
    }

    /** cornerRadiusPp converts only when the shorter side is the WIDTH. */
    @Test
    fun `radius converts when the shorter side is horizontal`() {
        // Height shorter (0.28 < 0.5): y units ARE pixel-proportional units.
        assertEquals(frac * ch, QuadMath.cornerRadiusPp(frac, cw, ch, aspect169), 1e-6f)
        // Width shorter (0.2 < 0.9): convert the normalized x by the aspect.
        assertEquals(
            frac * 0.2f * aspect169,
            QuadMath.cornerRadiusPp(frac, 0.2f, 0.9f, aspect169),
            1e-6f,
        )
        // Portrait canvas, width shorter: same conversion with its aspect.
        assertEquals(
            frac * 0.3f * aspect916,
            QuadMath.cornerRadiusPp(frac, 0.3f, 0.8f, aspect916),
            1e-6f,
        )
        // Fraction clamped to 0..0.5 (oversized fractions both yield 0.5·min side).
        assertEquals(0.5f * ch, QuadMath.cornerRadiusPp(0.9f, cw, ch, aspect169), 1e-6f)
        assertEquals(0.5f * ch, QuadMath.cornerRadiusPp(1f, cw, ch, aspect169), 1e-6f)
        assertEquals(0f, QuadMath.cornerRadiusPp(0f, cw, ch, aspect169), 1e-6f)
        assertEquals(0f, QuadMath.cornerRadiusPp(-1f, cw, ch, aspect169), 1e-6f)
    }

    /**
     * REGRESSION (review :media #7): a layer NARROWER in normalized units but WIDER in
     * pixels (500×400 px on 1920×1080) — the old normalized-min-then-scale picked the
     * width side and produced a radius LARGER than the pixel-shorter half-height,
     * distorting the corners. The shorter side must be compared in PIXEL-PROPORTIONAL
     * space: min(w·aspect, h).
     */
    @Test
    fun `radius picks the pixel shorter side not the normalized one`() {
        // 500×400 px on 1920×1080: normalized 0.2604×0.3704 (width < height), but in
        // pixels width (500) > height (400) — the HEIGHT is the shorter side.
        val w = 500f / 1920f
        val h = 400f / 1080f
        val r = QuadMath.cornerRadiusPp(0.3f, w, h, aspect169)
        // Must be a fraction of the pixel-shorter side (height), NOT w·aspect.
        assertEquals(0.3f * h, r, 1e-6f)
        // And it must fit inside the shorter half-side (the old value 0.3·w·aspect
        // exceeded it, blowing the SDF past the straight edges).
        assertTrue(r <= 0.5f * h + 1e-6f)
    }

    /** Outside the box the distance is exact: inset from each straight edge. */
    @Test
    fun `sdf is exact outside the straight edges`() {
        // Just past the top edge (uv.y = 0.5 + (halfY + e)/ch): dist == e.
        val e = 0.03f
        val (_, uyTop) = uvAt(0f, halfY + e)
        assertEquals(e, QuadMath.cornerSdf(0.5f, uyTop, cw, ch, rPp, aspect169), 1e-5f)
        // Just past the right edge (pp x = halfX + e): dist == e too — the
        // SAME e in pixels, equal on both axes (isotropy at the edges).
        val (uxRight, _) = uvAt(halfX + e, 0f)
        assertEquals(e, QuadMath.cornerSdf(uxRight, 0.5f, cw, ch, rPp, aspect169), 1e-5f)
        // Inside, just short of the top edge: -e.
        val (_, uyIn) = uvAt(0f, halfY - e)
        assertEquals(-e, QuadMath.cornerSdf(0.5f, uyIn, cw, ch, rPp, aspect169), 1e-5f)
    }
}
