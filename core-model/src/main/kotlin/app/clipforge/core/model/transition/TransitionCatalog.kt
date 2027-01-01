package app.clipforge.core.model.transition

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * TransitionCatalog: the ONE definition of every transition — id, display name, the coverage
 * shape it reveals through, the motion it moves its clips with and its tint. `Transitions`
 * (:media) resolves a clip's state from it and the composition shader's `transitionShapeAlpha()`
 * mirrors [TransitionShapes] formula for formula, so preview, GL export and CPU tests agree by
 * construction. The seven original ids keep their original looks (ARCH-16 era behaviour).
 */
object TransitionCatalog {

    /** Coverage shapes, in the order the composition shader's `uTransShape` integer encodes them. */
    enum class Shape {
        NONE, LINEAR, CIRCLE, DIAMOND, POLYGON, CLOCK, SPIRAL, CHECKERBOARD, BLINDS, SHUTTER, GRID,
        CROSS_SPLIT, CENTER_SPLIT,
        // 2026-12-31 second extension: appended so the earlier ordinals (and the shader branches
        // that mirror them) keep their meaning.
        CHEVRON, HEART, STAR, HONEYCOMB, ELLIPSE, DIAGONAL_STRIPES, ZIGZAG, SPLIT_VERTICAL,
        BLINDS_HORIZONTAL,
    }

    /** How a transition moves its clips (normalized canvas units, degrees, scale factors). */
    enum class Motion {
        NONE, SLIDE, PUSH, PUSH_UP, PARALLAX, WHIP, FAST_PAN, ROLL, ZOOM_THROUGH, ZOOM_PUNCH,
        ZOOM_ROTATE, ZOOM_WHIP, ZOOM_PULL, ZOOM_DYNAMIC, JITTER, SHAKE,
        FLIP, SPIN, DIAGONAL_PUSH, CROSS_ZOOM, ZOOM_SPIN,
    }

    /** The alpha curve of the incoming / outgoing clip. */
    enum class Visibility { LINEAR, SMOOTH, HALF_LIFTED, DIP }

    /**
     * @param shape coverage shape (NONE = alpha / motion only).
     * @param cells shape granularity (polygon sides, checker / blinds / grid count).
     * @param angleDeg direction of the linear wipe (0 = left to right, 90 = bottom to top).
     * @param feather softness of the coverage edge in coverage units.
     * @param reverse true when the shape reveals from the edge INWARD (iris close) instead of
     *    from the center outward.
     * @param tintArgb additive colour that peaks in the middle of the transition (flash, light leak).
     * @param tintAmount peak strength of the tint, 0..1.
     */
    data class Spec(
        val typeId: String,
        val displayName: String,
        val shape: Shape = Shape.NONE,
        val cells: Float = 0f,
        val angleDeg: Float = 0f,
        val feather: Float = 0.02f,
        val reverse: Boolean = false,
        val motion: Motion = Motion.NONE,
        val visibility: Visibility = Visibility.LINEAR,
        val tintArgb: Long? = null,
        val tintAmount: Float = 0f,
    )

    private const val WARM_LEAK = 0xFFFFB070L
    private const val BURN = 0xFFE04010L
    private const val CYAN = 0xFF40E0FFL

    /** THE definition list; the registry, the panel, the scene and the shader follow it. */
    val all: List<Spec> = listOf(
        // Original seven (unchanged looks: handled by the legacy branches of Transitions).
        Spec("transition.fade", "Fade"),
        Spec("transition.dissolve", "Dissolve"),
        Spec("transition.slide", "Slide", motion = Motion.SLIDE),
        Spec("transition.zoom", "Zoom", visibility = Visibility.SMOOTH),
        Spec("transition.wipe", "Wipe", shape = Shape.LINEAR),
        Spec("transition.blur", "Blur", visibility = Visibility.SMOOTH),
        Spec("transition.cinematic", "Simple Cinematic", visibility = Visibility.HALF_LIFTED),

        // Motion.
        Spec("transition.push", "Push", motion = Motion.PUSH),
        Spec("transition.push.up", "Push up", motion = Motion.PUSH_UP),
        Spec("transition.parallax", "Parallax slide", motion = Motion.PARALLAX),
        Spec("transition.whip", "Whip pan", motion = Motion.WHIP, visibility = Visibility.DIP),
        Spec("transition.fastpan", "Fast pan", motion = Motion.FAST_PAN, visibility = Visibility.DIP),
        Spec("transition.roll", "Camera roll", motion = Motion.ROLL),
        Spec("transition.splitpush", "Split push", shape = Shape.CENTER_SPLIT, motion = Motion.PUSH),

        // Zoom family.
        Spec(
            "transition.zoom.through", "Zoom through",
            motion = Motion.ZOOM_THROUGH, visibility = Visibility.SMOOTH,
        ),
        Spec("transition.zoom.punch", "Zoom punch", motion = Motion.ZOOM_PUNCH, visibility = Visibility.SMOOTH),
        Spec("transition.zoom.rotate", "Zoom rotate", motion = Motion.ZOOM_ROTATE, visibility = Visibility.SMOOTH),
        Spec("transition.zoom.whip", "Zoom whip", motion = Motion.ZOOM_WHIP, visibility = Visibility.SMOOTH),
        Spec("transition.zoom.pull", "Zoom pull", motion = Motion.ZOOM_PULL, visibility = Visibility.SMOOTH),
        Spec("transition.zoom.dynamic", "Dynamic zoom", motion = Motion.ZOOM_DYNAMIC, visibility = Visibility.SMOOTH),

        // Geometric coverage.
        Spec("transition.circle", "Circle reveal", shape = Shape.CIRCLE),
        Spec("transition.diamond", "Diamond reveal", shape = Shape.DIAMOND),
        Spec("transition.polygon", "Polygon reveal", shape = Shape.POLYGON, cells = 6f),
        Spec("transition.iris.open", "Iris open", shape = Shape.CIRCLE, reverse = true),
        Spec("transition.iris.close", "Iris close", shape = Shape.CIRCLE),
        Spec("transition.wipe.up", "Wipe up", shape = Shape.LINEAR, angleDeg = 90f),
        Spec("transition.wipe.diagonal", "Diagonal wipe", shape = Shape.LINEAR, angleDeg = 45f),
        Spec("transition.wipe.clock", "Clock wipe", shape = Shape.CLOCK),
        Spec("transition.wipe.radial", "Radial wipe", shape = Shape.CENTER_SPLIT),
        Spec("transition.wipe.spiral", "Spiral wipe", shape = Shape.SPIRAL),
        Spec("transition.checkerboard", "Checkerboard", shape = Shape.CHECKERBOARD, cells = 8f),
        Spec("transition.blinds", "Venetian blinds", shape = Shape.BLINDS, cells = 8f),
        Spec("transition.shutter", "Shutter", shape = Shape.SHUTTER, cells = 6f),
        Spec("transition.grid", "Grid reveal", shape = Shape.GRID, cells = 5f),
        Spec("transition.crosssplit", "Cross split", shape = Shape.CROSS_SPLIT),
        Spec("transition.splitreveal", "Split reveal", shape = Shape.CENTER_SPLIT),

        // Cinematic.
        Spec("transition.flash", "Flash", visibility = Visibility.SMOOTH, tintArgb = 0xFFFFFFFFL, tintAmount = 0.9f),
        Spec("transition.lightleak", "Light leak", tintArgb = WARM_LEAK, tintAmount = 0.6f),
        Spec("transition.filmburn", "Film burn", tintArgb = BURN, tintAmount = 0.7f, visibility = Visibility.SMOOTH),
        Spec("transition.glitch", "Glitch", motion = Motion.JITTER, tintArgb = CYAN, tintAmount = 0.25f),
        Spec("transition.shake", "Camera shake", motion = Motion.SHAKE),
        Spec("transition.vhs", "VHS", motion = Motion.JITTER, tintArgb = CYAN, tintAmount = 0.1f),
        Spec("transition.rgb.split", "RGB split", motion = Motion.JITTER, tintArgb = CYAN, tintAmount = 0.2f),

        // Second extension (2026-12-31): more coverage shapes and motions.
        Spec("transition.chevron", "Chevron wipe", shape = Shape.CHEVRON),
        Spec("transition.heart", "Heart reveal", shape = Shape.HEART),
        Spec("transition.star", "Star reveal", shape = Shape.STAR),
        Spec("transition.honeycomb", "Honeycomb", shape = Shape.HONEYCOMB, cells = 6f),
        Spec("transition.ellipse", "Ellipse reveal", shape = Shape.ELLIPSE),
        Spec("transition.stripes", "Diagonal stripes", shape = Shape.DIAGONAL_STRIPES, cells = 6f),
        Spec("transition.zigzag", "Zigzag wipe", shape = Shape.ZIGZAG, cells = 6f),
        Spec("transition.barndoor", "Barn door", shape = Shape.CENTER_SPLIT),
        Spec("transition.barndoor.vertical", "Barn door vertical", shape = Shape.SPLIT_VERTICAL),
        Spec("transition.box.open", "Box open", shape = Shape.CROSS_SPLIT, reverse = true),
        Spec("transition.box.close", "Box close", shape = Shape.CROSS_SPLIT),
        Spec("transition.blinds.horizontal", "Horizontal blinds", shape = Shape.BLINDS_HORIZONTAL, cells = 8f),
        Spec("transition.triangle", "Triangle reveal", shape = Shape.POLYGON, cells = 3f),
        Spec("transition.flip", "Card flip (2D)", motion = Motion.FLIP, visibility = Visibility.SMOOTH),
        Spec("transition.spin", "Spin", motion = Motion.SPIN, visibility = Visibility.SMOOTH),
        Spec("transition.push.diagonal", "Diagonal push", motion = Motion.DIAGONAL_PUSH),
        Spec("transition.crosszoom", "Cross zoom", motion = Motion.CROSS_ZOOM, visibility = Visibility.SMOOTH),
        Spec("transition.zoom.spin", "Zoom spin", motion = Motion.ZOOM_SPIN, visibility = Visibility.SMOOTH),
        Spec("transition.signal", "Digital signal", motion = Motion.JITTER, tintArgb = CYAN, tintAmount = 0.3f),
        Spec("transition.lensflare", "Lens flare", motion = Motion.ZOOM_PUNCH, visibility = Visibility.SMOOTH,
            tintArgb = 0xFFFFFFFFL, tintAmount = 0.6f),
    )

    private val byId = all.associateBy { it.typeId }

    fun specFor(typeId: String): Spec? = byId[typeId]

    fun isKnown(typeId: String): Boolean = byId.containsKey(typeId)

    /** True when [typeId] predates the catalog and keeps its hand-written renderer branches. */
    fun isLegacy(typeId: String): Boolean = typeId in LEGACY

    private val LEGACY = setOf(
        "transition.fade", "transition.dissolve", "transition.slide", "transition.zoom",
        "transition.wipe", "transition.blur", "transition.cinematic",
    )
}

/**
 * Pure coverage math of the transition shapes: [position] maps a layer-local point (x, y in
 * 0..1, y up) to its place on the wipe axis (0 is revealed first), [alpha] turns that into
 * coverage. The composition shader's `transitionShapeAlpha()` is the same formula.
 */
object TransitionShapes {

    /** Position (0..1) of (x, y) on the reveal axis of [shape]. */
    fun position(shape: TransitionCatalog.Shape, x: Double, y: Double, cells: Double, angleDeg: Double): Double {
        val cx = x - 0.5
        val cy = y - 0.5
        return when (shape) {
            TransitionCatalog.Shape.NONE -> 0.0
            TransitionCatalog.Shape.LINEAR -> {
                // Normalised so the farthest corner sits at 1 (the whole layer is revealed at 1).
                val a = Math.toRadians(angleDeg)
                val reach = 0.5 * (abs(cos(a)) + abs(sin(a)))
                (cx * cos(a) + cy * sin(a)) / max(reach, 1e-6) * 0.5 + 0.5
            }
            TransitionCatalog.Shape.CIRCLE -> sqrt(cx * cx + cy * cy) / 0.70710678
            TransitionCatalog.Shape.DIAMOND -> abs(cx) + abs(cy)
            TransitionCatalog.Shape.POLYGON -> {
                // Normalised so the FARTHEST of the layer's four corners sits at 1 for every side
                // count. The corners fall on different sector angles when the side count is odd
                // (a triangle: 45 and 15 degrees), so one fixed corner under-scaled the axis and
                // two corners of the layer were never covered before the window ended.
                val n = max(floor(cells + 0.5), 3.0)
                val sector = 2.0 * Math.PI / n
                val half = sector * 0.5
                fun along(cx0: Double, cy0: Double): Double {
                    val local = wrap(atan2(cy0, cx0) + half, sector) - half
                    return sqrt(cx0 * cx0 + cy0 * cy0) * cos(local) / cos(half)
                }
                val reach = listOf(0.5 to 0.5, -0.5 to 0.5, -0.5 to -0.5, 0.5 to -0.5)
                    .maxOf { (x0, y0) -> along(x0, y0) }
                    .coerceAtLeast(1e-6)
                along(cx, cy) / reach
            }
            TransitionCatalog.Shape.CLOCK -> {
                // Clockwise from twelve o'clock: atan2(x, y) is 0 at the top.
                val ang = atan2(cx, cy)
                wrap(ang + 2.0 * Math.PI, 2.0 * Math.PI) / (2.0 * Math.PI)
            }
            TransitionCatalog.Shape.SPIRAL -> {
                val ang = atan2(cy, cx) / (2.0 * Math.PI) + 0.5
                wrap(ang + sqrt(cx * cx + cy * cy) * 0.5, 1.0)
            }
            TransitionCatalog.Shape.CHECKERBOARD -> {
                val n = max(floor(cells + 0.5), 1.0)
                cellHash(floor(x * n), floor(y * n))
            }
            TransitionCatalog.Shape.BLINDS -> {
                val n = max(floor(cells + 0.5), 1.0)
                (x * n) % 1.0
            }
            TransitionCatalog.Shape.SHUTTER -> {
                val n = max(floor(cells + 0.5), 1.0)
                abs(((x * n) % 1.0) - 0.5) * 2.0
            }
            TransitionCatalog.Shape.GRID -> {
                val n = max(floor(cells + 0.5), 1.0)
                (floor(min(y, 0.999999) * n) * n + floor(min(x, 0.999999) * n)) / (n * n)
            }
            TransitionCatalog.Shape.CROSS_SPLIT -> max(abs(cx), abs(cy)) * 2.0
            TransitionCatalog.Shape.CENTER_SPLIT -> abs(cx) * 2.0
            TransitionCatalog.Shape.CHEVRON -> (cx + 0.6 * abs(cy) + 0.5) / 1.3
            TransitionCatalog.Shape.HEART -> {
                // Inside the classic implicit heart the reveal grows from the centre; outside it comes last.
                val hx = cx * 1.3
                val hy = -cy * 1.3 + 0.15
                val f = (hx * hx + hy * hy - 1.0).pow(3) - hx * hx * hy * hy * hy
                if (f <= 0.0) min(hx * hx + hy * hy, 1.0) else 1.0
            }
            TransitionCatalog.Shape.STAR -> {
                // Five-pointed star: the edge radius has five lobes (|cos(2.5 * angle)|).
                val ang = atan2(cy, cx) + Math.PI / 2
                val edge = 0.25 + 0.25 * abs(cos(2.5 * ang)).pow(1.2)
                min(sqrt(cx * cx + cy * cy) / (edge * 1.42), 1.0)
            }
            TransitionCatalog.Shape.HONEYCOMB -> {
                val n = max(floor(cells + 0.5), 1.0)
                val px = x * n
                val py = y * 1.1547 * n
                val fx = px - floor(px) - 0.5
                val fy = py - floor(py) - 0.5
                val qx = px + 0.5
                val qy = py + 0.5
                val gx = qx - floor(qx) - 0.5
                val gy = qy - floor(qy) - 0.5
                val cell = if (fx * fx + fy * fy < gx * gx + gy * gy) floor(px) to floor(py) else floor(qx) to floor(qy)
                cellHash(cell.first, cell.second)
            }
            TransitionCatalog.Shape.ELLIPSE -> sqrt(cx * cx + (cy * 1.6) * (cy * 1.6)) / 0.9434
            TransitionCatalog.Shape.DIAGONAL_STRIPES -> {
                val n = max(floor(cells + 0.5), 1.0)
                val d = ((x + y) * 0.5).coerceIn(0.0, 1.0) * n
                (floor(d) + (d - floor(d)) * 0.5) / n
            }
            TransitionCatalog.Shape.ZIGZAG -> {
                val zig = abs(((y * max(floor(cells + 0.5), 1.0)) % 1.0) - 0.5) * 2.0
                (x + (zig - 0.5) * 0.15).coerceIn(0.0, 1.0)
            }
            TransitionCatalog.Shape.SPLIT_VERTICAL -> abs(cy) * 2.0
            TransitionCatalog.Shape.BLINDS_HORIZONTAL -> {
                val n = max(floor(cells + 0.5), 1.0)
                (min(y, 0.999999) * n) % 1.0
            }
        }
    }

    /**
     * GLSL `mod(x, y)` (always in `[0, y)` for `y > 0`), NOT Kotlin's `%` (which keeps the sign of
     * `x`): the polygon sector angle is negative on the left half of the layer, and the CPU and the
     * shader must fold it the same way or preview and export show different shapes.
     */
    private fun wrap(x: Double, y: Double): Double = x - y * floor(x / y)

    /** The shader's cell hash (same constants as GLSL `fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453)`). */
    private fun cellHash(cx: Double, cy: Double): Double {
        val s = sin(cx * 12.9898 + cy * 78.233) * 43758.5453
        return s - floor(s)
    }

    /**
     * Coverage of (x, y) at [progress]: 1 = the layer shows. The incoming layer shows where the
     * reveal has passed ([outgoing] = false); the outgoing layer hides in the same direction.
     * [reverse] flips the axis (reveal from the edges toward the center).
     */
    fun alpha(
        shape: TransitionCatalog.Shape,
        x: Double,
        y: Double,
        progress: Double,
        outgoing: Boolean,
        feather: Double,
        cells: Double,
        angleDeg: Double,
        reverse: Boolean,
    ): Double {
        if (shape == TransitionCatalog.Shape.NONE) return 1.0
        // Clamp the constant-rounding of the shape formulas (a corner may compute 1 + 1e-9).
        var pos = position(shape, x, y, cells, angleDeg).coerceIn(0.0, 1.0)
        if (reverse) pos = 1.0 - pos
        // The edge spans p ± f (so a feather of 0 still resolves) and travels from -f to 1 + f:
        // progress 0 covers NOTHING — not even the reveal origin, where the feathered edge used to
        // sit half-covered (a faint dot / edge, or whole checkerboard cells whose hash is near 0,
        // on the first frame) — and progress 1 covers everything before the window ends.
        val f = max(feather, 0.001)
        val p = -f + progress.coerceIn(0.0, 1.0) * (1.0 + 2.0 * f)
        val a = 1.0 - smoothstep(p - f, p + f, pos)
        return if (outgoing) 1.0 - a else a
    }

    /** GLSL smoothstep(e0, e1, x). */
    private fun smoothstep(e0: Double, e1: Double, x: Double): Double {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }

    /** Peak-scaled tint strength at [progress]: a sine hump, 0 at both ends. */
    fun tintAmountAt(progress: Double, peak: Float): Double = sin(Math.PI * progress.coerceIn(0.0, 1.0)) * peak
}

/** Pure motion of a transition's clips at [progress] (0..1 over the transition window). */
object TransitionMotion {

    /** Offset in normalized canvas units, rotation in degrees, scale factor. */
    data class Resolved(
        val offsetX: Double = 0.0,
        val offsetY: Double = 0.0,
        val scale: Double = 1.0,
        val rotationDegrees: Double = 0.0,
        /** Horizontal squeeze of the layer (card flip): 1 = normal width. */
        val scaleX: Double = 1.0,
    )

    /** Motion -> resolver (progress 0..1, incoming?): one row per motion, like the effect families. */
    private val RESOLVERS: Map<TransitionCatalog.Motion, (Double, Boolean) -> Resolved> = mapOf(
        TransitionCatalog.Motion.NONE to { _, _ -> Resolved() },
        TransitionCatalog.Motion.SLIDE to { p, isIn ->
            Resolved(offsetX = if (isIn) 1.0 - p.coerceIn(0.0, 1.0) else 0.0 - p.coerceIn(0.0, 1.0))
        },
        TransitionCatalog.Motion.PUSH to { p, isIn ->
            Resolved(offsetX = if (isIn) 1.0 - MotionEasing.smooth(p) else 0.0 - MotionEasing.smooth(p))
        },
        TransitionCatalog.Motion.PUSH_UP to { p, isIn -> Resolved(offsetY = MotionEasing.smooth(p) - if (isIn) 1.0 else 0.0) },
        TransitionCatalog.Motion.PARALLAX to ::parallax,
        TransitionCatalog.Motion.WHIP to ::whip,
        TransitionCatalog.Motion.FAST_PAN to { p, isIn ->
            val s = MotionEasing.smooth(p)
            Resolved(
                offsetX = (if (isIn) 1.0 - s else 0.0 - s) * 1.5,
                scale = 1.0 + 0.05 * sin(Math.PI * p.coerceIn(0.0, 1.0)),
            )
        },
        TransitionCatalog.Motion.ROLL to ::roll,
        TransitionCatalog.Motion.ZOOM_THROUGH to { p, isIn ->
            if (isIn) Resolved(scale = 0.4 + 0.6 * MotionEasing.smooth(p)) else Resolved(scale = 1.0 + 1.2 * p.coerceIn(0.0, 1.0).pow(2))
        },
        TransitionCatalog.Motion.ZOOM_PUNCH to { p, _ ->
            Resolved(scale = 1.0 + 0.3 * sin(Math.PI * p.coerceIn(0.0, 1.0)))
        },
        TransitionCatalog.Motion.ZOOM_ROTATE to ::zoomRotate,
        TransitionCatalog.Motion.ZOOM_WHIP to { p, isIn ->
            val q = p.coerceIn(0.0, 1.0)
            if (isIn) Resolved(offsetX = (1.0 - q) * 0.8, scale = 0.8 + 0.2 * q)
            else Resolved(offsetX = -q * 0.8, scale = 1.0 + 0.2 * q)
        },
        TransitionCatalog.Motion.ZOOM_PULL to { p, isIn ->
            if (isIn) Resolved(scale = 1.5 - 0.5 * MotionEasing.smooth(p)) else Resolved(scale = 1.0 - 0.4 * MotionEasing.smooth(p))
        },
        TransitionCatalog.Motion.ZOOM_DYNAMIC to { p, isIn ->
            val q = p.coerceIn(0.0, 1.0)
            if (isIn) Resolved(scale = 0.3 + 0.7 * MotionEasing.backOut(q)) else Resolved(scale = 1.0 + 0.8 * q * q)
        },
        TransitionCatalog.Motion.JITTER to { p, _ -> jitter(p, 0.06, 0.0) },
        TransitionCatalog.Motion.SHAKE to { p, _ -> jitter(p, 0.025, 1.5) },
        TransitionCatalog.Motion.FLIP to ::flip,
        TransitionCatalog.Motion.SPIN to ::spin,
        TransitionCatalog.Motion.DIAGONAL_PUSH to { p, isIn ->
            val s = MotionEasing.smooth(p)
            Resolved(
                offsetX = (if (isIn) 1.0 - s else 0.0 - s) * 0.7,
                offsetY = (if (isIn) s - 1.0 else s) * 0.7,
            )
        },
        TransitionCatalog.Motion.CROSS_ZOOM to { p, isIn ->
            if (isIn) Resolved(scale = 1.3 - 0.3 * MotionEasing.smooth(p)) else Resolved(scale = 1.0 + 0.3 * MotionEasing.smooth(p))
        },
        TransitionCatalog.Motion.ZOOM_SPIN to ::zoomSpin,
    )

    init {
        val unresolved = TransitionCatalog.Motion.entries.filterNot { it in RESOLVERS }
        check(unresolved.isEmpty()) { "motions without a resolver: $unresolved" }
    }

    fun resolve(motion: TransitionCatalog.Motion, progress: Double, isIncoming: Boolean): Resolved =
        RESOLVERS.getValue(motion)(progress.coerceIn(0.0, 1.0), isIncoming)

    private fun parallax(p: Double, isIncoming: Boolean): Resolved =
        if (isIncoming) Resolved(offsetX = (1.0 - p) * 0.6, scale = 0.92 + 0.08 * p)
        else Resolved(offsetX = -p * 0.3, scale = 1.0 - 0.1 * p)


    private fun whip(p: Double, isIncoming: Boolean): Resolved {
        val fast = 1.0 - (1.0 - p.coerceIn(0.0, 1.0)) * (1.0 - p.coerceIn(0.0, 1.0))
        return Resolved(
            offsetX = (if (isIncoming) 1.0 - fast else 0.0 - fast) * 1.3,
            scale = 1.0 + 0.15 * sin(Math.PI * p),
        )
    }

    private fun roll(p: Double, isIncoming: Boolean): Resolved =
        if (isIncoming) Resolved(offsetX = 1.0 - p, rotationDegrees = -20.0 * (1.0 - p))
        else Resolved(offsetX = -p, rotationDegrees = 20.0 * p)

    private fun zoomRotate(p: Double, isIncoming: Boolean): Resolved {
        val s = MotionEasing.smooth(p)
        return if (isIncoming) Resolved(scale = 0.6 + 0.4 * s, rotationDegrees = -25.0 * (1.0 - s))
        else Resolved(scale = 1.0 + 0.3 * p, rotationDegrees = 20.0 * p)
    }

    // Card flip: the layer squeezes to zero width and opens again (a single-pass stand-in for a
    // 3D flip; the picture itself never shows its back).
    private fun flip(p: Double, isIncoming: Boolean): Resolved {
        val s = MotionEasing.smooth(p)
        val e = p * p
        return if (isIncoming) Resolved(scaleX = s.coerceAtLeast(0.02), scale = 1.0 + 0.08 * (1.0 - s))
        else Resolved(scaleX = (1.0 - e).coerceAtLeast(0.02), scale = 1.0 + 0.08 * e)
    }

    private fun spin(p: Double, isIncoming: Boolean): Resolved {
        val s = MotionEasing.smooth(p)
        return if (isIncoming) Resolved(scale = 0.6 + 0.4 * s, rotationDegrees = -180.0 * (1.0 - s))
        else Resolved(scale = 1.0 + 0.5 * p, rotationDegrees = 180.0 * p)
    }

    private fun zoomSpin(p: Double, isIncoming: Boolean): Resolved {
        val s = MotionEasing.smooth(p)
        return if (isIncoming) Resolved(scale = 0.5 + 0.5 * s, rotationDegrees = -45.0 * (1.0 - s))
        else Resolved(scale = 1.0 + 0.5 * p, rotationDegrees = 45.0 * p)
    }

    /** Pseudo-random per-frame offset (twelve steps across the transition), decaying with [twist] degrees. */
    private fun jitter(p: Double, amplitude: Double, twist: Double): Resolved {
        if (p >= 1.0) return Resolved()
        val frame = floor(p * 12.0)
        fun h(seed: Double): Double {
            val s = sin(frame * 12.9898 + seed * 78.233) * 43758.5453
            return s - floor(s)
        }
        val decay = 1.0 - p * 0.5
        return Resolved(
            offsetX = (h(1.0) - 0.5) * amplitude * decay,
            offsetY = (h(2.0) - 0.5) * amplitude * decay,
            rotationDegrees = (h(3.0) - 0.5) * twist,
        )
    }
}

/** Alpha curves of the incoming clip at (incoming) [progress]; the outgoing clip is 1 minus it. */
object TransitionVisibility {
    fun incoming(visibility: TransitionCatalog.Visibility, progress: Double): Double {
        val p = progress.coerceIn(0.0, 1.0)
        return when (visibility) {
            TransitionCatalog.Visibility.LINEAR -> p
            TransitionCatalog.Visibility.SMOOTH -> p * p * (3.0 - 2.0 * p)
            TransitionCatalog.Visibility.HALF_LIFTED -> 0.5 * p + 0.5 * (p * p * (3.0 - 2.0 * p))
            // Both clips dip toward 40 % mid-transition (whip / fast pan read as a cut through motion).
            TransitionCatalog.Visibility.DIP -> p * min(1.0, 0.4 + 0.6 * abs(2.0 * p - 1.0))
        }
    }
}

/** Easing curves shared by the transition motions. */
internal object MotionEasing {

    fun smooth(p: Double): Double {
        val x = p.coerceIn(0.0, 1.0)
        return x * x * (3.0 - 2.0 * x)
    }

    /** Back-out easing with a small overshoot past 1 before settling. */
    fun backOut(p: Double): Double {
        val c1 = 1.70158
        val c3 = c1 + 1.0
        val q = p - 1.0
        return 1.0 + c3 * q * q * q + c1 * q * q
    }
}
