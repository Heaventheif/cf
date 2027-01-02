package app.clipforge.media.rendering.gl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.Canvas as ProjectCanvas
import app.clipforge.media.rendering.CompositionEngine
import app.clipforge.media.rendering.RenderScene
import app.clipforge.media.rendering.TextRenderer
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import app.clipforge.core.model.animation.KeyframeEvaluator

/**
 * The text-texture cache-key fix: the KEY is the stable clip id ("text:<id>"); the clip's
 * hashCode rides ONLY as the version. The old key embedded the hash, so every edit minted a
 * new GL texture (and orphaned the old one), and textRenderer.render ran EVERY frame because
 * nothing peeked before rendering. These tests observe both: texture allocations (via an
 * injected fake Gl) and render calls (via a counting TextRenderer).
 */
@RunWith(RobolectricTestRunner::class)
class SceneTextureProviderTextCacheTest {

    /** In-memory GlTextureCache.Gl: hands out ids 1..n and COUNTS allocations/uploads/deletes. */
    private class CountingGl : GlTextureCache.Gl {
        var allocated = 0
        var uploaded = 0
        var deleted = 0
        private var next = 100

        override fun genTexture(): Int { allocated++; return next++ }

        override fun deleteTexture(id: Int) { deleted++ }

        override fun upload(id: Int, bitmap: Bitmap) { uploaded++ }
    }

    /** TextRenderer double: mirrors the blank-text rule and COUNTS renders. */
    private class CountingTextRenderer(context: Context) : TextRenderer(context) {
        var renders = 0
            private set

        override fun render(clip: TextClip, canvasWidth: Int, canvasHeight: Int, isSubtitle: Boolean): Bitmap? {
            if (clip.text.isBlank() || canvasWidth <= 0) return null   // the real renderer's rule
            renders++
            return Bitmap.createBitmap(
                max(4, canvasWidth / 4), max(4, canvasHeight / 4), Bitmap.Config.ARGB_8888,
            ).apply { eraseColor(Color.WHITE) }
        }
    }

    private val context: Context = RuntimeEnvironment.application
    private val gl = CountingGl()
    private val textRenderer = CountingTextRenderer(context)
    private val cache = GlTextureCache(gl = gl)
    private val provider = SceneTextureProvider(
        context = context,
        textureCache = cache,
        textRenderer = textRenderer,
    )

    private fun projectWith(text: String): EditorProject {
        val clip = TextClip(id = "text-1", trackId = "text-track-1", text = text)
        val track = TextTrack(id = "text-track-1", clips = listOf(clip))
        return EditorProject(
            metadata = ProjectMetadata(
                projectId = "p1", name = "text-cache-test",
                createdAt = 1_700_000_000_000L, updatedAt = 1_700_000_000_000L,
            ),
            timeline = Timeline(textTracks = listOf(track)),
            canvas = ProjectCanvas.from(ProjectCanvas.AspectRatio.R16_9),
        )
    }

    private fun textLayer() = RenderScene.Layer(
        clipId = "text-1",
        kind = CompositionEngine.Layer.Kind.TEXT,
        z = 1,
        rect = RenderScene.Rect(0f, 0f, 1f, 1f),
        transform = app.clipforge.core.model.animation.KeyframeEvaluator.TransformSample(
            positionX = 0.5, positionY = 0.5, scale = 1.0, rotationDegrees = 0.0, opacity = 1.0,
        ),
        // The Layer in the render path carries normalized fields the provider does not read —
        // defaults keep this construction minimal.
    )

    @Test
    @Config(sdk = [36])
    fun `same text clip across frames renders once and allocates one texture`() {
        val project = projectWith("hello")
        val layer = textLayer()
        // Frame 1: miss → render + upload; frames 2..10: peek hit → NO render, NO upload.
        repeat(10) {
            provider.obtainBlocking(project, layer, 1920, 1080)
        }
        assertEquals("render must run ONCE (peek skips the bitmap)", 1, textRenderer.renders)
        assertEquals("one GL texture for one clip", 1, gl.allocated)
        assertEquals("one upload for one clip", 1, gl.uploaded)
        assertEquals(0, gl.deleted)
    }

    @Test
    @Config(sdk = [36])
    fun `edit reuses the SAME texture id and uploads exactly once more`() {
        val project = projectWith("hello")
        val layer = textLayer()
        val first = provider.obtainBlocking(project, layer, 1920, 1080)!!
        val edited = projectWith("hello — edited (v2)")
        val second = provider.obtainBlocking(edited, layer, 1920, 1080)!!
        // THE regression: the old key "text:id:hash" minted a NEW texture per edit. Now the id
        // is stable and only the version moved → the SAME texture id is REUSED (no new
        // allocation, no delete) with exactly one extra upload.
        assertEquals("edit must REUSE the texture id", first.id, second.id)
        assertEquals("one allocation serves both versions", 1, gl.allocated)
        assertEquals(2, gl.uploaded)
        assertEquals(0, gl.deleted)
    }

    @Test
    @Config(sdk = [36])
    fun `blank text renders nothing and allocates nothing`() {
        val project = projectWith("   ")
        val tex = provider.obtainBlocking(project, textLayer(), 1920, 1080)
        assertEquals(null, tex)
        assertEquals(0, textRenderer.renders)
        assertEquals(0, gl.allocated)
    }

    @Test
    @Config(sdk = [36])
    fun `a project copy with an edited clip re-renders but still reuses the texture`() {
        val project = projectWith("hello")
        val layer = textLayer()
        repeat(5) { provider.obtainBlocking(project, layer, 1920, 1080) }
        // The REAL edit flow: applyProject gets a project COPY with a modified clip (same id,
        // new hash). A stale index would keep serving the OLD clip object forever.
        val edited = project.copy(
            timeline = project.timeline.copy(
                textTracks = listOf(
                    TextTrack(
                        id = "text-track-1",
                        clips = listOf(
                            TextClip(id = "text-1", trackId = "text-track-1", text = "hello v2"),
                        ),
                    ),
                ),
            ),
        )
        val second = provider.obtainBlocking(edited, layer, 1920, 1080)!!
        assertEquals("edited clip must re-render (version moved)", 2, textRenderer.renders)
        assertEquals("the SAME texture id serves the edited clip (no new allocation)", 1, gl.allocated)
        assertTrue(second.id > 0)
    }
}
