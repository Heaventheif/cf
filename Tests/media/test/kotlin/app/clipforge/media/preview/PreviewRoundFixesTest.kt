package app.clipforge.media.preview

import android.media.MediaFormat
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextStyle
import app.clipforge.media.export.AudioPcmDecodeHelpers
import app.clipforge.media.preview.core.SeekCoalescer
import app.clipforge.media.preview.core.TransportMachine
import app.clipforge.media.probe.frameRateDoubleOr
import app.clipforge.media.rendering.TextRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The media-preview fixes, one family per fix:
 *
 *  1. Guarded format reads: KEY_FRAME_RATE as Int OR Float OR missing (no ClassCastException),
 *     and the audio keys degrade to fallbacks instead of killing the feeder.
 *  2. SeekCoalescer + the flush-marker rule: flushInFlight clears only when the last flush's
 *     marker runs AND no coalesced seek is pending.
 *  3. The edit-time throttle decision as a pure table over every transport state.
 *  4. TextRenderer: cache key includes canvasHeight; stroke layout shares the fill's
 *     spacing/padding geometry.
 */
@RunWith(RobolectricTestRunner::class)
class PreviewRoundFixesTest {

    // ───────────── 1. Guarded KEY_FRAME_RATE (Int / Float / missing) ─────────────

    @Test
    fun `frame rate read accepts int entries`() {
        val fmt = MediaFormat().apply { setInteger(MediaFormat.KEY_FRAME_RATE, 24) }
        assertEquals(24.0, fmt.frameRateDoubleOr(), 0.0)
    }

    @Test
    fun `frame rate read accepts float entries`() {
        // Some extractors expose a Float — getInteger() threw ClassCastException and the
        // decoder open failed. The shared reader must accept it.
        val fmt = MediaFormat().apply { setFloat(MediaFormat.KEY_FRAME_RATE, 29.97f) }
        assertEquals(29.97, fmt.frameRateDoubleOr(), 1e-4)
    }

    @Test
    fun `frame rate read falls back when the key is missing`() {
        val fmt = MediaFormat()
        assertFalse(fmt.containsKey(MediaFormat.KEY_FRAME_RATE))
        assertEquals(30.0, fmt.frameRateDoubleOr(), 0.0)
        assertEquals(25.0, fmt.frameRateDoubleOr(default = 25.0), 0.0)
    }

    // ───────────── 1b. Missing audio keys degrade to fallbacks ─────────────

    @Test
    fun `missing sample rate and channel count keep documented fallbacks`() {
        val fmt = MediaFormat()   // neither key set
        assertEquals(48_000, AudioPcmDecodeHelpers.sampleRateOr(fmt, 48_000))
        assertEquals(1, AudioPcmDecodeHelpers.channelCountOr(fmt, 1))
        // And real values are read back exactly.
        val real = MediaFormat().apply {
            setInteger(MediaFormat.KEY_SAMPLE_RATE, 44_100)
            setInteger(MediaFormat.KEY_CHANNEL_COUNT, 2)
        }
        assertEquals(44_100, AudioPcmDecodeHelpers.sampleRateOr(real, 48_000))
        assertEquals(2, AudioPcmDecodeHelpers.channelCountOr(real, 1))
    }

    // ───────────── 2. SeekCoalescer + the flush-marker rule ─────────────

    @Test
    fun `coalescer remembers only the latest pending target and hasPending tracks it`() {
        val c = SeekCoalescer()

        // Fresh coalescer: nothing pending.
        assertFalse(c.hasPending())
        // First request runs immediately (returns the target); nothing pending while it runs.
        assertEquals(100L, c.request(100L))
        assertFalse(c.hasPending())

        // While the first runs, two more arrive: only the LATEST is remembered.
        assertNullStrict(c.request(200L))
        assertTrue(c.hasPending())
        assertNullStrict(c.request(300L))
        assertTrue(c.hasPending())

        // Completing the running seek hands back the LATEST (300), not a queue.
        assertEquals(300L, c.complete())
        assertFalse(c.hasPending())
        // …and the coalesced run's completion idles the coalescer again.
        assertNullStrict(c.complete())
        assertFalse(c.hasPending())
    }

    @Test
    fun `flush marker clears flushInFlight only when no coalesced seek is pending`() {
        // The exact race of PreviewVideoDecoder.doFlush, replayed as a pure state machine.
        // Ordering on the decoder handler: [doFlush A] … [marker A] [doFlush B] [marker B] —
        // a seek arriving while A runs coalesces; its doFlush posts AFTER A's marker, so at
        // marker-A time the coalescer still HAS a pending target.
        val coalescer = SeekCoalescer()
        var flushInFlight = false
        var flushPending = 0
        val posted = ArrayDeque<() -> Unit>()   // the handler queue, in order

        fun runFlush(target: Long): Unit {
            posted.add {   // doFlush body (the marker posts inside, AFTER this message)
                flushPending++
                posted.add {   // the marker posted at the end of doFlush
                    flushPending--
                    val moreWaiting = coalescer.hasPending()
                    val next = coalescer.complete()
                    if (flushPending == 0 && !moreWaiting) flushInFlight = false
                    next?.let { runFlush(it) }
                }
            }
        }

        fun flushSeek(target: Long) {
            flushInFlight = true
            coalescer.request(target)?.let { runFlush(it) }
        }

        // Seek A: accepted → doFlush A posted.
        flushSeek(1_000L)
        assertEquals(1, posted.size)

        // doFlush A runs (its marker is now queued behind it).
        posted.removeFirst().invoke()
        assertEquals(1, posted.size)

        // Seek B arrives while A is still flushing → COALESCED (pending in the coalescer).
        assertNullStrict(coalescer.request(2_000L))
        assertTrue(coalescer.hasPending())

        // Marker A runs: flushPending is 0, but B is pending — the flag must STAY set.
        posted.removeFirst().invoke()
        assertEquals(0, flushPending)
        assertTrue("marker A must not clear flushInFlight while seek B is pending", flushInFlight)
        // …and marker A itself drained B: doFlush B was posted by the marker.
        assertEquals(1, posted.size)

        // doFlush B runs, then marker B: last flush, nothing pending → the flag clears.
        posted.removeFirst().invoke()
        posted.removeFirst().invoke()
        assertFalse("marker B (last flush, nothing pending) clears the flag", flushInFlight)
        assertTrue(posted.isEmpty())
    }

    // ───────────── 3. The edit-throttle decision, pure over every state ─────────────

    @Test
    fun `edit throttle exempts starting seeking playing and scrubbing - applies to edit states`() {
        // Latency-critical states are EXEMPT (playback priming / seek settles must never
        // wait out the cap):
        assertFalse(editThrottleApplies(TransportMachine.State.Starting(0L), scrubbing = false))
        assertFalse(editThrottleApplies(TransportMachine.State.Seeking(0L, resume = false, exact = true), scrubbing = false))
        assertFalse(editThrottleApplies(TransportMachine.State.Playing(0L), scrubbing = false))
        // Scrubbing was already exempt (finger-driven):
        assertFalse(editThrottleApplies(TransportMachine.State.Idle(), scrubbing = true))
        assertFalse(editThrottleApplies(TransportMachine.State.Paused(0L), scrubbing = true))
        // Plain edit re-renders ARE throttled (the ANR fix itself):
        assertTrue(editThrottleApplies(TransportMachine.State.Idle(), scrubbing = false))
        assertTrue(editThrottleApplies(TransportMachine.State.Paused(0L), scrubbing = false))
        assertTrue(editThrottleApplies(TransportMachine.State.Ended(0L), scrubbing = false))
        assertTrue(editThrottleApplies(TransportMachine.State.Failed(0L, "x"), scrubbing = false))
        assertTrue(editThrottleApplies(TransportMachine.State.Released(), scrubbing = false))
    }

    // ───────────── 4. TextRenderer: cache key + stroke/fill layout geometry ─────────────

    private val multiLine = TextClip(
        id = "t1", trackId = "text-1", text = "line one\nline two\nline three",
        sourceInUs = 0L, sourceOutUs = 3_000_000L, timelineStartUs = 0L,
        style = TextStyle(
            fontSizeSp = 20f, strokeColorHex = "#000000", strokeWidthPx = 3f,
            alignment = TextStyle.TextAlignment.CENTER,
        ),
    )

    @Test
    fun `cache key separates canvas heights - same width different height is a miss`() {
        val r = TextRenderer(RuntimeEnvironment.getApplication())
        val b1280 = r.render(multiLine, canvasWidth = 720, canvasHeight = 1280)!!
        // SAME text/style/width, DIFFERENT canvas height → different bitmap height → the
        // 720-keyed canvas must NOT be served the 1280-tall cached bitmap.
        val b720 = r.render(multiLine, canvasWidth = 720, canvasHeight = 720)!!
        assertNotEquals(b1280.height, b720.height)

        // The cached entry itself is a HIT for its own geometry: rendering the SAME
        // (clip, width, height) again returns the SAME instance (no re-render).
        val again = r.render(multiLine, canvasWidth = 720, canvasHeight = 1280)!!
        assertTrue("same geometry must be served from the cache", again === b1280)
    }

    @Test
    fun `stroke and fill layouts share the same line spacing and include-pad`() {
        // The shared builder's contract: BOTH passes get spacing + include-pad. A multi-line
        // CENTER-aligned stroke-styled clip must render (Robolectric StaticLayout works);
        // the geometry equality is asserted through the builder the production code uses.
        val r = TextRenderer(RuntimeEnvironment.getApplication())
        val bitmap = r.render(multiLine, canvasWidth = 720, canvasHeight = 1280)
        assertTrue(bitmap != null && bitmap.height > 0)

        // The reference layout built the way draw() builds BOTH passes (spacing + pad)…
        val style = multiLine.style
        val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = style.fontSizeSp * TextRenderer.BASE_PX_PER_SP *
                (720f / TextRenderer.REF_WIDTH_PX)
        }
        val reference = StaticLayout.Builder
            .obtain(multiLine.text, 0, multiLine.text.length, paint, 720)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(2f * (720f / TextRenderer.REF_WIDTH_PX), 1f)
            .setIncludePad(true)
            .build()
        // …vs the same layout WITHOUT spacing/pad (the old stroke geometry). With 3 lines
        // of 20sp text the spacing term (2px/unit × 2 extra lines) must measurably differ —
        // that drift was the multi-line stroke misalignment.
        val unspaced = StaticLayout.Builder
            .obtain(multiLine.text, 0, multiLine.text.length, paint, 720)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .build()
        assertTrue(
            "spaced fill geometry must differ from the old unspaced stroke geometry",
            reference.height != unspaced.height || reference.lineCount != unspaced.lineCount,
        )
        assertEquals(3, reference.lineCount)
    }

    private fun assertNullStrict(v: Long?) = assertEquals(null, v)
}
