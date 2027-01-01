package app.clipforge.media.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.effects.EffectMath

/**
 * EffectShaders (P4-3 / plan §4.3): translates an effect chain into ONE GLSL fragment-shader
 * body + uniform values, mirroring EffectMath formula-for- formula (single source of truth —
 * the exact same normalized parameter space, so CPU reference pixels in EffectMathTest and GPU
 * output agree by construction).
 */
object EffectShaders {

    /** Uniform name + float value for one effect chain. */
    data class Uniform(val name: String, val value: Float)

    /** Generated GLSL for a chain: declarations + body + uniforms. */
    data class GeneratedShader(val declarations: String, val body: String, val uniforms: List<Uniform>)

    /** GLSL helper every kernel needs (texel step of the source texture). */
    const val TEXEL_DECL = "uniform vec2 uTexelStep;"

    /** The 3D LUT sampler and its grid size (0 = no table bound). */
    const val LUT_DECL = "uniform highp sampler3D uLut;\n    uniform float uLutSize;"

    /**
     * Generates the effect chain for [effects]. Empty chain → empty body (the renderer skips the
     * whole block — no cost when no effects).
     */
    fun generate(effects: List<EffectInstance>): GeneratedShader {
        // Shared declarations are de-duplicated: two effects that both need
        // uTexelStep (blur + sharpen) must not redeclare it (GLSL error).
        val declSet = LinkedHashSet<String>()
        val body = StringBuilder()
        val uniforms = mutableListOf<Uniform>()

        effects
            .filter { it.enabled }
            .forEachIndexed { i, effect ->
                // Unified parameter key: the schema resolves "intensity" with the legacy "amount" as read-only
                // fallback.
                val intensity = EffectParameterSchema.intensityOf(effect)
                val uName = "uEff$i"
                uniforms += Uniform(uName, intensity.toFloat())
                when (effect.typeId) {
                    "effect.brightness" -> {
                        body.append("color = vec3(color.r + $uName, color.g + $uName, color.b + $uName);\n")
                    }
                    "effect.contrast" -> {
                        body.append("color = (color - 0.5) * (1.0 + $uName) + 0.5;\n")
                    }
                    "effect.saturation" -> {
                        body.append(
                            """
                            {
                                float lum = dot(color, vec3(0.2126, 0.7152, 0.0722));
                                float s = max(0.0, 1.0 + $uName);
                                color = vec3(lum) + (color - vec3(lum)) * s;
                            }
                            """.trimIndent() + "\n",
                        )
                    }
                    "effect.temperature" -> {
                        body.append("color.r += $uName * 0.1; color.b -= $uName * 0.1;\n")
                    }
                    "effect.tint" -> {
                        body.append(
                            "color.r += $uName * 0.05; color.g -= $uName * 0.1; color.b += $uName * 0.05;\n",
                        )
                    }
                    "effect.vignette" -> {
                        body.append(
                            """
                            {
                                // LAYER-LOCAL center (vUV), like masks and wipes — vCanvas made
                                // the falloff orbit the CANVAS center, mis-centering vignettes
                                // on PiP/moved clips.
                                float d = length(vUV - vec2(0.5)) / 0.7071;
                                float falloff = clamp($uName, 0.0, 1.0) * 3.0;
                                color *= exp(-falloff * d * d);
                            }
                            """.trimIndent() + "\n",
                        )
                    }
                    "effect.colorgrade" -> {
                        val shadows = EffectParameterSchema.paramOf(effect, "shadows")
                            ?: EffectParameterSchema.specFor(effect.typeId)?.params
                                ?.firstOrNull { it.key == "shadows" }?.default ?: 0.0
                        val highlights = EffectParameterSchema.paramOf(effect, "highlights")
                            ?: EffectParameterSchema.specFor(effect.typeId)?.params
                                ?.firstOrNull { it.key == "highlights" }?.default ?: 0.0
                        val uS = "uEff${i}s"
                        val uH = "uEff${i}h"
                        uniforms += Uniform(uS, shadows.toFloat())
                        uniforms += Uniform(uH, highlights.toFloat())
                        body.append(
                            """
                            {
                                float lum = dot(color, vec3(0.2126, 0.7152, 0.0722));
                                float offset = $uS * 0.25 * (1.0 - lum) + $uH * 0.25 * lum;
                                color += offset;
                            }
                            """.trimIndent() + "\n",
                        )
                    }
                    // Blur/Sharpen: multi-tap kernels (need the sampler in scope).
                    "effect.blur" -> {
                        declSet += TEXEL_DECL
                        body.append(
                            """
                            {
                                float radius = clamp($uName, 0.0, 1.0) * 20.0;
                                if (radius > 0.5) {
                                    // Separable 3x3 passes (two taps per axis), enough for
                                    // preview-grade blur at bounded cost (plan: measure first).
                                    // sample around the CROPPED uv (computed in
                                    // main()) and clamp every tap into the crop window so
                                    // the kernel never reads outside the clip's source region.
                                    vec2 mn = min(uCrop.xy, uCrop.xy + uCrop.zw);
                                    vec2 mx = max(uCrop.xy, uCrop.xy + uCrop.zw);
                                    vec2 c0 = clamp(uv, mn, mx);
                                    vec2 off = uTexelStep * radius * 0.2;
                                    vec3 acc = color;
                                    acc += texture(uTexture, clamp(c0 + vec2(off.x, 0.0), mn, mx)).rgb;
                                    acc += texture(uTexture, clamp(c0 - vec2(off.x, 0.0), mn, mx)).rgb;
                                    acc += texture(uTexture, clamp(c0 + vec2(0.0, off.y), mn, mx)).rgb;
                                    acc += texture(uTexture, clamp(c0 - vec2(0.0, off.y), mn, mx)).rgb;
                                    color = acc / 5.0;
                                }
                            }
                            """.trimIndent() + "\n",
                        )
                    }
                    "effect.lut" -> {
                        // The table is bound by the renderer when the clip names one (uLutSize > 0);
                        // without a table the body is a no-op, so the effect never darkens a layer.
                        declSet += LUT_DECL
                        body.append(
                            """
                            {
                                if (uLutSize > 0.5) {
                                    vec3 lutC = clamp(color, 0.0, 1.0);
                                    vec3 lutP = (lutC * (uLutSize - 1.0) + 0.5) / uLutSize;
                                    // The table is uploaded with red as the x axis (.cube data order).
                                    vec3 graded = texture(uLut, lutP.rgb).rgb;
                                    color = mix(color, graded, clamp($uName, 0.0, 1.0));
                                }
                            }
                            """.trimIndent() + "\n",
                        )
                    }
                    "effect.sharpen" -> {
                        declSet += TEXEL_DECL
                        body.append(
                            """
                            {
                                float gain = clamp($uName, 0.0, 1.0) * 2.0;
                                if (gain > 0.01) {
                                    // sample around the CROPPED uv and clamp every
                                    // tap into the crop window (same rule as blur).
                                    vec2 mn = min(uCrop.xy, uCrop.xy + uCrop.zw);
                                    vec2 mx = max(uCrop.xy, uCrop.xy + uCrop.zw);
                                    vec2 c0 = clamp(uv, mn, mx);
                                    vec2 t = uTexelStep * 1.5;
                                    vec3 blur = (color
                                        + texture(uTexture, clamp(c0 + vec2(t.x, 0.0), mn, mx)).rgb
                                        + texture(uTexture, clamp(c0 - vec2(t.x, 0.0), mn, mx)).rgb
                                        + texture(uTexture, clamp(c0 + vec2(0.0, t.y), mn, mx)).rgb
                                        + texture(uTexture, clamp(c0 - vec2(0.0, t.y), mn, mx)).rgb) / 5.0;
                                    color = color + (color - blur) * gain;
                                }
                            }
                            """.trimIndent() + "\n",
                        )
                    }
                    // Every effect added after the original nine: its GLSL comes from the catalog
                    // (point-color, kernel, geometry and multi-parameter bodies share this splice
                    // point). Extra schema parameters ride their own uniforms (uEff<n>_<key>).
                    else -> {
                        val extra = extraParamUniforms(effect, i)
                        val entry = EffectShaderCatalog.entryFor(
                            effect.typeId, i, extra.mapValues { it.value.name },
                        )
                            ?: return@forEachIndexed   // unknown ids pass through untouched
                        // The catalog helpers sample through uTexelStep / uCrop (declared once).
                        declSet += TEXEL_DECL
                        declSet += EffectShaderCatalog.FUNCTIONS
                        uniforms += extra.values
                        body.append(entry.body)
                    }
                }
            }

        // Clamping mirrors EffectMath.clamp01 on every step.
        if (body.isNotEmpty()) body.append("color = clamp(color, 0.0, 1.0);\n")
        // Every per-effect uniform (uEff0, uEff1, uEff2s, ...) MUST be declared, otherwise the
        // fragment shader fails with "Undeclared variable 'uEff0'" (the preview/export error seen on
        // device).
        val uniformDecls = if (body.isEmpty()) emptyList() else uniforms.map { "uniform float ${it.name};" }
        val allDecls = (declSet.toList() + uniformDecls).joinToString("\n")
        return GeneratedShader(if (body.isEmpty()) "" else allDecls + "\n", body.toString(), uniforms)
    }

    /** The original nine effects (bodies inlined in [generate]). */
    val ORIGINAL_TYPE_IDS: Set<String> = setOf(
        "effect.brightness", "effect.contrast", "effect.saturation",
        "effect.temperature", "effect.tint", "effect.vignette",
        "effect.colorgrade", "effect.blur", "effect.sharpen", "effect.lut",
    )

    /** Every effect id EffectShaders renders: the original bodies plus the catalog. */
    val SUPPORTED_TYPE_IDS: Set<String> = ORIGINAL_TYPE_IDS + EffectShaderCatalog.typeIds

    /**
     * Single-effect variants pre-warmed when the renderer initializes. Deliberately the
     * original nine only: pre-warming all ~50 catalog shaders would compile most of them off
     * the LRU again and delay the first frame.
     */
    val PREWARM_TYPE_IDS: Set<String> = ORIGINAL_TYPE_IDS

    fun supports(typeId: String): Boolean = typeId in SUPPORTED_TYPE_IDS

    /**
     * The uniform VALUES of [effects] alone: NO GLSL text, NO StringBuilder.
     * CompositionRenderer.applyEffectUniforms used to re-run [generate] on EVERY rendered frame
     * (string building per frame on the render thread) just to read the float values back out.
     */
    fun uniformValues(effects: List<EffectInstance>): List<Uniform> {
        val enabled = effects.filter { it.enabled }
        if (enabled.isEmpty()) return emptyList()
        val uniforms = mutableListOf<Uniform>()
        enabled.forEachIndexed { i, effect ->
            val intensity = EffectParameterSchema.intensityOf(effect)
            uniforms += Uniform("uEff$i", intensity.toFloat())
            when {
                effect.typeId == "effect.colorgrade" -> {
                    val shadows = EffectParameterSchema.paramOf(effect, "shadows")
                        ?: EffectParameterSchema.specFor(effect.typeId)?.params
                            ?.firstOrNull { it.key == "shadows" }?.default ?: 0.0
                    val highlights = EffectParameterSchema.paramOf(effect, "highlights")
                        ?: EffectParameterSchema.specFor(effect.typeId)?.params
                            ?.firstOrNull { it.key == "highlights" }?.default ?: 0.0
                    uniforms += Uniform("uEff${i}s", shadows.toFloat())
                    uniforms += Uniform("uEff${i}h", highlights.toFloat())
                }
                // Catalog effects with extra schema parameters (levels, curves, HSL, ...): one
                // uniform per parameter, validated and defaulted through the schema.
                else -> uniforms += extraParamUniforms(effect, i).values
            }
        }
        return uniforms
    }

    /** Extra-parameter uniforms of [effect] at chain position [index]: key -> (name, value). */
    private fun extraParamUniforms(effect: EffectInstance, index: Int): Map<String, Uniform> {
        val params = EffectParameterSchema.specFor(effect.typeId)?.params ?: return emptyMap()
        return params
            .filter { it.key != "intensity" }
            .associate { p ->
                val value = EffectParameterSchema.paramOf(effect, p.key) ?: p.default
                p.key to Uniform(
                    EffectShaderCatalog.paramUniformName(index, p.key),
                    value.toFloat(),
                )
            }
    }
}
