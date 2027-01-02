package app.clipforge.media.effects

import app.clipforge.core.model.command.AddEffectCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.command.ReorderEffectCommand
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.media.export.ExportBackendRouter
import app.clipforge.media.export.TransformerExportService
import app.clipforge.media.rendering.RenderScene
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * WP2: ONE source of truth for the effect-chain order — clip.effectIds. ReorderEffectCommand
 * reorders clip.effectIds; every consumer (RenderScene/preview, Transformer export, backend
 * router) must follow THE SAME order, resolved against project.effects.
 */
class EffectOrderSingleSourceTest {

    /** project.effects order: brightness FIRST, contrast SECOND; clip.effectIds order: the reverse. */
    private fun projectWithReversedChain(): EditorProject {
        val base = TestProjects.sampleProject()
        val brightness = EffectInstance(id = "fx-brightness", typeId = "effect.brightness", parameters = mapOf("intensity" to 0.5))
        val contrast = EffectInstance(id = "fx-contrast", typeId = "effect.contrast", parameters = mapOf("intensity" to 0.5))
        val clip = base.timeline.videoTracks[0].clips[0].copy(effectIds = listOf("fx-contrast", "fx-brightness"))
        return base.copy(
            effects = listOf(brightness, contrast),
            timeline = base.timeline.copy(
                videoTracks = listOf(base.timeline.videoTracks[0].copy(clips = listOf(clip))),
            ),
        )
    }

    private fun typeIds(chain: List<EffectInstance>) = chain.map { it.typeId }

    @Test
    fun `RenderScene chain follows clip effectIds order`() {
        val layers = RenderScene.buildAt(projectWithReversedChain(), 1_000_000L)
        assertEquals(1, layers.size)
        assertEquals(
            listOf("effect.contrast", "effect.brightness"),
            typeIds(layers.single().effects),
        )
    }

    @Test
    fun `Transformer plan input follows clip effectIds order`() {
        val p = projectWithReversedChain()
        assertEquals(
            listOf("effect.contrast", "effect.brightness"),
            typeIds(TransformerExportService.clipEffectsStatic(p, "clip-1")),
        )
    }

    @Test
    fun `router chain follows clip effectIds order`() {
        // A brightness BETWEEN stock effects makes the fixed-sequence fold order-incapable
        // only if the chain really is [contrast, brightness] (brightness no longer commutes
        // from the front). The router must see the CLIP's order, not project.effects'.
        val p = projectWithReversedChain()
        val routing = ExportBackendRouter.route(p, caps = null)
        // The clip order [contrast, brightness] is NOT the accepted order
        // [brightness, contrast, saturation...] → order-incapable → forced to GL composition.
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
    }

    @Test
    fun `reorder flips every consumer consistently`() {
        val base = TestProjects.sampleProject()
        val session = EditingSession(base)
        val brightness = EffectInstance(id = "fx-brightness", typeId = "effect.brightness", parameters = mapOf("intensity" to 0.5))
        val contrast = EffectInstance(id = "fx-contrast", typeId = "effect.contrast", parameters = mapOf("intensity" to 0.5))
        session.apply(AddEffectCommand(effect = brightness, clipId = "clip-1"))
        session.apply(AddEffectCommand(effect = contrast, clipId = "clip-1"))
        val before = session.project
        assertEquals(listOf("fx-brightness", "fx-contrast"), before.timeline.videoTracks[0].clips[0].effectIds)

        // Move contrast UP (in front of brightness).
        session.apply(ReorderEffectCommand("fx-contrast", "clip-1", up = true))
        val after = session.project
        assertEquals(listOf("fx-contrast", "fx-brightness"), after.timeline.videoTracks[0].clips[0].effectIds)

        // All three consumers see the NEW order.
        assertEquals(
            listOf("effect.contrast", "effect.brightness"),
            typeIds(RenderScene.buildAt(after, 1_000_000L).single().effects),
        )
        assertEquals(
            listOf("effect.contrast", "effect.brightness"),
            typeIds(TransformerExportService.clipEffectsStatic(after, "clip-1")),
        )

        // Undo restores the previous order everywhere.
        val undone = session.undo()
        assertEquals(
            listOf("effect.brightness", "effect.contrast"),
            typeIds(RenderScene.buildAt(undone, 1_000_000L).single().effects),
        )
        assertEquals(
            listOf("effect.brightness", "effect.contrast"),
            typeIds(TransformerExportService.clipEffectsStatic(undone, "clip-1")),
        )
    }

    @Test
    fun `behavior kept when clip order already equals project effects order`() {
        val base = TestProjects.sampleProject()
        val brightness = EffectInstance(id = "fx-brightness", typeId = "effect.brightness", parameters = mapOf("intensity" to 0.5))
        val contrast = EffectInstance(id = "fx-contrast", typeId = "effect.contrast", parameters = mapOf("intensity" to 0.5))
        val clip = base.timeline.videoTracks[0].clips[0].copy(effectIds = listOf("fx-brightness", "fx-contrast"))
        val p = base.copy(
            effects = listOf(brightness, contrast),
            timeline = base.timeline.copy(videoTracks = listOf(base.timeline.videoTracks[0].copy(clips = listOf(clip)))),
        )
        assertEquals(
            listOf("effect.brightness", "effect.contrast"),
            typeIds(RenderScene.buildAt(p, 1_000_000L).single().effects),
        )
        assertEquals(
            listOf("effect.brightness", "effect.contrast"),
            typeIds(TransformerExportService.clipEffectsStatic(p, "clip-1")),
        )
        // And this accepted order stays on the Transformer path (not order-incapable).
        assertEquals(
            app.clipforge.media.api.ExportBackendKind.TRANSFORMER,
            ExportBackendRouter.route(p, caps = null).backend,
        )
    }
}
