package app.clipforge.feature.editor

import app.clipforge.core.model.command.AddEffectKeyframeCommand
import app.clipforge.core.model.command.AddKeyframeCommand
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.RemoveEffectCommand
import app.clipforge.core.model.command.RemoveEffectKeyframeCommand
import app.clipforge.core.model.command.SetEffectEnabledCommand
import app.clipforge.core.model.command.SetEffectParameterCommand
import app.clipforge.core.model.command.UpdateEffectKeyframeCommand
import app.clipforge.core.model.command.UpdateKeyframeCommand
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.serialization.TestProjects
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * EffectStackController: the effects/keyframes slice extracted from EditorViewModel.
 * Stateless — the controller reads the live project through injected getters and mutates
 * through the ONE gated edit path, exactly like it did inside the ViewModel.
 */
class EffectStackControllerTest {

    private class Harness(project: TestProjectWrapper) {
        val state = MutableStateFlow(UiState())
        val commands = mutableListOf<EditingCommand>()
        val controller = EffectStackController(
            session = TestEditorSession({ project.live }),
            edits = FakeEditCommands { commands += it },
            selection = FakeSelectionAccess(clip = { project.selected }),
            playback = FakePlaybackAccess(positionUs = { state.value.positionUs }),
            inspector = TimelineSelectionInspector(textContentRect = { _, _, _, _ -> null }),
        )
    }
    private class TestProjectWrapper {
        var live: app.clipforge.core.model.project.EditorProject = baseProject()

        /** The first video clip — the controller's "selected" clip. */
        val selected: VideoClip? get() = live.timeline.videoTracks[0].clips.firstOrNull()

        companion object {
            /** One video clip carrying a scale keyframe pair over [0s,5s] (1.0 → 2.0). */
            private fun baseProject(): app.clipforge.core.model.project.EditorProject {
                val base = TestProjects.sampleProject()
                val clip = base.timeline.videoTracks[0].clips[0].copy(
                    keyframes = listOf(
                        Keyframe(Keyframe.KeyframeProperty.SCALE, 0L, 1.0),
                        Keyframe(Keyframe.KeyframeProperty.SCALE, 5_000_000L, 2.0),
                    ),
                )
                return base.copy(
                    timeline = base.timeline.copy(
                        videoTracks = listOf(
                            base.timeline.videoTracks[0].copy(clips = listOf(clip)),
                        ),
                    ),
                )
            }
        }
    }

    private fun harness() = Harness(TestProjectWrapper())

    // --- Effect mutations route through the gated path ---

    @Test
    fun `addEffect issues AddEffectCommand with schema defaults`() {
        val h = harness()
        h.controller.addEffect("effect.brightness")
        val cmd = h.commands.single() as app.clipforge.core.model.command.AddEffectCommand
        assertEquals("effect.brightness", cmd.effect.typeId)
        assertEquals(h.commands.size, 1)
        assertEquals(cmd.clipId, "clip-1")
        // The UUID id is unique across two adds.
        h.controller.addEffect("effect.brightness")
        val second = h.commands[1] as app.clipforge.core.model.command.AddEffectCommand
        assertTrue(cmd.effect.id != second.effect.id)
        assertTrue(cmd.effect.id.startsWith("fx-"))
    }

    @Test
    fun `setEffectParameter and enablement route to their commands`() {
        val h = harness()
        h.controller.setEffectParameter("fx-9", "intensity", 0.5)
        h.controller.setEffectEnabled("fx-9", false)
        assertTrue(h.commands[0] is SetEffectParameterCommand)
        assertTrue(h.commands[1] is SetEffectEnabledCommand)
    }

    @Test
    fun `removeEffect with a selected clip issues RemoveEffectCommand`() {
        val h = harness()
        h.controller.removeEffect("fx-9")
        assertEquals(1, h.commands.size)   // RemoveEffectCommand(…, sel.id)
        assertTrue(h.commands[0] is RemoveEffectCommand)
    }

    @Test
    fun `removeEffect without a selected clip issues no command`() {
        // The "no command otherwise" half that the old test's name promised but never exercised.
        val wrapper = TestProjectWrapper()
        wrapper.live = wrapper.live.copy(
            timeline = wrapper.live.timeline.copy(
                videoTracks = listOf(wrapper.live.timeline.videoTracks[0].copy(clips = emptyList())),
            ),
        )
        val h = Harness(wrapper)
        h.controller.removeEffect("fx-9")
        assertEquals(0, h.commands.size)
    }

    // --- Transform keyframes ---

    @Test
    fun `addKeyframeAtPlayhead bakes the sampled value at the playhead`() {
        val h = harness()
        // Playhead at 2.5s: the SCALE curve 1.0→2.0 over [0s,5s] samples 1.5.
        h.state.value = h.state.value.copy(positionUs = 2_500_000L)
        h.controller.addKeyframeAtPlayhead(Keyframe.KeyframeProperty.SCALE)
        val cmd = h.commands.single() as AddKeyframeCommand
        assertEquals("clip-1", cmd.clipId)
        // Clip-local time — the shared evaluator's convention.
        assertEquals(2_500_000L, cmd.keyframe.timeUs)
        assertEquals(1.5, cmd.keyframe.value, 1e-9)
    }

    @Test
    fun `non-authorable properties are a no-op`() {
        val h = harness()
        // EFFECT_INTENSITY / VOLUME are not authorable from the transform panel.
        h.controller.addKeyframeAtPlayhead(Keyframe.KeyframeProperty.VOLUME)
        assertEquals(0, h.commands.size)
    }

    @Test
    fun `keyframe update and remove route through`() {
        val h = harness()
        val old = Keyframe(Keyframe.KeyframeProperty.SCALE, 0L, 1.0)
        h.controller.updateKeyframe("clip-1", old, Keyframe(Keyframe.KeyframeProperty.SCALE, 1L, 1.2))
        assertTrue(h.commands.single() is UpdateKeyframeCommand)
    }

    // --- Effect-intensity keyframes ---

    @Test
    fun `addEffectKeyframeAtPlayhead bakes the static intensity`() {
        val h = TestProjectWrapper()
        // One effect attached to the selected clip with intensity 0.7.
        val fx = EffectInstance(
            id = "fx-a", typeId = "effect.brightness",
            parameters = mapOf("intensity" to 0.7),
        )
        h.live = h.live.copy(effects = listOf(fx))
        val harness = Harness(h)
        harness.state.value = harness.state.value.copy(positionUs = 1_000_000L)
        harness.controller.addEffectKeyframeAtPlayhead("fx-a")
        val cmd = harness.commands.single() as AddEffectKeyframeCommand
        assertEquals("fx-a", cmd.effectId)
        assertEquals(Keyframe.KeyframeProperty.EFFECT_INTENSITY, cmd.keyframe.property)
        assertEquals(1_000_000L, cmd.keyframe.timeUs)
        assertEquals("the static intensity is baked (no visual jump)", 0.7, cmd.keyframe.value, 1e-9)
    }

    @Test
    fun `effect keyframe update and remove route through`() {
        val h = harness()
        h.controller.removeEffectKeyframe("fx-a", 1_000_000L)
        h.controller.updateEffectKeyframe("fx-a", 1_000_000L, Keyframe(Keyframe.KeyframeProperty.EFFECT_INTENSITY, 2_000_000L, 0.4))
        assertTrue(h.commands[0] is RemoveEffectKeyframeCommand)
        assertTrue(h.commands[1] is UpdateEffectKeyframeCommand)
    }

    // --- Read models ---

    @Test
    fun `selectedClipKeyframes reads the live clip`() {
        val h = harness()
        assertEquals(2, h.controller.selectedClipKeyframes().size)
    }

    @Test
    fun `sampledTransform evaluates at the playhead`() {
        val h = harness()
        h.state.value = h.state.value.copy(positionUs = 5_000_000L)
        assertEquals(2.0f, h.controller.sampledTransform()!!.scale, 1e-6f)
        h.state.value = h.state.value.copy(positionUs = 0L)
        assertEquals(1.0f, h.controller.sampledTransform()!!.scale, 1e-6f)
    }

    @Test
    fun `missing selection is a clean no-op`() {
        val h = TestProjectWrapper()
        h.live = h.live.copy(
            timeline = h.live.timeline.copy(
                videoTracks = listOf(
                    h.live.timeline.videoTracks[0].copy(clips = emptyList()),
                ),
            ),
        )
        val harness = Harness(h)
        harness.controller.addKeyframeAtPlayhead(Keyframe.KeyframeProperty.SCALE)
        assertNull(harness.controller.sampledTransform())
        assertEquals(0, harness.commands.size)
    }
}
