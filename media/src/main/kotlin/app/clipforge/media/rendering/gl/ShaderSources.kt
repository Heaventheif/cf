package app.clipforge.media.rendering.gl

import app.clipforge.core.model.rendering.BlendModes
import app.clipforge.core.model.rendering.ChromaKey

/**
 * ShaderSources: GLSL ES requires `#version` to be the FIRST line of the
 * shader — only whitespace may precede it ON that line.
 */
object ShaderSources {

    /** Leading/trailing blank-line trim so `#version` is the first line. */
    fun normalize(source: String): String {
        // Find the first and last non-blank lines; keep everything between them. `#version must be on
        // the first line` (PowerVR P0005) means it must be the first line, so the whole first line
        // must start with it.
        val lines = source.split("\n")
        var first = 0
        while (first < lines.size && lines[first].isBlank()) first++
        var last = lines.size - 1
        while (last > first && lines[last].isBlank()) last--
        if (first > last) return ""   // all blank — nothing to compile
        val kept = lines.subList(first, last + 1)
        val strippedFirst = kept.first().replaceFirst("^\\s+".toRegex(), "")
        return (listOf(strippedFirst) + kept.subList(1, kept.size)).joinToString("\n")
    }

    /** The version token this source declares, or null when it declares none. */
    fun versionOf(source: String): String? {
        val firstLine = normalize(source).lineSequence().firstOrNull() ?: return null
        val trimmed = firstLine.trim()
        if (!trimmed.startsWith("#version")) return null
        // "#version 300 es" → token "300 es" (everything after the directive).
        return trimmed.removePrefix("#version").trim().takeIf { it.isNotEmpty() }
    }

    // ONE fragment-shader template.

    /** Shared uniform block of the composition fragment shader (both variants). */
    const val FRAGMENT_UNIFORMS = """
            uniform sampler2D uTexture;
            uniform sampler2D uDst;          // bound to the TARGET FBO texture for blend readback
            uniform int uBlend;
            uniform float uOpacity;
            uniform vec4 uCrop;         // x, y, w, h in normalized texture space
            uniform int uMaskShape;      // 0 none, 1 rect, 2 ellipse
            uniform vec4 uMaskRect;      // x, y, w, h in LAYER-LOCAL space (see maskAlpha)
            uniform float uMaskFeather;
            uniform int uMaskInvert;
            uniform float uWipeEdge;       // wipe transition edge x; -1 = off
            uniform int uWipeOutgoing;      // 1 = edge hides the layer as it advances
            uniform int uChromaEnabled;
            uniform vec3 uChromaKey;
            uniform vec2 uChromaTolSoft;   // tolerance, softness
            uniform float uChromaSpill;
            uniform vec3 uChromaKeyYCbCr;  // key color as luma + chroma offsets (Y, Cb, Cr)
            uniform int uChromaAchromatic;  // 1: black/white/gray key keys on luma distance
            uniform int uChromaSpillChannel;  // key's dominant channel (0 r, 1 g, 2 b); -1 none
            uniform float uChromaShift;    // edge shift: positive chokes, negative expands
            uniform float uChromaFeather;  // matte blur radius in texels (0 = off)
            uniform sampler2D uCutoutMask;    // background-removal matte (unit 2), R8 confidence
            uniform int uCutoutMode;      // 0 off, 1 transparent, 2 color backdrop, 3 blurred backdrop
            uniform int uCutoutInvert;    // 1: keep the backdrop, remove the subject
            uniform vec4 uCutoutColor;    // ARGB color of the color backdrop
            uniform vec2 uCutoutRange;    // matte smoothstep window (low, high) = BackgroundRemoval.matteRange
            uniform float uCutoutBlur;    // backdrop blur amount 0..1 (mode 3)
            uniform vec2 uFrameTexel;     // one texel of the SOURCE texture (chroma feather, backdrop blur)
            uniform float uCorner;      // rounded-corner radius, fraction of the shorter side (0 = off)
            uniform vec2 uCornerSize;   // layer aspect (w, h) in canvas units, for a rigid radius
            uniform highp float uAspect;    // canvas width/height — pixel-proportional corner SDF
            uniform float uClipTime;     // clip-local time in seconds: the ONLY clock an animated effect reads
            uniform int uTransShape;       // transition coverage shape (TransitionCatalog.Shape ordinal; 0 = none)
            uniform float uTransProgress;  // transition progress 0..1
            uniform int uTransOutgoing;    // 1: the shape HIDES the layer as the progress advances
            uniform int uTransReverse;     // 1: reveal from the edges inward
            uniform float uTransCells;     // polygon sides / checker, blinds, grid count
            uniform float uTransAngle;     // linear wipe direction in degrees
            uniform float uTransFeather;   // coverage edge softness
            uniform vec4 uTransTint;       // additive transition tint (rgb) and its strength (a)
            uniform float uTransShade;     // card-flip shading 0..1: a horizontal darkening gradient over the layer
    """

    /** Shared GLSL functions (both variants — the ONLY copy now). */
    const val COMMON_FUNCTIONS = """
            // PiP shape: rounded-corner coverage in the layer's own UV
            // space. vUV spans the layer quad (0..1) BEFORE crop — the
            // rounded rectangle follows the layer, under rotation, because
            // the whole quad is rotated by the vertex stage.
            //
            // The SDF used to run directly in
            // normalized canvas units, where 1 x-unit is uAspect times longer
            // in PIXELS than 1 y-unit on a non-square canvas (16:9 → 1.78x) —
            // corners rendered as horizontally stretched ellipses. The x
            // components (point offset and halfSector-size) are now scaled by
            // uAspect into a PIXEL-PROPORTIONAL space (1 unit == canvasHeight
            // pixels on both axes), matching the vertex stage's rigid-rotation
            // compensation; uCorner arrives in the SAME space from
            // CompositionRenderer. [QuadMath.cornerSdf] is the pure twin.
            //
            // The trailing `- uCorner` is part of the canonical rounded-box
            // SDF (length(max(q,0)) + min(max(qx,qy),0) - r): without it the
            // interior of the corner square mis-evaluates (the circle CENTER
            // reads 0 instead of -r → ~50% coverage deep inside the shape, and
            // points inside the arc read POSITIVE → dropped entirely).
            float cornerAlpha() {
                if (uCorner <= 0.0) return 1.0;
                vec2 p = vUV - 0.5;
                vec2 halfSize = uCornerSize * 0.5;
                // p * halfSize * 2.0 is the point offset in box units; the x
                // component and the x halfSector-size are scaled by uAspect into
                // PIXEL-PROPORTIONAL space — exactly QuadMath.cornerSdf, a
                // single aspect factor each.
                vec2 q = abs(vec2(p.x * halfSize.x * 2.0 * uAspect, p.y * halfSize.y * 2.0))
                       - vec2(halfSize.x * uAspect, halfSize.y) + uCorner;
                // Signed distance to the rounded rect; <= 0 inside.
                vec2 maxq = max(q, 0.0);
                float dist = length(maxq) + min(max(q.x, q.y), 0.0) - uCorner;
                // 1.5px antialias edge (fwidth-scaled).
                float aa = max(fwidth(dist), 1e-4);
                return 1.0 - smoothstep(-aa, aa, dist);
            }

            // the mask evaluates the layer's LOCAL quad UVs, not
            // the canvas — so the mask follows the clip's transform
            // (position/scale/rotation), exactly what the editor's mask
            // hint promises. For a full-size, unrotated layer vUV spans the
            // whole canvas and the math is unchanged (saved projects look
            // the same). uMaskRect keeps its y-flip (top-down stored coords
            // -> bottom-up GL), so the rect follows the quad too.
            float maskAlpha() {
                if (uMaskShape == 0) return 1.0;
                // Degenerate rect (w/h <= 0, e.g. malformed hand-written JSON): division
                // below would blow up to inf/NaN and paint the layer arbitrary alpha.
                if (uMaskRect.z <= 0.0 || uMaskRect.w <= 0.0) return uMaskInvert == 1 ? 0.0 : 1.0;
                vec2 local = (vUV - vec2(uMaskRect.x, uMaskRect.y)) /
                             vec2(uMaskRect.z, uMaskRect.w);
                float inside;
                if (uMaskShape == 1) {
                    vec2 d = abs(local - 0.5);
                    inside = max(d.x, d.y) * 2.0;      // 0 center → 1 edge
                } else {
                    float d = length(local - 0.5) * 2.0;
                    inside = d;
                }
                float f = clamp(uMaskFeather, 0.0, 0.5);
                float a = 1.0 - smoothstep(1.0 - f - 0.001, 1.0 + f, inside);
                return uMaskInvert == 1 ? 1.0 - a : a;
            }

            // Wipe transition edge: visible up to the edge (incoming) or
            // from the edge on (outgoing), with a soft 1% feather.
            // The edge sweeps the LAYER's own
            // quad (vUV.x), not the canvas x — a PiP / overlay clip was
            // clipped by its position ON THE CANVAS (vCanvas.x), so a wipe
            // reached into the wrong part of the picture and a layer off to
            // the right could be fully hidden/revealed regardless of its
            // own bounds. Layer-local x: the wipe sweeps across EACH layer
            // cleanly, identically in preview and export.
            float wipeAlpha() {
                if (uWipeEdge < 0.0) return 1.0;
                float edge = clamp(uWipeEdge, 0.0, 1.0);
                float a = 1.0 - smoothstep(edge - 0.01, edge + 0.01, vUV.x);
                return uWipeOutgoing == 1 ? 1.0 - a : a;
            }

            // Transition coverage shape: the CPU twin is TransitionShapes.position / alpha
            // (app.clipforge.core.model.transition) — same formula, so tests and GPU agree.
            float transitionShapeAlpha() {
                if (uTransShape == 0) return 1.0;
                vec2 c = vUV - vec2(0.5);
                float pos;
                if (uTransShape == 1) {                 // LINEAR: projection on the wipe direction
                    float a = radians(uTransAngle);
                    float reach = 0.5 * (abs(cos(a)) + abs(sin(a)));
                    pos = dot(c, vec2(cos(a), sin(a))) / max(reach, 1e-4) * 0.5 + 0.5;
                } else if (uTransShape == 2) {          // CIRCLE: the farthest corner sits at 1
                    pos = length(c) / 0.70710678;
                } else if (uTransShape == 3) {          // DIAMOND
                    pos = abs(c.x) + abs(c.y);
                } else if (uTransShape == 4) {          // POLYGON
                    float n = max(floor(uTransCells + 0.5), 3.0);
                    float sector = 6.2831853 / n;
                    float halfSector = sector * 0.5;
                    // Reach = the FARTHEST of the four corners (they sit on different sector
                    // angles for odd side counts), so progress 1 covers the whole layer.
                    float c0 = cos(mod(0.7853982 + halfSector, sector) - halfSector);
                    float c1 = cos(mod(2.3561945 + halfSector, sector) - halfSector);
                    float c2 = cos(mod(3.9269908 + halfSector, sector) - halfSector);
                    float c3 = cos(mod(5.4977871 + halfSector, sector) - halfSector);
                    float reach = 0.70710678 * max(max(c0, c1), max(c2, c3)) / cos(halfSector);
                    float local = mod(atan(c.y, c.x) + halfSector, sector) - halfSector;
                    pos = length(c) * cos(local) / cos(halfSector) / reach;
                } else if (uTransShape == 5) {          // CLOCK: clockwise from twelve o'clock
                    float ang = atan(c.x, c.y);
                    pos = mod(ang + 6.2831853, 6.2831853) / 6.2831853;
                } else if (uTransShape == 6) {          // SPIRAL
                    float ang = atan(c.y, c.x) / 6.2831853 + 0.5;
                    pos = fract(ang + length(c) * 0.5);
                } else if (uTransShape == 7) {          // CHECKERBOARD: random cell order
                    float n = max(floor(uTransCells + 0.5), 1.0);
                    vec2 cell = floor(vUV * n);
                    pos = fract(sin(dot(cell, vec2(12.9898, 78.233))) * 43758.5453);
                } else if (uTransShape == 8) {          // BLINDS: n strips each sweeping
                    float n = max(floor(uTransCells + 0.5), 1.0);
                    pos = fract(vUV.x * n);
                } else if (uTransShape == 9) {          // SHUTTER: strips closing from both sides
                    float n = max(floor(uTransCells + 0.5), 1.0);
                    pos = abs(fract(vUV.x * n) - 0.5) * 2.0;
                } else if (uTransShape == 10) {         // GRID: cells in reading order
                    float n = max(floor(uTransCells + 0.5), 1.0);
                    pos = (floor(min(vUV.y, 0.99999) * n) * n + floor(min(vUV.x, 0.99999) * n)) / (n * n);
                } else if (uTransShape == 11) {         // CROSS SPLIT: four quadrants from the center
                    pos = max(abs(c.x), abs(c.y)) * 2.0;
                } else if (uTransShape == 12) {         // CENTER SPLIT: two halves from the center
                    pos = abs(c.x) * 2.0;
                } else if (uTransShape == 13) {         // CHEVRON: a wedge pointing right
                    pos = (c.x + 0.6 * abs(c.y) + 0.5) / 1.3;
                } else if (uTransShape == 14) {         // HEART: grows inside the implicit heart, the rest last
                    vec2 hq = vec2(c.x * 1.3, -c.y * 1.3 + 0.15);
                    float hb = hq.x * hq.x + hq.y * hq.y - 1.0;   // no pow(): its base is negative here
                    float hf = hb * hb * hb - hq.x * hq.x * hq.y * hq.y * hq.y;
                    pos = hf <= 0.0 ? min(dot(hq, hq), 1.0) : 1.0;
                } else if (uTransShape == 15) {         // STAR: five-pointed edge radius
                    float sang = atan(c.y, c.x) + 1.5707963;
                    float edge = 0.25 + 0.25 * pow(abs(cos(2.5 * sang)), 1.2);
                    pos = min(length(c) / (edge * 1.42), 1.0);
                } else if (uTransShape == 16) {         // HONEYCOMB: hexagonal cells in random order
                    float n = max(floor(uTransCells + 0.5), 1.0);
                    vec2 hp = vUV * vec2(1.0, 1.1547) * n;
                    vec2 f1 = fract(hp) - 0.5;
                    vec2 f2 = fract(hp + 0.5) - 0.5;
                    vec2 hcell = dot(f1, f1) < dot(f2, f2) ? floor(hp) : floor(hp + 0.5);
                    pos = fract(sin(dot(hcell, vec2(12.9898, 78.233))) * 43758.5453);
                } else if (uTransShape == 17) {         // ELLIPSE (taller than wide)
                    pos = length(c * vec2(1.0, 1.6)) / 0.9434;
                } else if (uTransShape == 18) {         // DIAGONAL STRIPES: bands sweep in sequence
                    float n = max(floor(uTransCells + 0.5), 1.0);
                    float d = clamp((vUV.x + vUV.y) * 0.5, 0.0, 1.0) * n;
                    pos = (floor(d) + fract(d) * 0.5) / n;
                } else if (uTransShape == 19) {         // ZIGZAG: a wipe with a zigzag edge
                    float zig = abs(fract(vUV.y * max(uTransCells, 1.0)) - 0.5) * 2.0;
                    pos = clamp(vUV.x + (zig - 0.5) * 0.15, 0.0, 1.0);
                } else if (uTransShape == 20) {         // SPLIT VERTICAL: top and bottom halves from the center
                    pos = abs(c.y) * 2.0;
                } else if (uTransShape == 21) {         // HORIZONTAL BLINDS
                    float n = max(floor(uTransCells + 0.5), 1.0);
                    pos = fract(min(vUV.y, 0.99999) * n);
                } else {
                    pos = 0.0;
                }
                if (uTransReverse == 1) pos = 1.0 - pos;
                float f = max(uTransFeather, 0.001);
                // Edge travels -f .. 1+f (TransitionShapes.alpha): nothing at progress 0, all at 1.
                float p = -f + clamp(uTransProgress, 0.0, 1.0) * (1.0 + 2.0 * f);
                float a = 1.0 - smoothstep(p - f, p + f, pos);
                return uTransOutgoing == 1 ? 1.0 - a : a;
            }

            // Chroma key in the luma/chroma (opponent) plane — formula-for-formula from the
            // Kotlin ChromaKey object (BlendAndKey.kt), the single source of truth: CPU reference
            // tests and GPU agree by construction. A shaded backdrop keeps the key HUE and keys
            // like the lit one; the key amount is scaled by the pixel's chroma-to-luma ratio so
            // neutral pixels (gray clothing, a white shirt carrying spill) stay opaque. Achromatic
            // keys (black / white / gray) key on luma distance instead.
            float chromaMatte(vec3 c) {
                float y = dot(c, vec3(0.299, 0.587, 0.114));
                vec2 cc = vec2(c.b - y, c.r - y);
                float chroma = length(cc);
                float d;
                if (uChromaAchromatic == 1) {
                    float span = max(max(uChromaKeyYCbCr.x, 1.0 - uChromaKeyYCbCr.x), 1e-3);
                    d = abs(y - uChromaKeyYCbCr.x) / span + min(1.0, chroma * 2.0);
                } else {
                    float keyChroma = length(uChromaKeyYCbCr.yz);
                    float cosHue = chroma > 1e-4
                        ? clamp(dot(cc, uChromaKeyYCbCr.yz) / (chroma * keyChroma), -1.0, 1.0)
                        : -1.0;
                    float hueDistance = sqrt(max(0.0, 0.5 - 0.5 * cosHue));
                    float saturation = chroma / (y + 0.1);
                    float saturationScore = smoothstep(0.0, 1.0, (saturation - 0.15) / 0.30);
                    d = hueDistance * 2.0 + (1.0 - saturationScore);
                }
                d -= uChromaShift;
                float hard = uChromaTolSoft.x;
                float soft = uChromaTolSoft.x + uChromaTolSoft.y;
                if (d <= hard) return 0.0;
                if (d >= soft) return 1.0;
                return smoothstep(0.0, 1.0, (d - hard) / max(soft - hard, 1e-6));
            }

            float chromaAlpha(vec3 c) {
                if (uChromaEnabled == 0) return 1.0;
                float a = chromaMatte(c);
                if (uChromaFeather <= 0.0) return a;
                // Edge feather: the matte is blurred over a small neighborhood so a noisy
                // edge stops flickering. The center sample counts twice; taps stay inside the
                // crop window like every other kernel.
                vec2 cuv = vec2(uCrop.x + vUV.x * uCrop.z, uCrop.y + vUV.y * uCrop.w);
                vec2 mn = min(uCrop.xy, uCrop.xy + uCrop.zw);
                vec2 mx = max(uCrop.xy, uCrop.xy + uCrop.zw);
                vec2 off = uFrameTexel * uChromaFeather * 4.0;
                float sum = a * 2.0;
                sum += chromaMatte(texture(uTexture, clamp(cuv + vec2(off.x, 0.0), mn, mx)).rgb);
                sum += chromaMatte(texture(uTexture, clamp(cuv - vec2(off.x, 0.0), mn, mx)).rgb);
                sum += chromaMatte(texture(uTexture, clamp(cuv + vec2(0.0, off.y), mn, mx)).rgb);
                sum += chromaMatte(texture(uTexture, clamp(cuv - vec2(0.0, off.y), mn, mx)).rgb);
                return sum / 6.0;
            }

            // Spill suppression: the key's dominant channel is pulled down to the higher of the
            // other two wherever it exceeds it (classic green despill, generalized to blue and
            // red keys). Keys without a dominant channel (uChromaSpillChannel < 0) leave the
            // color untouched — mirrors ChromaKey.suppressSpill.
            vec3 suppressSpill(vec3 c) {
                if (uChromaEnabled == 0 || uChromaSpill <= 0.0 || uChromaSpillChannel < 0) return c;
                float dom = uChromaSpillChannel == 0 ? c.r : (uChromaSpillChannel == 1 ? c.g : c.b);
                float o1 = uChromaSpillChannel == 2 ? c.g : c.b;
                float o2 = uChromaSpillChannel == 0 ? c.g : c.r;
                float excess = dom - max(o1, o2);
                if (excess <= 0.0) return c;
                float reduced = max(dom - excess * uChromaSpill, 0.0);
                if (uChromaSpillChannel == 0) c.r = reduced;
                else if (uChromaSpillChannel == 1) c.g = reduced;
                else c.b = reduced;
                return c;
            }

            // Background removal: the subject matte (unit 2, R8 confidence, full source frame) turns
            // into coverage through the SAME smooth step as BackgroundRemoval.alphaFor. Sampled at
            // the cropped source coordinate so a cropped clip keeps the matching part of the matte.
            float cutoutAlpha() {
                if (uCutoutMode == 0) return 1.0;
                vec2 muv = vec2(uCrop.x + vUV.x * uCrop.z, uCrop.y + vUV.y * uCrop.w);
                float a = smoothstep(uCutoutRange.x, uCutoutRange.y, texture(uCutoutMask, muv).r);
                return uCutoutInvert == 1 ? 1.0 - a : a;
            }

            // Blurred backdrop for the "blur" replacement: two rings of taps around the pixel,
            // radius scaled by uCutoutBlur (in source texels), kept inside the crop window.
            vec3 cutoutBackdrop(vec2 at) {
                vec2 mn = min(uCrop.xy, uCrop.xy + uCrop.zw);
                vec2 mx = max(uCrop.xy, uCrop.xy + uCrop.zw);
                vec2 r = uFrameTexel * (2.0 + uCutoutBlur * 40.0);
                vec2 h = r * 0.5;
                vec3 acc = texture(uTexture, clamp(at, mn, mx)).rgb * 2.0;
                acc += texture(uTexture, clamp(at + r, mn, mx)).rgb;
                acc += texture(uTexture, clamp(at - r, mn, mx)).rgb;
                acc += texture(uTexture, clamp(at + vec2(r.x, -r.y), mn, mx)).rgb;
                acc += texture(uTexture, clamp(at + vec2(-r.x, r.y), mn, mx)).rgb;
                acc += texture(uTexture, clamp(at + vec2(h.x, 0.0), mn, mx)).rgb;
                acc += texture(uTexture, clamp(at - vec2(h.x, 0.0), mn, mx)).rgb;
                acc += texture(uTexture, clamp(at + vec2(0.0, h.y), mn, mx)).rgb;
                acc += texture(uTexture, clamp(at - vec2(0.0, h.y), mn, mx)).rgb;
                return acc / 10.0;
            }

            // Blend of src over dst for the modes GL blend equations cannot
            // express (they need dst readback). Mirrors BlendModes.blend().
            // P3 fix: blend readback applies to effect layers too.
            vec3 blendOver(vec3 src, vec3 dst, float a) {
                vec3 blended;
                if (uBlend == 1) {          // MULTIPLY
                    blended = dst * src;
                } else if (uBlend == 2) {  // SCREEN
                    blended = 1.0 - (1.0 - dst) * (1.0 - src);
                } else if (uBlend == 3) {  // OVERLAY
                    blended = vec3(
                        dst.r <= 0.5 ? 2.0 * dst.r * src.r : 1.0 - 2.0 * (1.0 - dst.r) * (1.0 - src.r),
                        dst.g <= 0.5 ? 2.0 * dst.g * src.g : 1.0 - 2.0 * (1.0 - dst.g) * (1.0 - src.g),
                        dst.b <= 0.5 ? 2.0 * dst.b * src.b : 1.0 - 2.0 * (1.0 - dst.b) * (1.0 - src.b));
                } else if (uBlend == 4) {  // ADD
                    blended = dst + src;
                } else if (uBlend == 5) {  // DARKEN
                    blended = min(dst, src);
                } else if (uBlend == 6) {  // LIGHTEN
                    blended = max(dst, src);
                } else {                    // NORMAL
                    blended = src;
                }
                return clamp(dst * (1.0 - a) + blended * a, 0.0, 1.0);
            }
    """

    /** The ONE composition fragment template. */
    const val FRAGMENT_TEMPLATE = """
            #version 300 es
            // highp: uniforms shared with the vertex shader (uAspect) must have the SAME
            // precision in both stages or glLinkProgram fails (L0001). The vertex stage
            // defaults to highp, which is also mandatory in GLSL ES 3.00 fragment shaders.
            precision highp float;
            in vec2 vUV;
            in vec2 vCanvas;
            $FRAGMENT_UNIFORMS
            // EFFECT_DECLARATIONS
            out vec4 fragColor;
            $COMMON_FUNCTIONS
            void main() {
                // The CROPPED sampling coordinate (kernels sample
                // around this and clamp to the crop window).
                vec2 uv = vec2(uCrop.x + vUV.x * uCrop.z, uCrop.y + vUV.y * uCrop.w);
                vec4 src = texture(uTexture, uv);
                // cornerAlpha() is multiplied in the plain
                // variant too — same factor set and order everywhere.
                float alpha = src.a * uOpacity * maskAlpha() * chromaAlpha(src.rgb) * wipeAlpha() * cornerAlpha() * transitionShapeAlpha();
                // Background removal: cutoutA is the subject coverage. The TRANSPARENT
                // replacement multiplies the layer alpha by it; the color / blur replacements
                // keep the alpha and swap the backdrop color below (after the discard).
                float cutoutA = cutoutAlpha();
                if (uCutoutMode == 1) alpha *= cutoutA;
                // Zero-alpha fragment: DISCARD, never write. The readback blend path
                // (uBlend != 0) blits the accumulated composition into the target FIRST and
                // then renders the layer with GL_BLEND disabled — an early write of
                // transparent black punched holes wherever mask/chroma/wipe/corner-radius
                // alpha was 0, erasing the backdrop that is already there.
                // discard leaves the pre-populated target untouched (NORMAL mode: the
                // discarded fragment would have contributed nothing anyway).
                if (alpha <= 0.0) discard;
                vec3 color = suppressSpill(src.rgb);
                // EFFECT_BODY
                // The backdrop swap runs AFTER the effect body: effect kernels re-sample
                // uTexture and overwrite `color`, which erased the color / blur replacement
                // whenever a blur, sharpen or geometry effect was also active.
                // Transition tint (flash / light leak / burn): peaks mid-transition, both clips.
                if (uTransTint.a > 0.0) color = mix(color, uTransTint.rgb, uTransTint.a);
                // Card flip: the squeezed layer darkens toward the turning edge.
                if (uTransShade > 0.0) color *= 1.0 - uTransShade * (0.75 - 0.5 * vUV.x);
                if (uCutoutMode == 2) {
                    color = mix(uCutoutColor.rgb, color, cutoutA);
                } else if (uCutoutMode == 3) {
                    color = mix(cutoutBackdrop(uv), color, cutoutA);
                }
                if (uBlend != 0) {
                    // Readback path: dst already in the target FBO.
                    vec3 dst = texture(uDst, gl_FragCoord.xy / vec2(textureSize(uDst, 0))).rgb;
                    // blendOver already folds dst in: dst * (1 - a) + blended * a
                    // IS the final premultiplied composite for this fragment.
                    // The old path then wrote
                    // the premultiplied composite form (color·alpha with the
                    // layer alpha as output alpha) with GL_BLEND disabled —
                    // multiplying the ALREADY composited backdrop by alpha a
                    // second time and producing dark/black halos wherever
                    // alpha < 1.0. The branch below writes the final composite
                    // at full alpha; only the NORMAL path emits the
                    // premultiplied form (consumed by glBlendFunc ONE/ONE_MINUS_SRC_ALPHA).
                    color = blendOver(color, dst, alpha);
                    fragColor = vec4(color, 1.0);
                } else {
                    // Premultiplied output; NORMAL goes through glBlendFunc.
                    fragColor = vec4(color * alpha, alpha);
                }
            }
    """

    /** The no-effects variant: the two marker lines are removed (empty chain). */
    fun compositionFragmentShader(): String =
        FRAGMENT_TEMPLATE.lines()
            .filterNot { it.trim() == "// EFFECT_DECLARATIONS" || it.trim() == "// EFFECT_BODY" }
            .joinToString("\n")

    /**
     * The effects variant: the markers STAY (the program builder splices the generated chain into
     * them — see CompositionRenderer.programFor and CustomShaderEffect.fragmentShaderFor, which
     * call .replace themselves).
     */
    fun compositionEffectsTemplate(): String = FRAGMENT_TEMPLATE

    /**
     * The OES variant: a minimal CONVERSION shader — samplerExternalOES requires its own
     * #extension and cannot mix with sampler2D in one program, so video layers are converted to 2D
     * textures first and then go through the SAME composition template as every other layer kind.
     */
    const val OES_CONVERSION_FRAGMENT_SHADER = """
            #version 300 es
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            in vec2 vUV;
            uniform samplerExternalOES uTexture;
            out vec4 fragColor;
            void main() {
                fragColor = texture(uTexture, vUV);
            }
    """
}
