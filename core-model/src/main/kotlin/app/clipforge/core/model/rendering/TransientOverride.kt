package app.clipforge.core.model.rendering

import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.model.project.Transform

/**
 * TransientOverride: ONE live drag's un-committed values, applied by the PREVIEW ONLY, on top
 * of the project (never to it).
 * @param clipId the dragged clip; layers of OTHER clips are unaffected.
 * @param transform live transform; REPLACES the sampled (keyframed) values of that clip's
 *   layer for the duration of the drag — the finger is the truth, keyframes resume after
 *   commit/cancel.
 * @param effectParams live effect parameter values (key -> value) for the effect instance
 *   named by [effectId]. A keyframed "intensity" still wins (the override feeds the static
 *   value; animation precedence unchanged).
 * @param volume live volume (0..2) applied to the clip's audio contribution by the preview
 *   mixer (gain only — decoding is never restarted).
 * @param effectId the effect instance [effectParams] target (required when [effectParams]
 *   is set; parameter keys like "intensity" are shared by many effect types, so the
 *   instance id disambiguates).
 * @param mask live mask ([hasMask] = true); replaces the clip's persisted mask during the
 *   drag (Layers panel sliders).
 * @param hasMask distinguishes "drag the mask to null" from "not dragging the mask".
 * @param chromaKey live chroma-key settings ([hasChromaKey] = true); same semantics as
 *   [mask] (Layers panel).
 * @param hasChromaKey distinguishes "drag the keyer off" from "not dragging the keyer".
 * @param textStyle live text style; replaces the style of the clip's text/subtitle layer
 *   during the drag (TextPanel sliders).
 * @param text live draft text (TextPanel typing); replaces the clip's text for preview frames
 *   only — never committed by the drag session (the Update button lands the real command).
 * @param transitionDurationUs live transition duration; REPLACES the duration of the
 *   selected clip's transition on the edge named by [transitionIsIncoming] during the drag
 *   (TransitionsPanel duration slider).
 * @param backgroundRemoval live background-removal settings ([hasBackgroundRemoval] = true);
 *   same semantics as [chromaKey] (Layers panel sliders).
 * @param hasBackgroundRemoval distinguishes "switch the cutout off" from "not dragging it".
 */
data class TransientOverride(
    val clipId: String,
    val transform: Transform? = null,
    val effectParams: Map<String, Float>? = null,
    val volume: Float? = null,
    val effectId: String? = null,
    val mask: Masks.Mask? = null,
    val hasMask: Boolean = false,
    val chromaKey: ChromaKey.Settings? = null,
    val hasChromaKey: Boolean = false,
    val textStyle: TextStyle? = null,
    /** Live draft text (TextPanel typing) — preview-only; never committed by the session. */
    val text: String? = null,
    val transitionDurationUs: Long? = null,
    val transitionIsIncoming: Boolean = false,
    val backgroundRemoval: BackgroundRemoval.Settings? = null,
    val hasBackgroundRemoval: Boolean = false,
    /** Preview-only chroma-key view of the clip (KeyerView); null = the keyed result. */
    val keyerView: String? = null,
) {
    init {
        require(effectParams == null || effectId != null) {
            "effectParams require the effectId they belong to"
        }
    }
}
