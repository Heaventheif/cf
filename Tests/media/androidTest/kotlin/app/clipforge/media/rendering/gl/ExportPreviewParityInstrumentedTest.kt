package app.clipforge.media.rendering.gl

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.GLES30
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.AndroidJUnit4
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.media.SampleMedia
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.export.BackendResult
import app.clipforge.core.model.export.EncoderConfigPolicy
import app.clipforge.media.export.CodecCapabilityInspector
import app.clipforge.media.export.ExportBackendRouter
import app.clipforge.media.export.ExportBackends
import kotlinx.coroutines.runBlocking
import app.clipforge.media.preview.PreviewVideoDecoder
import app.clipforge.media.preview.core.PreviewTimeline
import app.clipforge.media.preview.core.SeekPolicy
import app.clipforge.media.preview.toPreviewTimeline
import app.clipforge.core.model.timeline.TimelineRenderPlan
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.log10
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The export↔preview PIXEL-PARITY suite (device-only). */
@RunWith(AndroidJUnit4::class)
class ExportPreviewParityInstrumentedTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private companion object {
        /** Sample/video clip length; the parity instant is its exact midpoint. */
        const val SAMPLE_US = 2_000_000L
        /** Frame 30 of the 30 fps grid: exactly representable in µs on BOTH the export grid and the source pts. */
        const val SCENE_TIME_US = 1_000_000L
        const val SAMPLE_SECONDS = 2
        const val EXPORT_SHORT_SIDE_PX = 480

        // parity thresholds (see the class KDoc rationale)
        const val CHANNEL_TOLERANCE = 8            // max |per-channel diff|, out of 255
        const val MIN_PSNR_DB = 28.0               // over R,G,B of every pixel
        const val DIFF_AMPLIFICATION = 10          // diff-image gain so faint deltas are visible

        const val DECODER_SETTLE_MS = 10_000L
        const val LATCH_BUDGET_MS = 500L
        /** The export muxes PTS straight off the grid, so a frame at ~T exists within ±2 ms. */
        const val FRAME_MATCH_EPS_US = 2_000L
    }

    @Before
    fun skipOnHeadlessOrCodeclessHosts() {
        assumeTrue(
            "no EGL offscreen context on this host — pixel parity needs a GPU",
            eglContextAvailable(),
        )
        assumeTrue(
            "no AVC encoder+decoder pair on this host — the export round trip needs H.264",
            avcCodecsAvailable(),
        )
    }

    // scenes

    /** Scene (a): PiP — a secondary track scaled to 40 %, rotated 18°, over the primary. */
    @Test
    fun pip_scaledRotatedSecondaryTrack_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        val pip = VideoClip(
            id = "clip-pip", trackId = "track-2", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = SAMPLE_US, timelineStartUs = 0L,
            transform = Transform(
                positionX = 0.70f, positionY = 0.28f,
                scale = 0.40f, rotationDegrees = 18f,
            ),
        )
        val base = singleClipProject(sample)
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks + VideoTrack(id = "track-2", clips = listOf(pip)),
            ),
        )
        assertPreviewExportParity("pip", project, sample)
    }

    /** Scene (b): rounded corners — cornerRadius 0.18 of the shorter side, scaled to keep the corners in-frame. */
    @Test
    fun roundedCornerRadius_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        val project = singleClipProject(
            sample,
            transform = Transform(scale = 0.85f, cornerRadius = 0.18f),
        )
        assertPreviewExportParity("corners", project, sample)
    }

    /** Scene (c): the blur effect chain at 0.6 intensity. */
    @Test
    fun blurEffect_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        val project = singleClipProject(
            sample,
            effect = EffectInstance(
                id = "fx-blur", typeId = "effect.blur",
                parameters = mapOf("intensity" to 0.6),
            ),
        )
        assertPreviewExportParity("blur", project, sample)
    }

    /** Scene (c, Transformer-routed variant): the same blur chain exported through the routed Transformer backend. */
    @Test
    fun blurEffect_transformerRouted_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        val project = singleClipProject(
            sample,
            effect = EffectInstance(
                id = "fx-blur", typeId = "effect.blur",
                parameters = mapOf("intensity" to 0.6),
            ),
        )
        assertPreviewExportParity("blur_tf", project, sample, viaTransformer = true)
    }

    /** Scene (c2): additive brightness at +0.3 — the preview's `color.rgb + uEff` against the GL export. */
    @Test
    fun brightnessEffect_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        val project = singleClipProject(
            sample,
            effect = EffectInstance(
                id = "fx-bright", typeId = "effect.brightness",
                parameters = mapOf("intensity" to 0.3),
            ),
        )
        assertPreviewExportParity("brightness", project, sample)
    }

    /** Scene (c2, Transformer-routed variant): brightness through the routed Transformer backend. */
    @Test
    fun brightnessEffect_transformerRouted_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        val project = singleClipProject(
            sample,
            effect = EffectInstance(
                id = "fx-bright", typeId = "effect.brightness",
                parameters = mapOf("intensity" to 0.3),
            ),
        )
        assertPreviewExportParity("brightness_tf", project, sample, viaTransformer = true)
    }

    /** Scene (d): RTL Arabic text (TextStyle.rtl, START alignment) burned over the video. */
    @Test
    fun rtlArabicTextLayer_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        val text = TextClip(
            id = "text-1", trackId = "text-1",
            sourceInUs = 0L, sourceOutUs = SAMPLE_US, timelineStartUs = 0L,
            text = "مرحبا بالعالم من كلِب فورج ١٢٣",
            style = TextStyle(
                fontSizeSp = 28f,
                colorHex = "#FFFFFF",
                backgroundColorHex = "#80000000",
                alignment = TextStyle.TextAlignment.START,
                rtl = true,
            ),
        )
        val base = singleClipProject(sample)
        val project = base.copy(
            timeline = base.timeline.copy(
                textTracks = listOf(TextTrack(id = "text-1", clips = listOf(text))),
            ),
        )
        assertPreviewExportParity("rtl_text", project, sample)
    }

    /**
     * Scene (e): a fade transition at its EXACT midpoint — 2 s fade-in on the clip ⇒ at T = 1 s
     * the layer visibility is 0.5 (progress 0.5).
     */
    @Test
    fun fadeTransitionMidpoint_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        val project = singleClipProject(
            sample,
            transitionIn = TransitionInstance(id = "tr-fade", typeId = "transition.fade", durationUs = SAMPLE_US),
        )
        assertPreviewExportParity("fade_mid", project, sample)
    }

    /** Scene (e, Transformer-routed variant): alpha fade through the routed Transformer backend. */
    @Test
    fun fadeTransitionMidpoint_transformerRouted_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        val project = singleClipProject(
            sample,
            transitionIn = TransitionInstance(id = "tr-fade", typeId = "transition.fade", durationUs = SAMPLE_US),
        )
        assertPreviewExportParity("fade_mid_tf", project, sample, viaTransformer = true)
    }

    /**
     * Scene (f): REORDERED effect chain — a GL-only effect (blur) BEFORE a stock one
     * (brightness). This chain cannot be expressed by the Transformer path's fixed
     * stock-first sequence (the router now forces the GL composition backend for it — see
     * EffectTranslation.canTranslateInOrder), so the export MUST match the preview, which
     * honors the chain order.
     */
    @Test
    fun reorderedEffectChain_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        val blur = EffectInstance(
            id = "fx-blur", typeId = "effect.blur",
            parameters = mapOf("intensity" to 0.5),
        )
        val brightness = EffectInstance(
            id = "fx-bright", typeId = "effect.brightness",
            parameters = mapOf("intensity" to 0.2),
        )
        val base = singleClipProject(sample)
        val clip = base.timeline.videoTracks[0].clips[0]
            .copy(effectIds = listOf("fx-blur", "fx-bright"))
        val project = base.copy(
            effects = listOf(blur, brightness),
            timeline = base.timeline.copy(
                videoTracks = listOf(base.timeline.videoTracks[0].copy(clips = listOf(clip))),
            ),
        )
        // The router must agree this chain needs the GL backend (order-sensitive mix).
        val routing = app.clipforge.media.export.ExportBackendRouter.route(project, null)
        assertTrue(
            "the reordered chain must route to GL composition (got ${routing.backend})",
            routing.backend == app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION,
        )
        assertPreviewExportParity("reordered_fx", project, sample)
    }

    /**
     * Scene (g): ROTATED keyframes on a VERTICAL (9:16) canvas — the aspect-compensation
     * case. The rotation animates 0°→90° across the sample; at the parity instant it is 45°,
     * exactly where an uncompensated NDC rotation shears by ~297 px on a 16:9 canvas (and
     * correspondingly on 9:16). The Transformer path must compensate with the canvas aspect
     * like the vertex shader does.
     */
    @Test
    fun rotatedKeyframesOnVerticalCanvas_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        // At SCENE_TIME_US (half the sample) the sampled rotation is 45°.
        assertPreviewExportParity("rot_keyframes_v", rotatedKeyframesOnVerticalProject(sample), sample)
    }

    /**
     * Scene (g, Transformer-routed variant): the single-layer rotated-keyframe timeline routes
     * to Media3 Transformer; assert the router choice and export through the routed engine
     * (no GL fallback) before comparing pixels with the preview.
     */
    @Test
    fun rotatedKeyframesOnVerticalCanvas_transformerRouted_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS)
        assertPreviewExportParity(
            "rot_keyframes_v_tf",
            rotatedKeyframesOnVerticalProject(sample),
            sample,
            viaTransformer = true,
        )
    }

    /**
     * Scene (h): NTSC frame rate — the export grid runs at 30000/1001 (29.97) while the
     * sample is encoded at 30 fps. The nearest-frame window (FreezeFrameRule, now shared by
     * the export decoder) must pick the same source frames the preview shows, and the
     * FrameDropEffect receives the exact rational rate.
     */
    @Test
    fun ntscFrameRate_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS, fps = 30)
        assertPreviewExportParity(
            "ntsc",
            ntscProject(sample),
            sample,
            exactFps = app.clipforge.core.model.timeline.Fps.NTSC_29_97,
        )
    }

    /**
     * Scene (h, Transformer-routed variant): the NTSC single-layer timeline routes to Media3
     * Transformer; assert the router choice and export through the routed engine (no GL
     * fallback) before comparing the nearest-frame choice with the preview.
     */
    @Test
    fun ntscFrameRate_transformerRouted_matchesExportedFrame() {
        val sample = SampleMedia.generateVideo(context, seconds = SAMPLE_SECONDS, fps = 30)
        assertPreviewExportParity(
            "ntsc_tf",
            ntscProject(sample),
            sample,
            exactFps = app.clipforge.core.model.timeline.Fps.NTSC_29_97,
            viaTransformer = true,
        )
    }

    /** Scene (g)/(h) project builders shared by the GL and Transformer-routed variants. */

    private fun rotatedKeyframesOnVerticalProject(sample: File): EditorProject {
        val base = singleClipProject(sample)
        val clip = base.timeline.videoTracks[0].clips[0].copy(
            transform = Transform(scale = 0.8f),
            keyframes = listOf(
                app.clipforge.core.model.project.Keyframe(
                    property = app.clipforge.core.model.project.Keyframe.KeyframeProperty.ROTATION,
                    timeUs = 0L, value = 0.0,
                ),
                app.clipforge.core.model.project.Keyframe(
                    property = app.clipforge.core.model.project.Keyframe.KeyframeProperty.ROTATION,
                    timeUs = SAMPLE_US, value = 90.0,
                ),
            ),
        )
        return base.copy(
            canvas = base.canvas.copy(width = 1080, height = 1920),
            timeline = base.timeline.copy(
                videoTracks = listOf(base.timeline.videoTracks[0].copy(clips = listOf(clip))),
            ),
        )
    }

    private fun ntscProject(sample: File): EditorProject {
        val base = singleClipProject(sample)
        return base.copy(
            canvas = base.canvas.copy(width = 1920, height = 1080),
        )
    }

    // parity runner

    /**
     * Renders the scene's PREVIEW composite at [SCENE_TIME_US], exports the project for real,
     * decodes the exported frame at the same instant, and compares the two bitmaps (per-channel
     * tolerance + PSNR, artifacts on failure — see the class KDoc for the rationale).
     */
    private fun assertPreviewExportParity(
        scene: String,
        project: EditorProject,
        sample: File,
        fps: Int = 30,
        /** An EXACT rational rate (NTSC) overriding [fps] when set — AUTO mode resolved. */
        exactFps: app.clipforge.core.model.timeline.Fps? = null,
        /** True to assert Transformer routing and export through the routed engine (no fallback). */
        viaTransformer: Boolean = false,
    ) {
        val settings = if (exactFps != null) {
            ExportSettings(
                shortSidePx = EXPORT_SHORT_SIDE_PX,
                fpsMode = ExportSettings.FpsMode.AUTO,
                resolvedAutoFps = exactFps,
            )
        } else {
            ExportSettings(shortSidePx = EXPORT_SHORT_SIDE_PX, fps = fps)
        }
        val route = ExportBackendRouter.route(project, null, settings)
        if (viaTransformer) {
            assertEquals(
                "$scene: router did not pick the Transformer backend (forced by ${route.forcedBy})",
                app.clipforge.media.api.ExportBackendKind.TRANSFORMER,
                route.backend,
            )
        }
        val (rawW, rawH) = settings.outputSize(project.canvas.width, project.canvas.height)
        // The SAME codec-aligned canvas the export renders and encodes at — the
        // preview composite is rendered at it so the comparison is 1:1. (The codec's
        // OWN width/height alignment, not a blanket 16: on a 2-aligned encoder
        // 854×480 stays 854×480; only genuinely misaligned edges move.)
        val (width, height) = if (viaTransformer) {
            val constraints = CodecCapabilityInspector().encoderConstraintsFor(settings.codec.mimeType)
            EncoderConfigPolicy.alignToCodec(
                rawW, rawH, constraints.widthAlignment, constraints.heightAlignment,
            )
        } else {
            CompositionExportService(context).alignedOutputSize(settings.codec.mimeType, rawW, rawH)
        }

        val preview = renderPreviewComposite(project, SCENE_TIME_US, width, height)

        val out = File(context.cacheDir, "parity_${scene}_export_${SystemClock.uptimeMillis()}.mp4")
        var failureReason: String? = null
        if (viaTransformer) {
            // The real routed path: router decision + ExportEngine (Transformer backend). The
            // engine may fall back to GL on failure, so require backendUsed == TRANSFORMER and
            // no fallback attempts — this variant genuinely exercised Media3 Transformer.
            val run = runBlocking {
                ExportBackends.engine(context).run(
                    routing = route,
                    project = project,
                    settings = settings,
                    output = out,
                    onProgress = {},
                    isCancelled = { false },
                    onFallback = { _, _, _ -> },
                )
            }
            assertEquals(
                "$scene: export fell back to ${run.backendUsed} (attempts=${run.attempts})",
                app.clipforge.media.api.ExportBackendKind.TRANSFORMER,
                run.backendUsed,
            )
            assertTrue("$scene: unexpected fallback attempts ${run.attempts}", run.attempts.isEmpty())
            when (val r = run.result) {
                is BackendResult.Failure -> failureReason = r.reason
                else -> Unit
            }
        } else {
            val result = CompositionExportService(context).exportProject(project, settings, out)
            if (result !is CompositionExportService.ExportOutcome.Success) {
                failureReason = (result as? CompositionExportService.ExportOutcome.Failure)?.reason
            }
        }
        assertTrue("$scene: export failed: $failureReason", failureReason == null)
        val exported = decodeExportedFrameAt(out, SCENE_TIME_US)

        assertPixelParity(scene, preview, exported, out)

        out.delete()
        sample.delete()
    }

    // preview path

    /**
     * Renders the PREVIEW composite of [project] at [timeUs] and reads it back as a Bitmap —
     * replaying, synchronously, the exact steps GlPreviewController.render() performs per frame
     */
    private fun renderPreviewComposite(
        project: EditorProject,
        timeUs: Long,
        width: Int,
        height: Int,
    ): Bitmap {
        val gl = GlRenderContext.createOffscreen()
            ?: error("no EGL offscreen context (the @Before guard should have skipped)")
        assertTrue("offscreen context could not be made current", gl.makeCurrent())
        val orchestrator = CompositionOrchestrator(context, width, height)
        val plan = TimelineRenderPlan.fromProject(project)
        val timeline = plan.toPreviewTimeline()
        val decoders = LinkedHashMap<String, PreviewVideoDecoder>()
        var target: TargetFbo? = null
        try {
            // A decoder per ACTIVE clip at t (GlPreviewController.openDecoder twin).
            for (spec in timeline.activeAt(timeUs)) {
                val surface = orchestrator.attachVideoSource(spec.id)
                    ?: error("no GL decode surface for clip ${spec.id}")
                decoders[spec.id] = PreviewVideoDecoder(context, spec, surface) { }
            }
            awaitPreviewFrames(orchestrator, decoders, timeline, timeUs)

            target = TargetFbo(width, height)
            val layers = orchestrator.renderFrame(project, plan, timeUs, targetFbo = target.fbo)
            assertTrue("no layers drawn at ${timeUs}µs — the scene is empty", layers > 0)
            return readFboAsBitmap(target.fbo, width, height)
        } finally {
            // teardownGl order: codecs must be gone BEFORE their surfaces die.
            val latch = CountDownLatch(decoders.size)
            decoders.values.forEach { runCatching { it.release { latch.countDown() } } }
            if (decoders.isNotEmpty()) latch.await(800, TimeUnit.MILLISECONDS)
            runCatching { gl.makeCurrent() }
            target?.release()
            runCatching { orchestrator.releaseGl() }
            runCatching { gl.release() }
        }
    }

    /**
     * Drives the preview decoders to the wanted source frame at [timeUs] — the per-vsync loop
     * GlPreviewController.render() runs, condensed into one bounded wait: for every active clip,
     * frameFor(EXACT) until it SHOWS the frame that covers the wanted instant (the first Shown of
     * a long ContinueForward can still be an earlier frame — the live engine converges over the
     * next vsyncs, and so does this loop), latching each Shown with awaitArrivalAfter (the
     * race-free snapshot-before-release pattern both engines use).
     */
    private fun awaitPreviewFrames(
        orchestrator: CompositionOrchestrator,
        decoders: Map<String, PreviewVideoDecoder>,
        timeline: PreviewTimeline,
        timeUs: Long,
    ) {
        val active = timeline.activeAt(timeUs)
        assertTrue("no active clips at ${timeUs}µs — the scene renders nothing", active.isNotEmpty())
        val settled = HashSet<String>()
        val deadline = SystemClock.uptimeMillis() + DECODER_SETTLE_MS
        while (SystemClock.uptimeMillis() < deadline && settled.size < active.size) {
            var pending = false
            for (spec in active) {
                if (spec.id in settled) continue
                val decoder = decoders[spec.id]!!
                if (decoder.failed) error("preview decoder for ${spec.id} failed before ${timeUs}µs")
                if (!decoder.isOpen) { pending = true; continue }
                val src = orchestrator.videoSource(spec.id) ?: continue
                val targetUs = spec.sourceUsAt(timeUs)
                val seen = src.arrivals()      // snapshot BEFORE releasing the buffer (A4)
                when (val r = decoder.frameFor(targetUs, SeekPolicy.Mode.EXACT)) {
                    is PreviewVideoDecoder.FrameResult.Shown -> {
                        if (!src.awaitArrivalAfter(seen, LATCH_BUDGET_MS)) { pending = true; continue }
                        // Settled only once the SHOWN frame covers the wanted
                        // instant (FrameSelector's own "same frame" half-window).
                        if (abs(r.ptsUs - targetUs) <= decoder.frameDurUs / 2) settled += spec.id else pending = true
                    }
                    // Hold = FrameSelector's own verdict that the on-screen
                    // frame is the right one for the target.
                    PreviewVideoDecoder.FrameResult.Hold -> settled += spec.id
                    PreviewVideoDecoder.FrameResult.Waiting -> pending = true
                }
            }
            if (pending) SystemClock.sleep(10)
        }
        assertEquals(
            "preview decoders did not settle at ${timeUs}µs: settled=${settled.sorted()} of ${active.map { it.id }.sorted()}",
            active.size,
            settled.size,
        )
    }

    // export-decode path

    /**
     * Decodes the frame at [timeUs] out of the EXPORTED [mp4]: MediaExtractor selects the track,
     * MediaCodec decodes into a SurfaceTexture-backed OES texture (the app's own
     * VideoTextureSource), the frame is converted to a 2D FBO by the app's own
     * OesCompositionRenderer, then read back as a Bitmap.
     */
    private fun decodeExportedFrameAt(mp4: File, timeUs: Long): Bitmap {
        val gl = GlRenderContext.createOffscreen()
            ?: error("no EGL offscreen context (the @Before guard should have skipped)")
        assertTrue("offscreen context could not be made current", gl.makeCurrent())
        val extractor = MediaExtractor()
        val source = VideoTextureSource()
        val converter = OesCompositionRenderer()
        var codec: MediaCodec? = null
        var target: TargetFbo? = null
        try {
            extractor.setDataSource(mp4.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: error("exported ${mp4.name} has no video track")
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val width = format.getInteger(MediaFormat.KEY_WIDTH)
            val height = format.getInteger(MediaFormat.KEY_HEIGHT)
            target = TargetFbo(width, height)

            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)
                ?: MediaFormat.MIMETYPE_VIDEO_AVC)
            val surface = source.setup() ?: error("decode surface could not be created")
            codec.configure(format, surface, null, 0)
            codec.start()
            extractor.seekTo(timeUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var decoded: Bitmap? = null
            var lastPts = Long.MIN_VALUE
            while (!sawOutputEos) {
                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                when (val outIdx = codec.dequeueOutputBuffer(info, 10_000L)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED, MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outIdx >= 0) {
                        val pts = info.presentationTimeUs
                        lastPts = pts
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (abs(pts - timeUs) <= FRAME_MATCH_EPS_US) {
                            val seen = source.arrivals()
                            codec.releaseOutputBuffer(outIdx, true)
                            assertTrue(
                                "decoded frame at $pts µs never reached the surface",
                                source.awaitArrivalAfter(seen, 2_000),
                            )
                            converter.convertTo2D(source.texture, target.fbo, width, height, source.transformMatrix)
                            decoded = readFboAsBitmap(target.fbo, width, height)
                            sawOutputEos = true
                        } else {
                            codec.releaseOutputBuffer(outIdx, false)
                        }
                        if (eos) sawOutputEos = true
                    }
                }
            }
            return decoded ?: error(
                "no decoded frame near $timeUs µs in ${mp4.name} (last pts $lastPts µs) — " +
                    "the export grid must contain T",
            )
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            target?.release()
            runCatching { converter.release() }
            runCatching { source.release() }
            runCatching { gl.release() }
        }
    }

    // comparison

    /**
     * Compares the preview composite against the decoded export frame: reports (and logs) the MAX
     * per-channel diff and the PSNR, and asserts the class-KDoc thresholds.
     */
    private fun assertPixelParity(scene: String, preview: Bitmap, exported: Bitmap, mp4: File) {
        assertTrue(
            "$scene: frame sizes differ — preview ${preview.width}×${preview.height} vs " +
                "export ${exported.width}×${exported.height}",
            preview.width == exported.width && preview.height == exported.height,
        )
        val w = preview.width
        val h = preview.height
        val a = IntArray(w * h)
        val b = IntArray(w * h)
        preview.getPixels(a, 0, w, 0, 0, w, h)
        exported.getPixels(b, 0, w, 0, 0, w, h)

        var maxDiff = 0
        var maxChannel = "-"
        var sumSq = 0.0
        for (i in a.indices) {
            // RGB only — both frames are fully opaque composites over black.
            val dr = abs(((a[i] shr 16) and 0xFF) - ((b[i] shr 16) and 0xFF))
            val dg = abs(((a[i] shr 8) and 0xFF) - ((b[i] shr 8) and 0xFF))
            val db = abs((a[i] and 0xFF) - (b[i] and 0xFF))
            if (dr > maxDiff) { maxDiff = dr; maxChannel = "R" }
            if (dg > maxDiff) { maxDiff = dg; maxChannel = "G" }
            if (db > maxDiff) { maxDiff = db; maxChannel = "B" }
            sumSq += (dr * dr + dg * dg + db * db).toDouble()
        }
        val mse = sumSq / (3.0 * a.size)
        val psnr = if (mse == 0.0) Double.POSITIVE_INFINITY else 10.0 * log10(255.0 * 255.0 / mse)
        val psnrText = if (psnr.isInfinite()) "∞" else String.format(Locale.US, "%.2f", psnr)
        android.util.Log.i(
            "ClipForgeParity",
            "$scene: max per-channel diff $maxDiff/$CHANNEL_TOLERANCE (channel $maxChannel), PSNR $psnrText dB",
        )

        if (maxDiff > CHANNEL_TOLERANCE || psnr < MIN_PSNR_DB) {
            val previewPath = File(context.cacheDir, "parity_${scene}_preview.png")
            val exportPath = File(context.cacheDir, "parity_${scene}_export.png")
            val diffPath = File(context.cacheDir, "parity_${scene}_diff.png")
            savePng(preview, previewPath)
            savePng(exported, exportPath)
            savePng(diffImage(a, b, w, h), diffPath)
            fail(
                "$scene: preview↔export pixel parity broken — max per-channel diff $maxDiff " +
                    "(channel $maxChannel; tolerance $CHANNEL_TOLERANCE/255), PSNR $psnrText dB " +
                    "(minimum $MIN_PSNR_DB dB).\n" +
                    "Artifacts kept in ${context.cacheDir}: preview=$previewPath export=$exportPath " +
                    "amplified-diff=$diffPath (×$DIFF_AMPLIFICATION); exported MP4 kept at $mp4",
            )
        }
    }

    // GL/readback helpers

    /**
     * The preview engine's composite target: an RGBA8 framebuffer — a faithful twin of
     * GlPreviewController.PreviewTarget (same texture parameters, same FBO wiring) — so the test
     * reads back exactly what the preview composes into.
     */
    private class TargetFbo(val width: Int, val height: Int) {
        val fbo: Int
        private val tex: Int

        init {
            val t = IntArray(1)
            val f = IntArray(1)
            GLES30.glGenTextures(1, t, 0)
            tex = t[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glGenFramebuffers(1, f, 0)
            fbo = f[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, tex, 0,
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }

        fun release() {
            if (fbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            if (tex != 0) GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
        }
    }

    /** glReadPixels of [fbo] → Bitmap. */
    private fun readFboAsBitmap(fbo: Int, width: Int, height: Int): Bitmap {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        val buf = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        buf.rewind()
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val glRow = height - 1 - row            // bottom-up GL row → top-down bitmap row
            for (col in 0 until width) {
                val i = (glRow * width + col) * 4
                val r = buf.get(i).toInt() and 0xFF
                val g = buf.get(i + 1).toInt() and 0xFF
                val b = buf.get(i + 2).toInt() and 0xFF
                val a = buf.get(i + 3).toInt() and 0xFF
                pixels[row * width + col] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun savePng(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    /** Per-pixel |diff| × [DIFF_AMPLIFICATION] (clamped) — faint codec deltas become visible. */
    private fun diffImage(a: IntArray, b: IntArray, w: Int, h: Int): Bitmap {
        val px = IntArray(a.size)
        for (i in a.indices) {
            val dr = (abs(((a[i] shr 16) and 0xFF) - ((b[i] shr 16) and 0xFF)) * DIFF_AMPLIFICATION).coerceAtMost(255)
            val dg = (abs(((a[i] shr 8) and 0xFF) - ((b[i] shr 8) and 0xFF)) * DIFF_AMPLIFICATION).coerceAtMost(255)
            val db = (abs((a[i] and 0xFF) - (b[i] and 0xFF)) * DIFF_AMPLIFICATION).coerceAtMost(255)
            px[i] = (0xFF shl 24) or (dr shl 16) or (dg shl 8) or db
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    // project builders

    /**
     * One 2 s video clip from [sample] on one track (the same single-clip project shape
     * CompositionExportInstrumentedTest builds), with the scene's transform / effect / incoming
     * transition attached.
     */
    private fun singleClipProject(
        sample: File,
        transform: Transform = Transform(),
        effect: EffectInstance? = null,
        transitionIn: TransitionInstance? = null,
    ): EditorProject {
        val base = TestProjects.sampleProject()
        val source = base.mediaSources.videos[0].copy(
            id = "src-1", uri = android.net.Uri.fromFile(sample).toString(),
            displayName = sample.name,
        )
        val clip = VideoClip(
            id = "clip-1", trackId = "track-1", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = SAMPLE_US, timelineStartUs = 0L,
            transform = transform,
            effectIds = effect?.let { listOf(it.id) } ?: emptyList(),
            transitionInId = transitionIn?.id,
        )
        return base.copy(
            mediaSources = base.mediaSources.copy(videos = listOf(source)),
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
            ),
            effects = effect?.let { listOf(it) } ?: emptyList(),
            transitions = transitionIn?.let { listOf(it) } ?: emptyList(),
        )
    }

    // skip guards

    private fun eglContextAvailable(): Boolean =
        runCatching { GlRenderContext.createOffscreen() }.getOrNull()?.let { ctx ->
            runCatching { ctx.release() }
            true
        } ?: false

    private fun avcCodecsAvailable(): Boolean = runCatching {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        fun has(isEncoder: Boolean) = codecs.any { info ->
            info.isEncoder == isEncoder &&
                info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
        }
        has(true) && has(false)
    }.getOrDefault(false)
}
