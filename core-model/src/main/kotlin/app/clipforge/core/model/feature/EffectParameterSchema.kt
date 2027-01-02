package app.clipforge.core.model.feature

import app.clipforge.core.model.project.EffectInstance

/**
 * EffectParameterSchema: the ONE place an effect is DEFINED — type id, display
 * name, parameters (key/range/default), the panel group it belongs to and which export
 * backends can render it. Ids and serialized names of the original nine effects are UNCHANGED —
 * saved projects load exactly as before.
 *
 * Every effect added after the original nine exposes a parameter named "intensity" as its FIRST
 * parameter, so keyframing, the intensity slider and filter presets work for all of them through
 * the same code path. Effects that need more control (levels, curves, HSL, motion-blur angle, ...)
 * declare further parameters after it; each rides its own shader uniform (EffectShaders).
 */
object EffectParameterSchema {

    /** Panel groups, in display order. */
    enum class Category { ADJUST, COLOR, LIGHT, BLUR, STYLIZE, DISTORT, RETRO, LOOK }

    data class ParamSpec(
        val key: String,
        val displayName: String,
        val min: Double,
        val max: Double,
        val default: Double,
    )

    data class EffectSpec(
        val typeId: String,
        val displayName: String,
        val params: List<ParamSpec>,
        /** Which export backends can render this effect. */
        val backend: EffectCapabilities.BackendSupport,
        /** Panel group this effect is listed under. */
        val category: Category = Category.ADJUST,
    )

    private val intensity = ParamSpec("intensity", "Intensity", -1.0, 1.0, 0.0)
    private val intensity0to1 = intensity.copy(min = 0.0)
    private val lookIntensity = intensity.copy(min = 0.0, max = 1.0, default = 1.0)

    private val custom = EffectCapabilities.BackendSupport.TRANSFORMER_CUSTOM_SHADER
    private val native = EffectCapabilities.BackendSupport.TRANSFORMER_NATIVE

    /**
     * THE definition list. Adding an effect = one entry here + its renderer (+ a localized string
     * resource); registry/capabilities/panel follow.
     */
    val all: List<EffectSpec> = listOf(
        // ---- Color controls: stock Media3 effects on the Transformer path.
        EffectSpec("effect.brightness", "Brightness", listOf(intensity), native),
        EffectSpec("effect.contrast", "Contrast", listOf(intensity), native),
        EffectSpec("effect.saturation", "Saturation", listOf(intensity), native),
        EffectSpec("effect.temperature", "Temperature", listOf(intensity), native),
        EffectSpec("effect.tint", "Tint", listOf(intensity), native),
        // ---- Custom shader on both paths (CustomShaderEffect reuses the same EffectShaders GLSL
        // as the GL composition).
        EffectSpec("effect.blur", "Blur", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.sharpen", "Sharpen", listOf(intensity0to1), custom, Category.STYLIZE),
        // ClipForge 3.2 Phase 7: colour grading through an imported 3D LUT (the table is named in the
        // clip's extras under "lut"; the intensity is the dry / wet mix).
        EffectSpec("effect.lut", "LUT", listOf(intensity0to1), custom, Category.COLOR),
        EffectSpec(
            "effect.colorgrade", "Color grading", listOf(
                ParamSpec("shadows", "Shadows", -1.0, 1.0, 0.0),
                ParamSpec("highlights", "Highlights", -1.0, 1.0, 0.0),
            ),
            custom,
        ),
        EffectSpec("effect.vignette", "Vignette", listOf(intensity0to1), custom, Category.COLOR),

        // ---- Light adjustments.
        EffectSpec("effect.exposure", "Exposure", listOf(intensity), custom),
        EffectSpec("effect.gamma", "Gamma", listOf(intensity), custom),
        EffectSpec("effect.vibrance", "Vibrance", listOf(intensity), custom),
        EffectSpec("effect.clarity", "Clarity", listOf(intensity0to1), custom),

        // ---- Color transforms.
        EffectSpec("effect.hue", "Hue", listOf(intensity), custom, Category.COLOR),
        EffectSpec("effect.sepia", "Sepia", listOf(intensity0to1), custom, Category.COLOR),
        EffectSpec("effect.grayscale", "Grayscale", listOf(intensity0to1), custom, Category.COLOR),
        EffectSpec("effect.invert", "Invert", listOf(intensity0to1), custom, Category.COLOR),
        EffectSpec("effect.duotone", "Duotone", listOf(intensity0to1), custom, Category.COLOR),
        EffectSpec("effect.posterize", "Posterize", listOf(intensity0to1), custom, Category.COLOR),
        EffectSpec(
            "effect.threshold", "Threshold", listOf(intensity.copy(min = 0.0, default = 0.5)),
            custom, Category.COLOR,
        ),

        // ---- Texture and stylize (kernels sample the source around the pixel).
        EffectSpec("effect.glow", "Glow", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.grain", "Film grain", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.scanlines", "Scanlines", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.halftone", "Halftone", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.dither", "Dither", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.toon", "Toon", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.watercolor", "Watercolor", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.emboss", "Emboss", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.edges", "Edge detect", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.sketch", "Sketch", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.lightleak", "Light leak", listOf(intensity0to1), custom, Category.STYLIZE),

        // ---- Geometry (resample the source at displaced coordinates).
        EffectSpec("effect.pixelate", "Pixelate", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.fisheye", "Fisheye", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.bulge", "Bulge", listOf(intensity), custom, Category.DISTORT),
        EffectSpec("effect.swirl", "Swirl", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.wave", "Wave", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.kaleidoscope", "Kaleidoscope", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.mirror", "Mirror", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.chromatic", "Chromatic aberration", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.crt", "CRT", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.tiltshift", "Tilt-shift", listOf(intensity0to1), custom, Category.DISTORT),

        // ---- Cinematic looks: one-parameter color grades (full strength when added).
        EffectSpec("effect.look.tealorange", "Teal & Orange", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.cinematic", "Cinematic", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.vintage", "Vintage", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.noir", "Noir", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.retro", "Retro", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.instant", "Instant film", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.goldenhour", "Golden hour", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.arctic", "Arctic", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.bleach", "Bleach bypass", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.crossprocess", "Cross process", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.filmemulation", "Film emulation", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.portra", "Portrait film", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.polaroid", "Polaroid", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.lomo", "Lomo", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.pastel", "Pastel", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.cyberpunk", "Cyberpunk", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.moonlight", "Moonlight", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.sunset", "Sunset", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.velvet", "Velvet", listOf(lookIntensity), custom, Category.LOOK),
        EffectSpec("effect.look.antique", "Antique", listOf(lookIntensity), custom, Category.LOOK),

        // ---- Multi-parameter color grading (2026-12-31): intensity first, then the controls.
        EffectSpec(
            "effect.levels", "Levels", listOf(
                intensity0to1, ParamSpec("black", "Black point", 0.0, 0.5, 0.0),
                ParamSpec("white", "White point", 0.5, 1.0, 1.0), ParamSpec("gamma", "Gamma", 0.2, 3.0, 1.0),
            ), custom, Category.COLOR,
        ),
        EffectSpec(
            "effect.curves.master", "Master curves", listOf(
                intensity0to1, ParamSpec("lift", "Lift", -1.0, 1.0, 0.0),
                ParamSpec("gamma", "Gamma", 0.2, 3.0, 1.0), ParamSpec("gain", "Gain", -1.0, 1.0, 0.0),
            ), custom, Category.COLOR,
        ),
        EffectSpec(
            "effect.curves.rgb", "RGB curves", listOf(
                intensity0to1,
                ParamSpec("liftR", "Red lift", -1.0, 1.0, 0.0), ParamSpec("gainR", "Red gain", -1.0, 1.0, 0.0),
                ParamSpec("liftG", "Green lift", -1.0, 1.0, 0.0), ParamSpec("gainG", "Green gain", -1.0, 1.0, 0.0),
                ParamSpec("liftB", "Blue lift", -1.0, 1.0, 0.0), ParamSpec("gainB", "Blue gain", -1.0, 1.0, 0.0),
            ), custom, Category.COLOR,
        ),
        EffectSpec(
            "effect.whitebalance", "White balance", listOf(
                intensity0to1, ParamSpec("temperature", "Temperature", -1.0, 1.0, 0.0),
                ParamSpec("tint", "Tint", -1.0, 1.0, 0.0),
            ), custom, Category.COLOR,
        ),
        EffectSpec(
            "effect.colorbalance", "Color balance", listOf(
                intensity0to1, ParamSpec("red", "Red", -1.0, 1.0, 0.0),
                ParamSpec("green", "Green", -1.0, 1.0, 0.0), ParamSpec("blue", "Blue", -1.0, 1.0, 0.0),
            ), custom, Category.COLOR,
        ),
        EffectSpec(
            "effect.splittone", "Split toning", listOf(
                intensity0to1, ParamSpec("shadowHue", "Shadow hue", 0.0, 1.0, 0.6),
                ParamSpec("highlightHue", "Highlight hue", 0.0, 1.0, 0.08),
                ParamSpec("balance", "Balance", -1.0, 1.0, 0.0),
            ), custom, Category.COLOR,
        ),
        EffectSpec(
            "effect.selectivecolor", "Selective color", listOf(
                intensity0to1, ParamSpec("hue", "Hue", 0.0, 1.0, 0.0),
                ParamSpec("range", "Range", 0.02, 0.5, 0.12),
                ParamSpec("saturation", "Saturation", -1.0, 1.0, -0.5),
                ParamSpec("lightness", "Lightness", -1.0, 1.0, 0.0),
            ), custom, Category.COLOR,
        ),
        EffectSpec(
            "effect.hsl", "HSL channels", listOf(
                intensity0to1,
                ParamSpec("reds", "Reds", -1.0, 1.0, 0.0), ParamSpec("yellows", "Yellows", -1.0, 1.0, 0.0),
                ParamSpec("greens", "Greens", -1.0, 1.0, 0.0), ParamSpec("cyans", "Cyans", -1.0, 1.0, 0.0),
                ParamSpec("blues", "Blues", -1.0, 1.0, 0.0), ParamSpec("magentas", "Magentas", -1.0, 1.0, 0.0),
            ), custom, Category.COLOR,
        ),
        EffectSpec(
            "effect.colorisolation", "Color isolation", listOf(
                intensity0to1, ParamSpec("hue", "Hue", 0.0, 1.0, 0.33),
                ParamSpec("range", "Range", 0.02, 0.5, 0.1),
            ), custom, Category.COLOR,
        ),
        EffectSpec(
            "effect.colorreplace", "Color replace", listOf(
                intensity0to1, ParamSpec("hue", "Hue", 0.0, 1.0, 0.0),
                ParamSpec("targetHue", "Target hue", 0.0, 1.0, 0.6),
                ParamSpec("range", "Range", 0.02, 0.5, 0.1),
            ), custom, Category.COLOR,
        ),

        // ---- Light (2026-12-31).
        EffectSpec("effect.glow.soft", "Soft glow", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.glow.neon", "Neon glow", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.bloom", "Bloom", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.lensflare", "Lens flare (approx.)", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.lightrays", "Light rays (approx.)", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.godrays", "God rays (approx.)", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.glare", "Glare", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.highlights", "Highlight recovery", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.shadows", "Shadow recovery", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.flare.anamorphic", "Anamorphic flare", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.streaks", "Light streaks", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.flash", "Flash", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.flicker", "Flicker", listOf(intensity0to1), custom, Category.LIGHT),
        EffectSpec("effect.strobe", "Strobe", listOf(intensity0to1), custom, Category.LIGHT),

        // ---- Blur family (2026-12-31).
        EffectSpec("effect.blur.gaussian", "Gaussian blur", listOf(intensity0to1), custom, Category.BLUR),
        EffectSpec("effect.blur.box", "Box blur", listOf(intensity0to1), custom, Category.BLUR),
        EffectSpec("effect.blur.radial", "Radial blur", listOf(intensity0to1), custom, Category.BLUR),
        EffectSpec("effect.blur.zoom", "Zoom blur", listOf(intensity0to1), custom, Category.BLUR),
        EffectSpec("effect.blur.lens", "Lens blur (approx.)", listOf(intensity0to1), custom, Category.BLUR),
        EffectSpec("effect.blur.bokeh", "Bokeh blur (approx.)", listOf(intensity0to1), custom, Category.BLUR),
        EffectSpec("effect.blur.surface", "Surface blur", listOf(intensity0to1), custom, Category.BLUR),
        EffectSpec("effect.blur.edgepreserve", "Edge-preserving blur", listOf(intensity0to1), custom, Category.BLUR),
        EffectSpec("effect.blur.variable", "Variable blur", listOf(intensity0to1), custom, Category.BLUR),
        EffectSpec("effect.blur.depth", "Depth-style blur", listOf(intensity0to1), custom, Category.BLUR),
        EffectSpec(
            "effect.blur.motion", "Motion blur", listOf(
                intensity0to1, ParamSpec("angle", "Angle", -180.0, 180.0, 0.0),
            ), custom, Category.BLUR,
        ),
        EffectSpec(
            "effect.blur.directional", "Directional blur", listOf(
                intensity0to1, ParamSpec("angle", "Angle", -180.0, 180.0, 0.0),
            ), custom, Category.BLUR,
        ),

        // ---- Distortion (2026-12-31). Lens distortion is signed: barrel < 0, pincushion > 0.
        EffectSpec("effect.distort.lens", "Lens distortion", listOf(intensity), custom, Category.DISTORT),
        EffectSpec("effect.distort.barrel", "Barrel distortion", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.distort.pincushion", "Pincushion distortion", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.distort.stretch", "Stretch", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.distort.squeeze", "Squeeze", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.distort.ripple", "Ripple", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.distort.liquid", "Liquid distortion", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.distort.heat", "Heat distortion", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.distort.turbulence", "Turbulence", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.distort.wave", "Wave distortion", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.distort.prism", "Prism", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.distort.optical", "Optical distortion", listOf(intensity0to1), custom, Category.DISTORT),
        EffectSpec("effect.distort.rolling", "Rolling shutter", listOf(intensity0to1), custom, Category.DISTORT),

        // ---- Retro: VHS, tape and film (2026-12-31).
        EffectSpec("effect.vhs", "VHS", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.tapenoise", "Tape noise", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.filmdamage", "Film damage", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.filmscratch", "Film scratches", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.filmdust", "Film dust", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.filmweave", "Film gate weave", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.filmjitter", "Film jitter", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.filmburn", "Film burn (approx.)", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.analognoise", "Analog noise", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.colorbleed", "Color bleeding", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.tapetracking", "Tape tracking", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.interference", "Signal interference", listOf(intensity0to1), custom, Category.RETRO),
        EffectSpec("effect.retrocam", "Retro camera", listOf(intensity0to1), custom, Category.RETRO),

        // ---- Stylize additions and image styles (2026-12-31).
        EffectSpec("effect.radiallight", "Radial light", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.star", "Star filter", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.kaleidoscope.advanced", "Kaleidoscope advanced", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.reflection", "Reflection", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.shadow", "Inner shadow", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.extrude", "Fake 3D extrusion", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.outlineglow", "Glow outline", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.edgeglow", "Edge glow", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.halation", "Color halation", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.chromaticbloom", "Chromatic bloom", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.oilpainting", "Oil painting", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.pencil", "Pencil drawing", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.comic", "Comic book", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.hdr", "HDR style", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.matte", "Matte style", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.softfocus", "Soft focus", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.dreamy", "Dreamy glow", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.posterart", "Poster art", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.halftoneadvanced", "Halftone advanced", listOf(intensity0to1), custom, Category.STYLIZE),

        // ---- Stylize additions, part 2 (2026-12-31, second extension).
        EffectSpec("effect.style.charcoal", "Charcoal", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.crosshatch", "Crosshatch", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.frost", "Frosted glass", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.glass", "Glass refraction", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.nightvision", "Night vision", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.thermal", "Thermal", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.infrared", "Infrared", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.xray", "X-ray", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.interlace", "Interlace", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.cinemabars", "Cinema bars", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec(
            "effect.style.frame", "Color frame", listOf(
                intensity0to1.copy(max = 0.25, displayName = "Thickness"),
                ParamSpec("red", "Red", 0.0, 1.0, 1.0), ParamSpec("green", "Green", 0.0, 1.0, 1.0),
                ParamSpec("blue", "Blue", 0.0, 1.0, 1.0),
            ), custom, Category.STYLIZE,
        ),
        EffectSpec("effect.style.mirror4", "Four-way mirror", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.mosaic", "Hex mosaic", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.rainbow", "Rainbow cycle", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec(
            "effect.style.colorize", "Colorize", listOf(
                intensity0to1, ParamSpec("hue", "Hue", 0.0, 1.0, 0.58),
            ), custom, Category.STYLIZE,
        ),
        EffectSpec(
            "effect.style.duotoneadvanced", "Duotone advanced", listOf(
                intensity0to1, ParamSpec("shadowHue", "Shadow hue", 0.0, 1.0, 0.6),
                ParamSpec("highlightHue", "Highlight hue", 0.0, 1.0, 0.1),
            ), custom, Category.STYLIZE,
        ),
        EffectSpec(
            "effect.style.vignetteadvanced", "Vignette advanced", listOf(
                intensity0to1, ParamSpec("softness", "Softness", 0.0, 1.0, 0.5),
                ParamSpec("roundness", "Roundness", 0.0, 1.0, 1.0),
            ), custom, Category.STYLIZE),
        EffectSpec(
            "effect.style.unsharp", "Unsharp mask", listOf(
                intensity0to1.copy(max = 3.0, displayName = "Amount"),
                ParamSpec("radius", "Radius", 0.5, 8.0, 2.0),
            ), custom, Category.STYLIZE,
        ),
        EffectSpec(
            "effect.style.glitch", "Digital glitch", listOf(
                intensity0to1, ParamSpec("blocks", "Blocks", 2.0, 24.0, 8.0),
            ), custom, Category.STYLIZE,
        ),
        EffectSpec("effect.style.spinblur", "Spin blur", listOf(intensity0to1), custom, Category.STYLIZE),
        EffectSpec("effect.style.huecycle", "Hue cycle", listOf(intensity0to1), custom, Category.STYLIZE),
    )


    private val byId = all.associateBy { it.typeId }

    fun specFor(typeId: String): EffectSpec? = byId[typeId]

    fun isKnown(typeId: String): Boolean = byId.containsKey(typeId)

    /** Panel group of a known effect, or null. */
    fun categoryOf(typeId: String): Category? = byId[typeId]?.category

    /** Every effect listed under [category], in definition order. */
    fun inCategory(category: Category): List<EffectSpec> = all.filter { it.category == category }

    /** Default parameter map for a new instance of [typeId]. */
    fun defaultsFor(typeId: String): Map<String, Double> =
        byId[typeId]?.params?.associate { it.key to it.default } ?: emptyMap()

    /**
     * One parameter of [effect], validated against the schema: a non-finite value (NaN or
     * Infinity from a lenient or hand-edited project file) gives the schema default, a finite
     * value outside the parameter's range is clamped to it. An ABSENT parameter stays null (the
     * callers apply their own default); a parameter the schema does not know is returned as it
     * is when finite, null otherwise.
     */
    fun paramOf(effect: EffectInstance, key: String): Double? {
        val value = effect.parameters[key] ?: return null
        val spec = byId[effect.typeId]?.params?.firstOrNull { it.key == key }
            ?: return value.takeIf { it.isFinite() }
        return app.clipforge.core.model.rendering.SettingNumbers.finite(value, spec.default, spec.min..spec.max)
    }

    /**
     * The normalized intensity of [effect]: "intensity" first, legacy "amount" as fallback, 0 when
     * absent. All engines must resolve through this so preview and export agree by construction.
     * Validated by [paramOf] — never NaN, always inside the parameter's range.
     */
    fun intensityOf(effect: EffectInstance): Double =
        paramOf(effect, "intensity") ?: paramOf(effect, "amount") ?: 0.0

    /** Every effect rendered through the EffectShaders GLSL (identical on the preview and export paths). */
    val shaderTypeIds: Set<String> =
        all.filter { it.backend == EffectCapabilities.BackendSupport.TRANSFORMER_CUSTOM_SHADER }
            .mapTo(LinkedHashSet()) { it.typeId }

    /** Every effect that a stock Media3 Transformer effect renders on the export path. */
    val transformerNativeTypeIds: Set<String> =
        all.filter { it.backend == EffectCapabilities.BackendSupport.TRANSFORMER_NATIVE }
            .mapTo(LinkedHashSet()) { it.typeId }

    /**
     * Effects with an exact CPU twin in app.clipforge.core.model.effects.EffectPixelMath: the
     * single-intensity color remaps and the looks. Kernel effects (neighbors), geometry effects
     * (resampling), position-dependent effects (vignette, grain, scanlines) and colorgrade (its
     * own two-parameter body) have no twin.
     */
    val pointColorTypeIds: Set<String> = setOf(
        "effect.exposure", "effect.gamma", "effect.vibrance",
        "effect.hue", "effect.sepia", "effect.grayscale", "effect.invert", "effect.duotone",
        "effect.posterize", "effect.threshold",
        "effect.toon",
        "effect.look.tealorange", "effect.look.cinematic", "effect.look.vintage", "effect.look.noir",
        "effect.look.retro", "effect.look.instant", "effect.look.goldenhour", "effect.look.arctic",
        "effect.look.bleach", "effect.look.crossprocess",
        "effect.look.filmemulation", "effect.look.portra",
        "effect.look.polaroid", "effect.look.lomo", "effect.look.pastel", "effect.look.cyberpunk",
        "effect.look.moonlight", "effect.look.sunset", "effect.look.velvet", "effect.look.antique",
        "effect.levels", "effect.curves.master", "effect.curves.rgb", "effect.whitebalance",
        "effect.colorbalance", "effect.splittone", "effect.selectivecolor", "effect.hsl",
        "effect.colorisolation", "effect.colorreplace",
    )

    /** Shader effects without a CPU twin (everything renderable that is not in [pointColorTypeIds]). */
    val noCpuTwinTypeIds: Set<String> = shaderTypeIds - pointColorTypeIds
}
