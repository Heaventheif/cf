package app.clipforge.media.effects

// One function per effect by design (ARCH-22): the object is a registry, not a god object.
@Suppress("TooManyFunctions")
internal object EffectExtraShaders {

    /** Body generators by type id (stylize additions, part 2). */
    val bodies: Map<String, (EffectShaderCatalog.EffectGlsl) -> String> = mapOf(
        "effect.style.charcoal" to ::charcoal,
        "effect.style.crosshatch" to ::crosshatch,
        "effect.style.frost" to ::frost,
        "effect.style.glass" to ::glass,
        "effect.style.nightvision" to ::nightVision,
        "effect.style.thermal" to ::thermal,
        "effect.style.infrared" to ::infrared,
        "effect.style.xray" to ::xray,
        "effect.style.interlace" to ::interlace,
        "effect.style.cinemabars" to ::cinemaBars,
        "effect.style.frame" to ::colorFrame,
        "effect.style.mirror4" to ::mirror4,
        "effect.style.mosaic" to ::hexMosaic,
        "effect.style.rainbow" to ::rainbow,
        "effect.style.huecycle" to ::hueCycle,
        "effect.style.colorize" to ::colorize,
        "effect.style.duotoneadvanced" to ::duotoneAdvanced,
        "effect.style.vignetteadvanced" to ::vignetteAdvanced,
        "effect.style.unsharp" to ::unsharp,
        "effect.style.glitch" to ::glitch,
        "effect.style.spinblur" to ::spinBlur,
    )

    /** GLSL that defines `float e` (0..1): the Sobel edge magnitude of the luma around the pixel. */
    private fun sobel(gain: String): String = """
        float l00 = epLuma(epSample(uv, vec2(-1.0, 1.0)));
        float l01 = epLuma(epSample(uv, vec2(0.0, 1.0)));
        float l02 = epLuma(epSample(uv, vec2(1.0, 1.0)));
        float l10 = epLuma(epSample(uv, vec2(-1.0, 0.0)));
        float l12 = epLuma(epSample(uv, vec2(1.0, 0.0)));
        float l20 = epLuma(epSample(uv, vec2(-1.0, -1.0)));
        float l21 = epLuma(epSample(uv, vec2(0.0, -1.0)));
        float l22 = epLuma(epSample(uv, vec2(1.0, -1.0)));
        float gx = (l02 + 2.0 * l12 + l22) - (l00 + 2.0 * l10 + l20);
        float gy = (l20 + 2.0 * l21 + l22) - (l00 + 2.0 * l01 + l02);
        float e = clamp(length(vec2(gx, gy)) * ($gain), 0.0, 1.0);
    """

    private fun charcoal(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        ${sobel("1.0 + 3.0 * k")}
        float l = epLuma(color);
        vec3 outc = vec3(0.93 - 0.45 * (1.0 - l) * k - 0.85 * e * min(1.0, k * 2.0));
        outc += (epHash(floor(gl_FragCoord.xy * 0.7)) - 0.5) * 0.10 * k;
        color = mix(color, clamp(outc, 0.0, 1.0), min(1.0, k * 2.0));
        """,
    )

    private fun crosshatch(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float l = epLuma(color);
        float h1 = smoothstep(0.35, 0.65, abs(fract((gl_FragCoord.x + gl_FragCoord.y) / 6.0) - 0.5) * 2.0);
        float h2 = smoothstep(0.35, 0.65, abs(fract((gl_FragCoord.x - gl_FragCoord.y) / 6.0) - 0.5) * 2.0);
        float dark = 1.0 - l;
        float ink = dark > 0.66 ? min(h1, h2) : (dark > 0.33 ? h1 : 1.0);
        color = mix(color, vec3(ink * (0.55 + 0.45 * l)), min(1.0, k * 2.0));
        """,
    )

    private fun frost(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        vec2 cell = floor(gl_FragCoord.xy * 0.5);
        vec2 jit = (vec2(epHash(cell), epHash(cell + 7.0)) - 0.5) * (2.0 + 10.0 * k);
        vec3 acc = color;
        float rad = 2.0 + 8.0 * k;
        for (int i = 0; i < 8; i++) {
            float a = 6.2831853 * float(i) / 8.0;
            acc += epSample(uv, jit + vec2(cos(a), sin(a)) * rad);
        }
        vec3 blurred = acc / 9.0;
        color = mix(color, clamp(blurred * 1.03 + 0.02, 0.0, 1.0), min(1.0, k * 2.0));
        """,
    )

    private fun glass(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        vec2 n = vec2(epFbm(vUV * 6.0), epFbm(vUV * 6.0 + 3.1)) - 0.5;
        vec2 off = n * 0.06 * k;
        vec3 refr = texture(uTexture, epCropUv(clamp(vUV + off, 0.0, 1.0))).rgb;
        refr.r = texture(uTexture, epCropUv(clamp(vUV + off * 1.12, 0.0, 1.0))).r;
        refr.b = texture(uTexture, epCropUv(clamp(vUV + off * 0.88, 0.0, 1.0))).b;
        color = mix(color, refr, min(1.0, k * 2.0));
        """,
    )

    private fun nightVision(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        vec2 p = (vUV - 0.5) * 2.0;
        float l = epLuma(color);
        float v = clamp((l - 0.5) * (1.0 + 1.2 * k) + 0.5 + 0.10 * k, 0.0, 1.0);
        vec3 nv = vec3(v * 0.15, v, v * 0.25);
        nv += (epHash3(vec3(floor(gl_FragCoord.xy), floor(uClipTime * 24.0))) - 0.5) * 0.18 * k;
        nv *= 1.0 - 0.55 * k * dot(p, p);
        color = mix(color, clamp(nv, 0.0, 1.0), min(1.0, k * 2.0));
        """,
    )

    private fun thermal(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float l = clamp(epLuma(color) * (1.0 + 0.2 * k), 0.0, 1.0);
        vec3 th;
        if (l < 0.25) th = mix(vec3(0.0, 0.0, 0.5), vec3(0.6, 0.0, 0.9), l / 0.25);
        else if (l < 0.5) th = mix(vec3(0.6, 0.0, 0.9), vec3(1.0, 0.2, 0.1), (l - 0.25) / 0.25);
        else if (l < 0.75) th = mix(vec3(1.0, 0.2, 0.1), vec3(1.0, 0.9, 0.1), (l - 0.5) / 0.25);
        else th = mix(vec3(1.0, 0.9, 0.1), vec3(1.0), (l - 0.75) / 0.25);
        color = mix(color, th, min(1.0, k * 2.0));
        """,
    )

    private fun infrared(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float l = epLuma(color);
        vec3 ir = vec3(clamp(l * 1.25 + 0.15, 0.0, 1.0), color.b, color.g * 0.8);
        ir = clamp(ir * vec3(1.05, 0.92, 1.0), 0.0, 1.0);
        color = mix(color, ir, min(1.0, k * 2.0));
        """,
    )

    private fun xray(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float l = epLuma(color);
        vec3 x = vec3(1.0 - pow(clamp(l, 0.0, 1.0), 0.7)) * vec3(0.72, 0.88, 1.0);
        color = mix(color, clamp(x, 0.0, 1.0), min(1.0, k * 2.0));
        """,
    )

    private fun interlace(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float line = mod(floor(gl_FragCoord.y), 2.0);
        vec3 c = color * (1.0 - 0.35 * k * line);
        c.r = texture(uTexture, epCropUv(clamp(vUV + vec2(0.003 * k, 0.0), 0.0, 1.0))).r;
        color = mix(color, c, min(1.0, k * 2.0));
        """,
    )

    private fun cinemaBars(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float bar = 0.25 * clamp(${g.u}, 0.0, 1.0);
        if (vUV.y < bar || vUV.y > 1.0 - bar) color = vec3(0.0);
        """,
    )

    private fun colorFrame(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float t = clamp(${g.u}, 0.0, 0.25);
        if (t > 0.0 && (vUV.x < t || vUV.x > 1.0 - t || vUV.y < t || vUV.y > 1.0 - t)) {
            color = vec3(${g.p("red")}, ${g.p("green")}, ${g.p("blue")});
        }
        """,
    )

    private fun mirror4(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        vec2 sv = abs(vUV * 2.0 - 1.0);
        vec3 m = texture(uTexture, epCropUv(clamp(sv, 0.0, 1.0))).rgb;
        color = mix(color, m, min(1.0, k * 2.0));
        """,
    )

    private fun hexMosaic(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float n = 6.0 + 24.0 * k;
        vec2 p = vUV * vec2(1.0, 1.1547) * n;
        vec2 f = fract(p) - 0.5;
        vec2 f2 = fract(p + 0.5) - 0.5;
        float c1 = dot(f, f);
        float c2 = dot(f2, f2);
        vec2 cell = c1 < c2 ? floor(p) : floor(p + 0.5);
        vec2 centre = (cell + 0.5) / vec2(1.0, 1.1547) / n;
        vec3 m = texture(uTexture, epCropUv(clamp(centre, 0.0, 1.0))).rgb;
        color = mix(color, m, min(1.0, k * 3.0));
        """,
    )

    private fun rainbow(g: EffectShaderCatalog.EffectGlsl): String = hueShift(g, "dot(vUV, vec2(0.7, 0.5)) + uClipTime * 0.12")

    private fun hueCycle(g: EffectShaderCatalog.EffectGlsl): String = hueShift(g, "uClipTime * 0.2")

    private fun hueShift(g: EffectShaderCatalog.EffectGlsl, phase: String): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        vec3 hsv = epHsv(color);
        hsv.x = fract(hsv.x + ($phase) * k);
        color = mix(color, epRgb(hsv), min(1.0, k * 2.0));
        """,
    )

    private fun colorize(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float l = epLuma(color);
        vec3 tint = epRgb(vec3(${g.p("hue")}, 1.0, 1.0));
        color = mix(color, tint * l, min(1.0, k * 2.0));
        """,
    )

    private fun duotoneAdvanced(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float l = epLuma(color);
        vec3 a = epRgb(vec3(${g.p("shadowHue")}, 0.8, 0.5));
        vec3 b = epRgb(vec3(${g.p("highlightHue")}, 0.7, 1.0));
        color = mix(color, mix(a, b, l), min(1.0, k * 2.0));
        """,
    )

    private fun vignetteAdvanced(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float soft = clamp(${g.p("softness")}, 0.0, 1.0);
        float roundness = clamp(${g.p("roundness")}, 0.0, 1.0);
        vec2 p = abs((vUV - 0.5) * 2.0);
        float m = 2.0 + 6.0 * (1.0 - roundness);
        // Superellipse radius: 2 = ellipse, higher = rectangle.
        float d = clamp(pow(pow(p.x, m) + pow(p.y, m), 1.0 / m) / 1.2, 0.0, 1.0);
        float f = smoothstep(1.0 - soft * 0.8 - 0.05, 1.0, d);
        color *= 1.0 - f * k;
        """,
    )

    private fun unsharp(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float amount = clamp(${g.u}, 0.0, 3.0);
        vec2 t = uTexelStep * ${g.p("radius")};
        vec3 bl = (color
            + epSample(uv, vec2(t.x, 0.0)) + epSample(uv, vec2(-t.x, 0.0))
            + epSample(uv, vec2(0.0, t.y)) + epSample(uv, vec2(0.0, -t.y))
            + epSample(uv, t) + epSample(uv, -t)
            + epSample(uv, vec2(t.x, -t.y)) + epSample(uv, vec2(-t.x, t.y))) / 9.0;
        color = color + (color - bl) * amount;
        """,
    )

    private fun glitch(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float rows = clamp(${g.p("blocks")}, 2.0, 24.0);
        float t = floor(uClipTime * 8.0);
        float row = floor(vUV.y * rows);
        vec2 sv = vUV;
        if (epHash(vec2(row, t)) > 1.0 - 0.35 * k) {
            sv.x += (epHash(vec2(row, t + 1.0)) - 0.5) * 0.2 * k;
        }
        vec3 gcol = texture(uTexture, epCropUv(clamp(sv, 0.0, 1.0))).rgb;
        gcol.r = texture(uTexture, epCropUv(clamp(sv + vec2(0.01 * k, 0.0), 0.0, 1.0))).r;
        gcol.b = texture(uTexture, epCropUv(clamp(sv - vec2(0.01 * k, 0.0), 0.0, 1.0))).b;
        float blk = epHash(floor(vUV * rows) + t);
        if (blk > 1.0 - 0.04 * k) gcol = mix(gcol, vec3(epHash(floor(vUV * rows) + t + 3.0)), 0.8);
        color = mix(color, gcol, min(1.0, k * 2.0));
        """,
    )

    private fun spinBlur(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        vec2 p = (vUV - 0.5) * 2.0;
        float r = length(p);
        float a0 = atan(p.y, p.x);
        float amt = k * 0.35 * r;
        vec3 acc = color;
        for (int i = 0; i < 12; i++) {
            float a = a0 + (float(i) / 11.0 - 0.5) * 2.0 * amt;
            vec2 q = vec2(cos(a), sin(a)) * r;
            acc += texture(uTexture, epCropUv(clamp(0.5 + q * 0.5, 0.0, 1.0))).rgb;
        }
        color = mix(color, acc / 13.0, min(1.0, k * 2.0));
        """,
    )
}
