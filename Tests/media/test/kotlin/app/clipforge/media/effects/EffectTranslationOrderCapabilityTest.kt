package app.clipforge.media.effects

import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * EffectTranslation.canTranslateInOrder — the pure ORDER-CAPABILITY check the router uses to
 * decide whether a clip's effect chain can run on the Media3 Transformer backend.
 *
 * THE defect: [EffectTranslation.planFor] emits a FIXED sequence regardless of the user's order —
 * [brightness / temperature-tint slot in chain position] → contrast → saturation → then ONE
 * CustomShaderEffect for blur/sharpen/vignette/colorgrade — and keeps only the LAST of repeated
 * contrast/saturation entries. Brightness is ADDITIVE (like the preview), so it does NOT commute
 * with contrast: [contrast, brightness] exports as [brightness, contrast]. A chain like
 * [blur, brightness], [contrast, brightness] or [contrast, blur, contrast] therefore cannot be
 * expressed and would render differently from the preview.
 *
 * Such chains must route to the GL composition backend instead of rendering wrong.
 */
class EffectTranslationOrderCapabilityTest {

    private fun fx(id: String, typeId: String, intensity: Double = 0.5, enabled: Boolean = true) =
        EffectInstance(
            id = id, typeId = typeId,
            parameters = mapOf("intensity" to intensity),
            enabled = enabled,
        )

    // ───────────────────── translatable chains ─────────────────────

    @Test
    fun `empty chain is translatable`() {
        assertTrue(EffectTranslation.canTranslateInOrder(emptyList()))
    }

    @Test
    fun `stock chains already in the emitted order are translatable`() {
        // Emitted order: [brightness (chain position)] → contrast → saturation → shader family.
        // The stock effects must all PRECEDE the shader family (temperature/tint/blur/…),
        // because the emitter appends the shader family LAST — a stock effect after it
        // would be reordered in the export and diverge from the preview.
        listOf(
            listOf(fx("a", "effect.brightness")),
            listOf(fx("a", "effect.brightness"), fx("b", "effect.contrast")),
            // All stock effects first, then the additive family: expressible as-is.
            listOf(
                fx("a", "effect.brightness"), fx("b", "effect.contrast"),
                fx("c", "effect.saturation"),
                fx("d", "effect.temperature"), fx("e", "effect.tint"),
            ),
            // temperature + tint adjacent with NO stock effect after them.
            listOf(
                fx("a", "effect.temperature"), fx("b", "effect.tint"),
            ),
            listOf(fx("a", "effect.contrast"), fx("b", "effect.saturation")),
        ).forEach { chain ->
            assertTrue("chain $chain", EffectTranslation.canTranslateInOrder(chain))
        }
    }

    @Test
    fun `a stock effect AFTER the shader family is not translatable`() {
        // The emitter runs the shader family LAST; a contrast/saturation that the preview
        // applies AFTER temperature/tint would run BEFORE it in the export — different
        // pixels. These must route to the GL composition backend.
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(
                    fx("a", "effect.brightness"), fx("b", "effect.temperature"),
                    fx("c", "effect.tint"), fx("d", "effect.contrast"),
                    fx("e", "effect.saturation"),
                ),
            ),
        )
        assertFalse(
            "shader family first, then brightness — reorder diverges from the preview",
            EffectTranslation.canTranslateInOrder(
                listOf(
                    fx("a", "effect.temperature"), fx("b", "effect.tint"),
                    fx("c", "effect.brightness"),
                ),
            ),
        )
    }

    @Test
    fun `contrast before brightness is not translatable - additive brightness does not commute`() {
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.contrast"), fx("b", "effect.brightness")),
            ),
        )
    }

    @Test
    fun `saturation before contrast or brightness is not translatable`() {
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.saturation"), fx("b", "effect.contrast")),
            ),
        )
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.saturation"), fx("b", "effect.brightness")),
            ),
        )
        // Saturation BEFORE the shader family IS the emitted order (stock first, shader
        // family last) — expressible, not a routing violation.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.saturation"), fx("b", "effect.temperature")),
            ),
        )
    }

    @Test
    fun `a brightness between temperature and tint is not translatable`() {
        // planFor folds temperature+tint into ONE slot at the temperature's position, which
        // would move the tint BEFORE the brightness.
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(
                    fx("a", "effect.temperature"), fx("b", "effect.brightness"),
                    fx("c", "effect.tint"),
                ),
            ),
        )
    }

    @Test
    fun `a zero-intensity temperature still reserves the slot position`() {
        // planFor reserves the RGB slot even at intensity 0 -> [temp(0), brightness, tint]
        // folds the tint in front of the brightness.
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(
                    fx("a", "effect.temperature", intensity = 0.0),
                    fx("b", "effect.brightness"),
                    fx("c", "effect.tint"),
                ),
            ),
        )
    }

    @Test
    fun `zero-offset brightness is absent for ordering purposes`() {
        // planFor emits nothing for a 0 offset, so it cannot break the order.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.contrast"), fx("b", "effect.brightness", intensity = 0.0)),
            ),
        )
    }

    @Test
    fun `gl-only chains are translatable`() {
        // A pure blur/sharpen/vignette/colorgrade chain renders through CustomShaderEffect
        // in the chain's own order — nothing to interleave with.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.blur"), fx("b", "effect.sharpen")),
            ),
        )
    }

    @Test
    fun `stock effects followed by gl-only effects are translatable`() {
        // The Transformer pipeline applies stock effects BEFORE the custom shader — the
        // canonical order (stock first) is exactly what the fixed sequence renders.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(
                    fx("a", "effect.brightness"), fx("b", "effect.contrast"),
                    fx("c", "effect.blur"),
                ),
            ),
        )
    }

    @Test
    fun `disabled effects are ignored`() {
        // A disabled contrast AFTER a blur would break the order, but disabled effects never
        // render — the chain is what the user sees, and that is translatable.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(
                    fx("a", "effect.blur"),
                    fx("b", "effect.contrast", enabled = false),
                ),
            ),
        )
        // A disabled duplicate does not count as an overwrite either.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(
                    fx("a", "effect.contrast"),
                    fx("b", "effect.contrast", enabled = false),
                ),
            ),
        )
    }

    @Test
    fun `zero-intensity contrast or saturation is absent for ordering purposes`() {
        // planFor drops intensity-0 contrast/saturation entries (no-op) — they neither
        // participate in the order nor overwrite anything.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(
                    fx("a", "effect.blur"), fx("b", "effect.contrast", intensity = 0.0),
                ),
            ),
        )
    }

    // ───────────────────── NOT translatable: order ─────────────────────

    @Test
    fun `a gl-only effect before a stock effect is not translatable`() {
        // [blur, brightness]: the Transformer pipeline renders stock FIRST then the custom
        // shader — the user's order (blur, then brightness) is the opposite and renders
        // differently from the preview (which honors the chain order).
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.blur"), fx("b", "effect.brightness")),
            ),
        )
    }

    @Test
    fun `interleaved stock and gl-only effects are not translatable`() {
        // [brightness, blur, contrast]: contrast must run AFTER blur in the user's order,
        // but the fixed sequence always renders it before the custom shader.
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(
                    fx("a", "effect.brightness"), fx("b", "effect.blur"),
                    fx("c", "effect.contrast"),
                ),
            ),
        )
    }

    @Test
    fun `gl-only between two stock effects is not translatable`() {
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(
                    fx("a", "effect.saturation"), fx("b", "effect.vignette"),
                    fx("c", "effect.brightness"),
                ),
            ),
        )
    }

    // ───────────────────── NOT translatable: duplicates ─────────────────────

    @Test
    fun `duplicate contrast entries are not translatable`() {
        // Two contrast effects in one chain: planFor keeps only the LAST one — the first
        // silently vanishes. The GL path renders both in sequence.
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.contrast"), fx("b", "effect.contrast")),
            ),
        )
    }

    @Test
    fun `duplicate saturation entries are not translatable`() {
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.saturation"), fx("b", "effect.saturation")),
            ),
        )
    }

    @Test
    fun `contrast plus saturation is not a duplicate`() {
        // One contrast AND one saturation is the normal foldable case — NOT a duplicate.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.contrast"), fx("b", "effect.saturation")),
            ),
        )
    }

    @Test
    fun `duplicate contrast across a gl-only effect is not translatable`() {
        // Both defects at once: duplicate AND out of order.
        assertFalse(
            EffectTranslation.canTranslateInOrder(
                listOf(
                    fx("a", "effect.contrast"), fx("b", "effect.blur"),
                    fx("c", "effect.contrast"),
                ),
            ),
        )
    }

    @Test
    fun `duplicate brightness is translatable`() {
        // Each brightness stays its OWN additive entry in chain position (nothing is
        // overwritten), so repeated brightness keeps the preview's order exactly.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.brightness"), fx("b", "effect.brightness")),
            ),
        )
    }

    @Test
    fun `duplicate temperature and tint are translatable`() {
        // Same RGB slot: gains multiply and the slot keeps the first one's position.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.temperature"), fx("b", "effect.temperature")),
            ),
        )
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.tint"), fx("b", "effect.tint")),
            ),
        )
    }

    // ───────────────────── unknown types ─────────────────────

    @Test
    fun `unknown effect types are ignored for ordering`() {
        // planFor ignores anything it does not map (custom plugin ids, future types) — the
        // capability check must agree: an unknown type never affects the translatable order.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(fx("a", "effect.custom-plugin"), fx("b", "effect.contrast")),
            ),
        )
    }
}
