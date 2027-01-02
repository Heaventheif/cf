package app.clipforge.feature.editor

import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.command.SetEffectParameterCommand
import app.clipforge.core.model.command.SetTransformCommand
import app.clipforge.core.model.command.SetVolumeCommand
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.rendering.TransientOverride
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.Masks

/**
 * TransientDragSessionTest: the VM-style gesture semantics against a REAL [EditingSession]
 * (the same history a committed slider enters) plus a recording preview seam — the
 * "fake-based" style of the editor package's pure tests (see TimelineSelectionInspectorTest)
 */
class TransientDragSessionTest {

    private val pushed = mutableListOf<TransientOverride?>()

    private fun clipTransformOf(project: app.clipforge.core.model.project.EditorProject) =
        project.timeline.videoTracks[0].clips[0].transform

    private fun session(project: app.clipforge.core.model.project.EditorProject) =
        EditingSession(project)

    private fun drag(commitSink: MutableList<EditingCommand>, session: EditingSession) =
        TransientDragSession(
            push = { pushed.add(it) },
            commit = { cmd -> commitSink.add(cmd); session.apply(cmd) },
        )

    private fun override(scale: Float) = TransientOverride(
        clipId = "clip-1",
        transform = Transform(positionX = 0.5f, positionY = 0.5f, scale = scale),
    )

    // the required gesture: 50 updates, one commit, one undo entry

    @Test
    fun `fifty updates then one commit produce exactly one history entry and undo restores the pre-drag value`() {
        val before = TestProjects.sampleProject().let { p ->
            p.copy(timeline = p.timeline.copy(
                videoTracks = p.timeline.videoTracks.map { t ->
                    t.copy(clips = t.clips.map { c -> c.copy(transform = Transform(positionX = 0.5f, scale = 1f)) })
                },
            ))
        }
        val session = session(before)
        assertFalse(session.canUndo)          // 0 entries before the drag

        val commits = mutableListOf<EditingCommand>()
        val drag = drag(commits, session)

        drag.begin("clip-1")
        repeat(50) { i -> drag.update(override(scale = 1f + i * 0.02f)) }
        drag.commit()

        // Exactly ONE command was dispatched for the whole gesture...
        assertEquals(1, commits.size)
        assertTrue(commits.single() is SetTransformCommand)
        // ...the preview saw the live values, and the null that ends the gesture.
        assertEquals(override(scale = 1f + 49 * 0.02f), pushed[pushed.size - 2])
        assertNull(pushed.last())

        // Exactly one history entry: canUndo flips ON at the commit...
        assertTrue(session.canUndo)
        // ...the project carries the LAST live value (not the first)...
        assertEquals(1.98f, clipTransformOf(session.project).scale, 1e-6f)
        // ...and ONE undo restores the pre-drag value and flips it OFF again
        // (a second entry would leave canUndo true).
        session.undo()
        assertEquals(1f, clipTransformOf(session.project).scale, 1e-6f)
        assertEquals(0.5f, clipTransformOf(session.project).positionX)
        assertFalse(session.canUndo)
    }

    // commit chooses the one existing command per gesture kind

    @Test
    fun `effect param gesture commits one SetEffectParameterCommand`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val drag = drag(commits, session)
        drag.update(TransientOverride("clip-1", effectParams = mapOf("intensity" to 0.75f), effectId = "fx-9"))
        drag.update(TransientOverride("clip-1", effectParams = mapOf("intensity" to 0.9f), effectId = "fx-9"))
        drag.commit()
        val cmd = commits.single() as SetEffectParameterCommand
        assertEquals("fx-9", cmd.effectId)
        assertEquals("intensity", cmd.parameterKey)
        assertEquals(0.9, cmd.value, 1e-6)   // 0.9f -> Double is 0.89999997615…; Float precision
    }

    @Test
    fun `volume gesture commits one SetVolumeCommand`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val drag = drag(commits, session)
        drag.update(TransientOverride("clip-1", volume = 0.5f))
        drag.update(TransientOverride("clip-1", volume = 0.25f))
        drag.commit()
        assertEquals(SetVolumeCommand("clip-1", 0.25), commits.single())
    }

    // cancel / switching clips

    @Test
    fun `cancel drops the gesture without a command and clears the override`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val drag = drag(commits, session)
        drag.begin("clip-1")
        drag.update(override(scale = 2f))
        drag.cancel()
        assertTrue(commits.isEmpty())
        assertFalse(session.canUndo)
        assertNull(pushed.last())
        // The project never saw the drag.
        assertEquals(1f, clipTransformOf(session.project).scale, 1e-6f)
    }

    @Test
    fun `beginning a drag for another clip cancels the in-flight gesture`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val drag = drag(commits, session)
        drag.update(override(scale = 2f))
        drag.begin("clip-other")
        assertTrue(commits.isEmpty())
        assertFalse(session.canUndo)
        assertNull(pushed.last())
        assertEquals("clip-other", drag.clipId)
        // Committing the new (empty) gesture dispatches nothing.
        drag.commit()
        assertTrue(commits.isEmpty())
        assertFalse(session.canUndo)
    }

    @Test
    fun `updates for another clip mid-gesture restart the gesture on that clip`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val drag = drag(commits, session)
        drag.update(TransientOverride("clip-1", volume = 0.5f))
        drag.update(TransientOverride("clip-2", volume = 1.5f))
        drag.commit()
        assertEquals(listOf(SetVolumeCommand("clip-2", 1.5)), commits)
        // The first gesture's values were cleared (push null) before the new
        // one began: [override(clip-1), null(cancel), override(clip-2), null(commit)].
        assertNull(pushed[pushed.size - 3])
    }

    @Test
    fun `commit without live values is a no-op`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val drag = drag(commits, session)
        drag.begin("clip-1")
        drag.commit()
        drag.commit()
        assertTrue(commits.isEmpty())
        assertFalse(session.canUndo)
        // Nothing was ever pushed to the preview.
        assertTrue(pushed.isEmpty())
    }

    @Test
    fun `double commit and double cancel are inert`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val drag = drag(commits, session)
        drag.update(override(scale = 2f))
        drag.commit()
        drag.commit()
        drag.cancel()
        drag.cancel()
        assertEquals(1, commits.size)
        assertTrue(session.canUndo)
    }

    // the wiring throttle: one update per frame (conflated channel)

    @Test
    fun `conflated channel keeps only the newest override - one per frame`() {
        val channel = Channel<TransientOverride?>(Channel.CONFLATED)
        // A whole frame's worth of slider events arrives before the preview
        // can consume one — only the NEWEST survives.
        repeat(50) { i -> channel.trySend(override(scale = 1f + i * 0.01f)) }
        val first = channel.tryReceive().getOrNull()
        val second = channel.tryReceive().getOrNull()   // already drained: nothing pending
        assertEquals(override(scale = 1f + 49 * 0.01f), first)
        assertNull(second)
        // The gesture end (null) is forwarded in ORDER after the last value.
        channel.trySend(null)
        assertNull(channel.tryReceive().getOrNull())
        assertTrue(channel.isEmpty)
    }

    // ───────────────────── P2.8: keyframe-aware transform commit routing ─────────────────────

    @Test
    fun `a transform drag routes through the keyframe-aware commit when the hook is set`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val keyframeAware = mutableListOf<Pair<String, Transform>>()
        val drag = TransientDragSession(
            push = { pushed.add(it) },
            commit = { cmd -> commits.add(cmd); session.apply(cmd) },
            commitTransform = { clipId, transform -> keyframeAware.add(clipId to transform) },
        )

        drag.update(override(scale = 2f))
        drag.commit()

        // Routed through the hook — NOT the plain SetTransformCommand path.
        assertEquals(1, keyframeAware.size)
        assertEquals("clip-1", keyframeAware.single().first)
        assertEquals(2f, keyframeAware.single().second.scale, 1e-5f)
        assertTrue(commits.isEmpty())
        // The override was cleared (preview returns to project state).
        assertNull(pushed.last())
    }

    @Test
    fun `non-transform gestures keep the plain command path even with the hook set`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val keyframeAware = mutableListOf<Pair<String, Transform>>()
        val drag = TransientDragSession(
            push = { pushed.add(it) },
            commit = { cmd -> commits.add(cmd); session.apply(cmd) },
            commitTransform = { clipId, transform -> keyframeAware.add(clipId to transform) },
        )

        drag.update(
            TransientOverride(clipId = "clip-1", volume = 0.4f),
        )
        drag.commit()

        assertEquals(1, commits.size)
        assertTrue(keyframeAware.isEmpty())
        assertTrue(commits.single() is SetVolumeCommand)
    }

    @Test
    fun `a transform drag with NO hook keeps the plain SetTransformCommand path`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val drag = drag(commits, session)

        drag.update(override(scale = 1.7f))
        drag.commit()

        assertEquals(1, commits.size)
        assertTrue(commits.single() is SetTransformCommand)
    }

    // ───────── NO-BLIND-CONTROLS: the new live-drag kinds commit through their hooks ─────────

    @Test
    fun `a mask drag commits through the extra hook with the encoded mask`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val extras = mutableListOf<Triple<String, String, kotlinx.serialization.json.JsonElement?>>()
        val drag = TransientDragSession(
            push = { pushed.add(it) },
            commit = { cmd -> commits.add(cmd); session.apply(cmd) },
            commitExtra = { clipId, key, value -> extras.add(Triple(clipId, key, value)) },
        )

        val mask = app.clipforge.core.model.rendering.Masks.Mask(
            shape = app.clipforge.core.model.rendering.Masks.Mask.Shape.ELLIPSE,
            centerX = 0.4f, centerY = 0.6f, halfWidth = 0.2f, halfHeight = 0.2f, feather = 0.1,
        )
        drag.update(
            TransientOverride(clipId = "clip-1", mask = mask, hasMask = true),
        )
        drag.commit()

        // ONE extra write, keyed "mask", carrying the encoded geometry — and the live push
        // ended with the null that clears the preview override.
        assertEquals(1, extras.size)
        assertEquals("clip-1" to "mask", extras.single().first to extras.single().second)
        assertTrue(extras.single().third != null)
        assertEquals(null, pushed.last())
    }

    @Test
    fun `a chroma drag commits through the extra hook with the encoded settings`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val extras = mutableListOf<Triple<String, String, kotlinx.serialization.json.JsonElement?>>()
        val drag = TransientDragSession(
            push = { pushed.add(it) },
            commit = { cmd -> commits.add(cmd); session.apply(cmd) },
            commitExtra = { clipId, key, value -> extras.add(Triple(clipId, key, value)) },
        )

        drag.update(
            TransientOverride(
                clipId = "clip-1",
                chromaKey = app.clipforge.core.model.rendering.ChromaKey.Settings(tolerance = 0.5),
                hasChromaKey = true,
            ),
        )
        drag.commit()

        assertEquals(1, extras.size)
        assertEquals("chromaKey", extras.single().second)
        assertTrue(extras.single().third != null)
    }

    @Test
    fun `a text-style drag commits through the text hook`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val styles = mutableListOf<Pair<String, app.clipforge.core.model.project.TextStyle>>()
        val drag = TransientDragSession(
            push = { pushed.add(it) },
            commit = { cmd -> commits.add(cmd); session.apply(cmd) },
            commitTextStyle = { clipId, style -> styles.add(clipId to style) },
        )

        val style = app.clipforge.core.model.project.TextStyle(fontSizeSp = 44f, bold = false)
        drag.update(TransientOverride(clipId = "clip-1", textStyle = style))
        drag.commit()

        assertEquals(listOf("clip-1" to style), styles)
        assertEquals(null, pushed.last())
    }

    @Test
    fun `a transition-duration drag commits through the duration hook with the dragged edge`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val durations = mutableListOf<Pair<Boolean, Long>>()
        val drag = TransientDragSession(
            push = { pushed.add(it) },
            commit = { cmd -> commits.add(cmd); session.apply(cmd) },
            commitTransitionDuration = { isIncoming, durationUs -> durations.add(isIncoming to durationUs) },
        )

        drag.update(
            TransientOverride(
                clipId = "clip-1",
                transitionDurationUs = 1_200_000L,
                transitionIsIncoming = true,
            ),
        )
        drag.commit()

        assertEquals(listOf(true to 1_200_000L), durations)
        assertEquals(null, pushed.last())
    }

    @Test
    fun `the new override kinds leave the plain command path untouched when no hook fires`() {
        val session = session(TestProjects.sampleProject())
        val commits = mutableListOf<EditingCommand>()
        val drag = drag(commits, session)

        // A volume drag (no new-kind fields set) still lands as ONE SetVolumeCommand.
        drag.update(TransientOverride(clipId = "clip-1", volume = 0.75f))
        drag.commit()

        assertEquals(1, commits.size)
        assertTrue(commits.single() is SetVolumeCommand)
    }


    @Test
    fun `a background-removal drag commits through the extras hook`() {
        val session = session(TestProjects.sampleProject())
        val extras = mutableListOf<Triple<String, String, kotlinx.serialization.json.JsonElement?>>()
        val drag = TransientDragSession(
            push = { pushed.add(it) },
            commit = { cmd -> session.apply(cmd) },
            commitExtra = { clipId, key, value -> extras.add(Triple(clipId, key, value)) },
        )
        drag.update(
            TransientOverride(
                clipId = "clip-1",
                backgroundRemoval = app.clipforge.core.model.rendering.BackgroundRemoval.Settings(threshold = 0.3),
                hasBackgroundRemoval = true,
            ),
        )
        drag.commit()
        assertEquals(1, extras.size)
        assertEquals("backgroundRemoval", extras.single().second)
        val settings = app.clipforge.core.model.rendering.BackgroundRemoval.decode(extras.single().third)
        assertEquals(0.3, settings!!.threshold, 1e-9)
    }
}
