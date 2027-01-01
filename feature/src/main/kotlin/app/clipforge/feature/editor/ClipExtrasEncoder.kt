package app.clipforge.feature.editor

import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.core.model.rendering.BackgroundRemoval
import app.clipforge.core.model.rendering.BlendModes
import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.Masks
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Pure encoders for the composition-only clip extras (blend mode / mask / chroma key /
 * background removal) the
 * Renderer reads back from `VideoClip.extras` — extracted from EditorViewModel so
 * the exact JSON keys are defined and unit-tested in ONE place with no Android types.
 */
internal object ClipExtrasEncoder {

    fun blendMode(mode: BlendModes.BlendMode?): JsonElement? =
        mode?.let { JsonPrimitive(it.name) }

    fun mask(mask: Masks.Mask?): JsonElement? = mask?.let { m ->
        buildJsonObject {
            put("shape", if (m.shape == Masks.Mask.Shape.RECTANGLE) "RECTANGLE" else "ELLIPSE")
            put("centerX", m.centerX.toDouble())
            put("centerY", m.centerY.toDouble())
            put("halfWidth", m.halfWidth.toDouble())
            put("halfHeight", m.halfHeight.toDouble())
            put("feather", m.feather.toDouble())
            put("invert", if (m.invert) 1.0 else 0.0)
        }
    }

    fun chromaKey(settings: ChromaKey.Settings?): JsonElement? = settings?.let { s ->
        buildJsonObject {
            put("keyR", s.keyR.toDouble())
            put("keyG", s.keyG.toDouble())
            put("keyB", s.keyB.toDouble())
            put("tolerance", s.tolerance)
            put("softness", s.softness)
            put("spillSuppression", s.spillSuppression)
            // The edge controls joined later: written only when used, so projects saved with
            // default edges keep their exact previous JSON (and older builds read them fine).
            if (s.edgeShift != 0.0) put("edgeShift", s.edgeShift)
            if (s.edgeFeather != 0.0) put("edgeFeather", s.edgeFeather)
            // Keyer v2 writes its version and its non-default controls; a v1 project keeps its
            // exact previous JSON (and older builds read it unchanged).
            if (s.keyerVersion != ChromaKey.KEYER_V1) {
                put("keyerVersion", s.keyerVersion.toDouble())
                if (s.strength != 1.0) put("strength", s.strength)
                if (s.shadow != 0.6) put("shadow", s.shadow)
                if (s.clipBlack != 0.03) put("clipBlack", s.clipBlack)
                if (s.clipWhite != 0.35) put("clipWhite", s.clipWhite)
                if (s.choke != 0.0) put("choke", s.choke)
                if (s.despill != 0.5) put("despill", s.despill)
            }
        }
    }

    fun backgroundRemoval(settings: BackgroundRemoval.Settings?): JsonElement? = settings?.let { s ->
        buildJsonObject {
            put("threshold", s.threshold)
            put("edgeFeather", s.edgeFeather)
            put("edgeShift", s.edgeShift)
            put("smoothing", s.smoothing)
            put("invert", if (s.invert) 1.0 else 0.0)
            put("replacement", s.replacement)
            put("replacementColor", s.replacementColor.toDouble())
            put("backgroundBlur", s.backgroundBlur)
            put("matteResolution", s.matteResolution)
            // The background image joined later: written only when one is set.
            s.backgroundSourceId?.let { put("backgroundSourceId", it) }
            if (s.backgroundFit != BackgroundRemoval.FIT_COVER) put("backgroundFit", s.backgroundFit)
            if (s.backgroundPanX != 0.0) put("backgroundPanX", s.backgroundPanX)
            if (s.backgroundPanY != 0.0) put("backgroundPanY", s.backgroundPanY)
            if (s.backgroundZoom != 1.0) put("backgroundZoom", s.backgroundZoom)
        }
    }
}

/**
 * The value to bake into a NEW keyframe of [property] so the visual state does not jump when
 * it is added: the property's current sampled value, or null for properties the transform
 * panel cannot author (effect intensity lives on EffectInstance.keyframes, volume on
 * AudioClip.volumeKeyframes).
 */
internal fun keyframeBakeValue(
    property: Keyframe.KeyframeProperty,
    sampled: KeyframeEvaluator.TransformSample,
): Double? = when (property) {
    Keyframe.KeyframeProperty.POSITION_X -> sampled.positionX
    Keyframe.KeyframeProperty.POSITION_Y -> sampled.positionY
    Keyframe.KeyframeProperty.SCALE -> sampled.scale
    Keyframe.KeyframeProperty.ROTATION -> sampled.rotationDegrees
    Keyframe.KeyframeProperty.OPACITY -> sampled.opacity
    Keyframe.KeyframeProperty.EFFECT_INTENSITY -> null
    Keyframe.KeyframeProperty.VOLUME -> null
}
