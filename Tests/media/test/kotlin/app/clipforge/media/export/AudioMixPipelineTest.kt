package app.clipforge.media.export

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Characterization tests for the Phase 7 audio mixdown split: the anti-alias filter state
 * machine (bypass, box average, window reset) and the render orchestration early-exit and
 * zero-length skip behavior.
 */
@RunWith(RobolectricTestRunner::class)
class AudioMixPipelineTest {

    @Test
    fun `anti-alias window is bypass up to step one, rounds up, and caps at 64`() {
        assertEquals(1, AudioMixResampler.antiAliasWindow(0.5))
        assertEquals(1, AudioMixResampler.antiAliasWindow(1.0))
        assertEquals(2, AudioMixResampler.antiAliasWindow(1.0001))
        assertEquals(2, AudioMixResampler.antiAliasWindow(2.0))
        assertEquals(64, AudioMixResampler.antiAliasWindow(64.9))
        assertEquals(64, AudioMixResampler.antiAliasWindow(100.0))
        // The public seam delegates to the same policy.
        assertEquals(AudioMixResampler.antiAliasWindow(3.5), AudioMixdown.antiAliasWindow(3.5))
    }

    @Test
    fun `filter is a bit-exact bypass when the step does not downsample`() {
        val filter = AntiAliasFilter(1.0)
        assertEquals(1, filter.window)
        filter.push(0.25f, -0.5f)
        assertEquals(0.25f, filter.outL, 0f)
        assertEquals(-0.5f, filter.outR, 0f)
        filter.push(1.7f, -2.3f)
        assertEquals(1.7f, filter.outL, 0f)
        assertEquals(-2.3f, filter.outR, 0f)
    }

    @Test
    fun `filter averages the window and keeps a rolling average`() {
        val filter = AntiAliasFilter(2.0)
        assertEquals(2, filter.window)
        filter.push(1f, 2f)
        assertEquals(1f, filter.outL, 1e-6f)   // warm-up: count 1
        assertEquals(2f, filter.outR, 1e-6f)
        filter.push(3f, 4f)
        assertEquals(2f, filter.outL, 1e-6f)   // (1 + 3) / 2
        assertEquals(3f, filter.outR, 1e-6f)
        filter.push(5f, 6f)
        assertEquals(4f, filter.outL, 1e-6f)   // (3 + 5) / 2
        assertEquals(5f, filter.outR, 1e-6f)
    }

    @Test
    fun `configure keeps the running average for the same window and resets on a new window`() {
        val filter = AntiAliasFilter(2.0)
        filter.push(1f, 1f)
        filter.push(3f, 3f)
        filter.configure(2.5)   // still window 3? ceil(2.5)=3: window changes 2 -> 3
        assertEquals(3, filter.window)
        filter.push(5f, 5f)     // fresh window: first sample is the raw input
        assertEquals(5f, filter.outL, 1e-6f)

        filter.configure(3.1)   // still ceil=4? 3.1 -> 4, another reset
        assertEquals(4, filter.window)
        filter.push(7f, 7f)
        assertEquals(7f, filter.outL, 1e-6f)

        filter.configure(3.2)   // same window 4: state is kept
        filter.push(9f, 9f)
        assertEquals(8f, filter.outL, 1e-6f)
    }

    @Test
    fun `render returns false without creating output for empty items or non-positive duration`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dir = File(context.cacheDir, "audio-mix-pipeline-test").apply { mkdirs() }
            val out = File(dir, "empty.wav")
            assertFalse(AudioMixdown.render(context, emptyList(), 1_000_000L, out))
            assertFalse(out.exists())

            val item = AudioMixdown.Contribution(
                uri = "unused.m4a",
                sourceInUs = 0L, sourceOutUs = 1_000_000L,
                startUs = 0L, durationUs = 1_000_000L,
                speed = 1.0, volume = 1.0,
            )
            assertFalse(AudioMixdown.render(context, listOf(item), 0L, out))
            assertFalse(out.exists())
        }

    @Test
    fun `render skips zero-length or empty-span contributions and removes a stale output`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val dir = File(context.cacheDir, "audio-mix-pipeline-test").apply { mkdirs() }
            val out = File(dir, "stale.wav")
            out.writeText("stale")
            val zeroLength = AudioMixdown.Contribution(
                uri = "unused.m4a",
                sourceInUs = 0L, sourceOutUs = 1_000_000L,
                startUs = 0L, durationUs = 0L,
                speed = 1.0, volume = 1.0,
            )
            val emptySpan = zeroLength.copy(
                sourceInUs = 5L, sourceOutUs = 5L, durationUs = 1_000_000L,
            )
            val result = AudioMixdown.render(context, listOf(zeroLength, emptySpan), 1_000_000L, out)
            assertFalse(result)
            assertFalse(out.exists())
            assertTrue(!File(out.path + ".acc").exists())
        }
}
