package app.clipforge.media.preview

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.Process
import android.os.Trace
import android.os.SystemClock
import android.view.Choreographer
import android.view.Surface
import app.clipforge.core.model.project.EditorProject
import app.clipforge.media.export.AudioMixdown
import app.clipforge.media.preview.core.DecoderBudget
import app.clipforge.media.preview.core.FramePacer
import app.clipforge.media.preview.core.MasterClock
import app.clipforge.media.preview.core.PreviewTuning
import app.clipforge.media.preview.core.PreviewTimeline
import app.clipforge.media.preview.core.QualityGovernor
import app.clipforge.media.preview.core.SeekPolicy
import app.clipforge.media.preview.core.TransportMachine
import app.clipforge.media.preview.core.TransportMachine.Effect
import app.clipforge.media.preview.core.TransportMachine.Event
import app.clipforge.media.preview.core.TransportMachine.State
import app.clipforge.media.rendering.gl.CompositionOrchestrator
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.media.rendering.gl.GlRenderContext
import app.clipforge.core.model.timeline.TimelineRenderPlan
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * GlPreviewController — the preview engine. ONE render thread owns everything mutable
 * (project, timeline, decoders, EGL, transport state).
 *
 * Thread ownership map (Phase 6):
 * - Render thread `cf-preview-render` (handler): project/plan/timeline/transientOverride,
 *   pacer and duration, transport machine, scrubbing/audioDirty/playStartMs, governor/tuning/
 *   decoderHardCap, PreviewDecoderPool (decoders/residents/blocked/failures/refused/
 *   pendingLatch), PreviewStatsTracker, GL resources (gl/orch/target), vsync-loop scheduling
 *   flags and diagnosticsText updates. Every mutation arrives through handler.post/postDelayed.
 * - Any caller thread: pendingProject (volatile) + applyPosted (AtomicBoolean coalescing),
 *   tuning/editTimeMaxFps/released/diagnosticsText (volatile), state/position StateFlows.
 * - Decoder threads `cf-vdec-*`: PreviewVideoDecoder internals; failures and release callbacks
 *   report back only through handler.post (PreviewDecoderPool.postToRenderThread).
 * - Audio thread `cf-audio-mix` + feeders: PreviewAudioEngine internals; problems post to the
 *   render thread handler.
 * Pure policies (PreviewTimeline, TransportMachine, DecoderAllocator, DecoderBudget,
 * FramePacer, QualityGovernor, SeekPolicy, EditThrottlePolicy, PreviewStatsTracker,
 * formatPreviewDiagnostics) hold no thread state.
 */
class GlPreviewController(context: Context) : PreviewController {

    private val appContext = context.applicationContext
    private val thread = HandlerThread("cf-preview-render", Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
    private val handler = Handler(thread.looper)

    private val clock = MasterClock()
    private val _state = MutableStateFlow(PreviewState())
    private val _position = MutableStateFlow(0L)
    override val state: StateFlow<PreviewState> = _state.asStateFlow()
    override val positionUs: StateFlow<Long> = _position.asStateFlow()

    // render-thread state
    private var project: EditorProject? = null
    private var plan: TimelineRenderPlan? = null
    /** Live drag state applied ON TOP of the project (render thread only). */
    private var transientOverride: TransientOverride? = null
    private var timeline = PreviewTimeline(emptyList())
    private var durationUs = 0L
    private var pacer = FramePacer(30)
    private var machine: State = State.Idle()
    private val governor = QualityGovernor()
    /**
     * The live settings tuning (render-thread owned; @Volatile for the cross-thread null-restore
     * read).
     */
    @Volatile private var tuning = PreviewTuning.DEFAULT
    /** Decoder budget hard cap from the tuning (render thread). */
    private var decoderHardCap = PreviewTuning.DEFAULT.decoderHardCap
    /** Render-thread-only decoder ownership (allocation plan execution, failure budget). */
    private val decoders = PreviewDecoderPool(
        appContext = appContext,
        isRenderThread = { android.os.Looper.myLooper() === handler.looper },
        postToRenderThread = { block -> handler.post(block) },
        orchestrator = { orch },
        releaseVideoSourceLater = { zombie -> handler.post { orch?.releaseVideoSource(zombie) } },
        onError = { msg -> publish(error = msg) },
        onFailureHandled = { refreshDiagnostics(); invalidate(); wake() },
    )
    /** Reported once; null = unknown (conservative default). Read on the render thread only. */
    private val deviceMaxInstances: Int? by lazy { deviceCapsStore.get(this).minHardwareDecoderInstances }
    /** Cached device caps (render thread warms it; other threads only read). */
    private val deviceCapsStore = PreviewDeviceCapsStore()
    @Volatile private var diagnosticsText = "preview not started"
    /** Last image-source failure already reported (one-shot). */
    private var curPreviewErrorImageId: String? = null

    private var gl: GlRenderContext? = null
    private var orch: CompositionOrchestrator? = null
    private var target: PreviewTarget? = null

    private var choreographer: Choreographer? = null
    private var loopScheduled = false
    private var dirty = true
    private var awaitingFrameSince = 0L        // uptime ms; 0 = not waiting
    private var startingSince = 0L
    /**
     * When the current State.Seeking began (0 = none); bounds the settle wait so a stalled decoder
     * cannot freeze the transport.
     */
    private var seekingSinceMs = 0L
    private var scrubbing = false
    private var audioDirty = false            // audio seek was skipped while scrubbing
    private var playStartMs = 0L
    private var displayPeriodNanos = 16_666_667L
    private var lastVsyncNanos = 0L

    // Render-thread frame statistics window + publish throttle.
    private val stats = PreviewStatsTracker()

    private val applyPosted = AtomicBoolean(false)
    @Volatile private var pendingProject: EditorProject? = null
    @Volatile private var released = false

    /** Last project id applyProject saw — a sticky error is cleared only when the project changes (M18). */
    private var lastAppliedProjectId: String? = null

    private val audio = PreviewAudioEngine(
        context = appContext,
        clock = clock,
        limiter = AudioMixdown::softLimit,
        onProblem = { msg -> handler.post { publish(error = msg) } },
    )

    /** Another app taking the audio output pauses the whole preview (picture and sound), never the sound alone. */
    private val audioFocus =
        AudioFocusGuard(
            context = appContext,
            onInterrupted = { handler.post { dispatch(Event.Pause) } },
            onResumed = { handler.post { dispatch(Event.Play) } },
        )

    init {
        handler.post { choreographer = Choreographer.getInstance() }
        // Warm the device-caps cache on the render thread so the first tuningFor (Main thread) reads
        // it without scanning MediaCodecList itself.
        handler.post { deviceMaxInstances }
        // Thermal throttling feeds the quality governor (a throttled phone must lower preview cost BEFORE it drops frames).
        // Phase 2.2: the listener is KEPT so release() can unregister it (it used to leak for
        // the process lifetime — every rotated-away editor left one registered).
        runCatching {
            val pm = appContext.getSystemService(PowerManager::class.java)
            // SDK 36: the listener interface is OnThermalStatusChangedListener (the historical
            // OnThermalStatusListener name was removed from the platform API).
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                val q = governor.onThermalStatus(status)
                applyQuality(q)
            }
            pm.addThermalStatusListener({ r -> handler.post(r) }, listener)
            thermalListener = listener
            powerManager = pm
        }
    }

    /** Phase 2.2: kept for release() to unregister (thermal listener leak fix). */
    @Volatile private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
    @Volatile private var powerManager: PowerManager? = null

    // public API

    override fun attachSurface(surface: Surface) {
        handler.post { initGl(surface) }
    }

    override fun detachSurface() {
        if (released) return
        // Phase 2.2: the Main thread waits ONLY until the EGL WINDOW surface is detached —
        // the heavyweight MediaCodec releases continue asynchronously on the render thread
        // (their output surfaces are offscreen, not the window surface), so navigation /
        // rotation never stalls up to 1.5 s behind codec teardown.
        val latch = CountDownLatch(1)
        if (!handler.post { detachWindowSurfaceAsync(latch); dispatch(Event.SurfaceLost) }) return
        latch.await(500, TimeUnit.MILLISECONDS)   // the Surface must be idle when surfaceDestroyed returns
    }

    /**
     * The Phase 2.2 split of the old synchronous teardown: (1) the CHEAP, contract-required
     * part — nothing may write to the SurfaceView's surface after the latch counts down —
     * runs inline on the render thread; (2) the heavyweight codec + GL-context teardown is
     * QUEUED, releasing the instances captured at detach time (a fast re-attach creates new
     * ones in the fields — the queued work must never touch those).
     */
    private fun detachWindowSurfaceAsync(windowIdle: CountDownLatch) {
        val gone = decoders.takeAllForTeardown()
        // GL objects below belong to the OLD context: delete them ONLY under that context —
        // a fast re-attach may already have bound a NEW context on this thread, and GL
        // deletes issued under it would hit the WRONG context (leaks / deleted-live ids).
        // H3: makeCurrent() can fail after the window surface died. The deletes are then retried
        // in the deferred teardown (not skipped forever), and the EGL context is released either
        // way — destroying it frees the objects that lived in it.
        val targetAtDetach = target; target = null
        val orchAtDetach = orch; orch = null
        val glAtDetach = gl; gl = null
        val current = runCatching { glAtDetach?.makeCurrent() == true }.getOrDefault(false)
        // Renderers, FBO pool and texture cache go now; the decoders' output Surfaces do NOT:
        // the codecs taken above are still alive and would error out on a dead Surface (the
        // codec-first order of teardownGl). They are released in finishGl, after the codecs.
        if (current) {
            runCatching { targetAtDetach?.release() }
            runCatching { orchAtDetach?.releaseRenderers() }
        }
        windowIdle.countDown()
        val finishGl = Runnable {
            // The old context (a fast re-attach may have bound a new one meanwhile): the
            // deferred deletes below belong to it.
            if (runCatching { glAtDetach?.makeCurrent() == true }.getOrDefault(false)) {
                if (!current) {
                    runCatching { targetAtDetach?.release() }
                    runCatching { orchAtDetach?.releaseRenderers() }
                }
                runCatching { orchAtDetach?.releaseVideoSources() }
            }
            runCatching { glAtDetach?.release() }
        }
        if (gone.isEmpty()) {
            finishGl.run()
            return
        }
        val posted = handler.post {
            val codecs = CountDownLatch(gone.size)
            gone.forEach { runCatching { it.release { codecs.countDown() } } }
            // H3: wait for the codecs on a DAEMON THREAD, never on the render thread (the old
            // inline 800 ms await blocked the render loop and the next re-attach). The GL
            // teardown is posted back once they are gone.
            Thread({
                try {
                    codecs.await(800, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                if (!handler.post(finishGl)) finishGl.run()
            }, "cf-gl-teardown").apply { isDaemon = true }.start()
        }
        if (!posted) {
            gone.forEach { runCatching { it.release {} } }
            finishGl.run()
        }
    }

    override fun setProject(project: EditorProject) {
        pendingProject = project
        if (applyPosted.compareAndSet(false, true)) handler.post {
            applyPosted.set(false)
            pendingProject?.let { applyProject(it) }
        }
    }

    /**
     * Live drag state — preview only, never persisted (see
     * [PreviewController.setTransientOverride]).
     */
    override fun setTransientOverride(override: TransientOverride?) {
        if (released) return
        // Throttled by the caller (the ViewModel's conflated channel): each
        // post is one gesture frame; the render thread applies them in order.
        handler.post { applyTransientOverride(override) }
    }

    /**
     * Applies the live drag state on the render thread: the next tick renders it on top of the
     * project (transform/effects) and the audio mixer gains the live volume. Decoder identity keys
     * exclude volume, so dragging a fader NEVER restarts decoding.
     */
    private fun applyTransientOverride(override: TransientOverride?) {
        if (transientOverride == override) return
        // Compare (clipId, volume) as a PAIR: a drag that switches clips while holding the
        // same numeric volume would otherwise look "unchanged" and skip audio.setSources —
        // leaving the PREVIOUS clip's override active on the audio mixer.
        val volumeChanged =
            (override?.clipId to override?.volume) != (transientOverride?.clipId to transientOverride?.volume)
        transientOverride = override
        if (volumeChanged) {
            val p = project
            val pl = plan
            if (p != null && pl != null) audio.setSources(audioSourcesFor(p, pl, override))
        }
        invalidate()
        wake()
    }

    private val mainHandler = Handler(android.os.Looper.getMainLooper())

    override fun sampleKeyColor(clipId: String, canvasX: Float, canvasY: Float, onResult: (Int?) -> Unit) {
        if (released) return
        handler.post {
            // The pixels come from the frame just rendered (the layers the key will see).
            val color = orch?.sampleKeyColor(clipId, canvasX, canvasY, EYEDROPPER_RADIUS_PX)
            mainHandler.post { onResult(color) }
        }
    }

    override fun sampleScreenColor(clipId: String, onResult: (Int?) -> Unit) {
        if (released) return
        handler.post {
            val color = orch?.sampleScreenColor(clipId)
            mainHandler.post { onResult(color) }
        }
    }

    override fun play() { handler.post { dispatch(Event.Play) } }
    override fun pause() { handler.post { dispatch(Event.Pause) } }

    override fun seekTo(us: Long, precise: Boolean) {
        handler.post {
            dispatch(Event.Seek(us, precise))
            maybeLandSeekEagerly()
        }
    }

    /**
     * seekTo used to dispatch `Event.SeekLanded` in the SAME handler message — before
     * PreviewVideoDecoder flushed or decoded a single frame at the new position, so State.Seeking
     * collapsed instantly (StartTimeout / pre-seek frames flashing when seeking during playback).
     */
    private fun maybeLandSeekEagerly() {
        if (gl == null || released) dispatch(Event.SeekLanded)
    }

    override fun stepFrames(frames: Int) {
        handler.post {
            if (machine is State.Playing) dispatch(Event.Pause)
            val idx = pacer.frameIndexAt(clock.positionUs()) + frames
            dispatch(Event.Seek(pacer.frameStartUs(idx.coerceAtLeast(0)), true))
            maybeLandSeekEagerly()
        }
    }

    override fun setScrubbing(active: Boolean) {
        handler.post {
            scrubbing = active
            governor.setScrubbing(active)
            // Finger lifted: re-seek EXACTLY (scrub frames may be a few frames early) and re-sync audio.
            if (!active && machine !is State.Playing) {
                dispatch(Event.Seek(clock.positionUs(), true))
                maybeLandSeekEagerly()
            }
        }
    }

    override fun onMemoryPressure(pressed: Boolean) {
        handler.post { applyQuality(governor.onMemoryPressure(pressed)) }
    }

    /**
     * Pure query — the decision table with THIS device's cached caps (never scans codecs on the
     * caller's thread).
     */
    override fun tuningFor(
        previewQuality: app.clipforge.core.model.settings.AppSettings.PreviewQuality,
        performanceMode: app.clipforge.core.model.settings.AppSettings.PerformanceMode,
    ): PreviewTuning =
        PreviewTuning.from(previewQuality, performanceMode, deviceCapsStore.peek() ?: PreviewTuning.DeviceCaps.UNKNOWN)

    /**
     * Apply the settings tuning LIVE — the governor base (render scale), the edit-time cap, the
     * decoder hard cap and the render bound.
     */
    override fun applyTuning(t: PreviewTuning) {
        if (released) return
        handler.post {
            if (t == tuning) return@post
            tuning = t
            editTimeMaxFps = t.editTimeMaxFps.coerceIn(1, 120)
            decoderHardCap = t.decoderHardCap
            applyQuality(governor.setBaseQuality(t.baseQuality))
        }
    }

    // ANR fix: edit-time frame cap (see PreviewController.setEditTimeFrameCap). Written from any
    // thread, read on the render thread — Int is atomic enough.
    @Volatile private var editTimeMaxFps: Int = PreviewTuning.DEFAULT.editTimeMaxFps

    override fun setEditTimeFrameCap(maxFps: Int?) {
        // Clamp to sane bounds (1..120); null restores the TUNING's cap (the settings tuning
        // owns the default now), NOT "unlimited" — the vsync-per-invalidation storm is what ANR'd the
        // app.
        editTimeMaxFps = (maxFps ?: tuning.editTimeMaxFps).coerceIn(1, 120)
        handler.post {
            // Re-arm the loop if an edit is waiting: the previous skip may
            // have stopped re-posting (nextTickNanos gated the re-schedule).
            wake()
        }
    }

    override fun diagnostics(): String = diagnosticsText

    override fun release() {
        if (released) return
        released = true
        // Phase 2.2: the thermal listener registered in init is unregistered here (it used to
        // leak for the whole process lifetime, one per preview controller).
        runCatching { thermalListener?.let { l -> powerManager?.removeThermalStatusListener(l) } }
        thermalListener = null
        powerManager = null
        val latch = CountDownLatch(1)
        handler.post {
            dispatch(Event.Release)
            teardownGl()
            audio.release()
            audioFocus.abandon()
            latch.countDown()
            thread.quitSafely()
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
    }

    // project

    private fun applyProject(p: EditorProject) {
        val newPlan = TimelineRenderPlan.fromProject(p)
        // M18: a sticky preview error is cleared only when a DIFFERENT project loads — every edit
        // of the same project (applyProject runs per edit) used to wipe the error banner.
        val projectChanged = lastAppliedProjectId != p.metadata.projectId
        lastAppliedProjectId = p.metadata.projectId
        project = p
        plan = newPlan
        timeline = newPlan.toPreviewTimeline()
        durationUs = newPlan.durationUs
        val (num, den) = previewFrameRate(p)
        pacer = FramePacer(num, den)
        decoders.resetForProject()
        // Audio: same contributions as the export mixdown. Unchanged sources keep their decoders.
        // A live volume drag survives a project reload (the override stays applied on top).
        audio.setSources(audioSourcesFor(p, newPlan, transientOverride))
        // P2.11: a (re)load of a project is a fresh start — a TRANSIENT decode failure from a
        // previous project (or an earlier load of this one) must not stay pinned over the
        // preview forever. Persistent failures re-publish on their own as they occur.
        publish(
            missing = newPlan.missingSourceRefs,
            error = if (projectChanged) CLEAR_ERROR else null,
        )
        applyQuality(governor.quality)
        if (machine is State.Idle) dispatch(Event.Loaded(durationUs))
        else if (clock.positionUs() > durationUs) { dispatch(Event.Seek(durationUs, true)) }
        invalidate()
        pacer.invalidate()
        refreshDiagnostics()
        wake()
    }

    /**
     * P2.11: clears a sticky preview error (a transient decoder/codec hiccup that already
     * resolved). The publish() sentinel below keeps `null` meaning "no change" for every other
     * caller while letting applyProject force the reset.
     */
    override fun clearError() {
        handler.post { publish(error = CLEAR_ERROR) }
    }

    // transport

    private fun dispatch(e: Event) {
        val live = clock.positionUs()
        val out = TransportMachine.reduce(machine, e, durationUs, live)
        machine = out.state
        out.effects.forEach { execute(it) }
        publish()
        if (out.effects.isNotEmpty() || e is Event.Loaded) wake()
    }

    private fun execute(fx: Effect) {
        when (fx) {
            is Effect.ClockSeek -> { clock.seek(fx.us); _position.value = fx.us }
            Effect.ClockPlay -> if (!audio.hasSources) clock.play()      // otherwise the audio thread starts the clock
            Effect.ClockPause -> clock.pause()
            is Effect.AudioSeek -> if (!scrubbing) audio.seek(fx.us) else audioDirty = true   // no audio decoding while the finger drags
            Effect.AudioPlay -> {
                // Without the audio output (a call in progress) playback must not start at all;
                // the transport returns to paused like after a user pause.
                if (!audioFocus.request()) {
                    handler.post { dispatch(Event.Pause) }
                    return
                }
                playStartMs = SystemClock.uptimeMillis()
                audio.play()
            }
            Effect.AudioPause -> { audio.pause(); audioFocus.abandon() }
            is Effect.FlushPipelines -> { pacer.reset(); decoders.clearPendingLatches(); invalidate() }
            is Effect.PrimeFrame -> { startingSince = SystemClock.uptimeMillis(); if (audioDirty) { audio.seek(fx.us); audioDirty = false } }
            Effect.RenderOnce -> invalidate()
            Effect.ReleaseAll -> Unit
        }
    }

    /** Something visible may have changed: render at least once and keep ticking until every layer has its frame. */
    private fun invalidate() {
        dirty = true
        awaitingFrameSince = SystemClock.uptimeMillis()
        // NOTE: a throttledEditPending flag is NOT cleared here on purpose — the delayed wake
        // armed alongside it renders the newest state at the due instant anyway, so re-arming
        // the vsync chain per invalidation would only rebuild the per-vsync tick storm.
    }

    // vsync loop

    /**
     * ANR fix: earliest uptime-nanos at which the render thread may present ANOTHER edit-time (not
     * playing) frame. Kept on the render thread.
     */
    private var nextEditRenderNanos = 0L

    /** ANR fix: edit-time frame cap gate. */
    private fun editRenderDue(nowNanos: Long): Boolean {
        if (nowNanos < nextEditRenderNanos) return false
        nextEditRenderNanos = nowNanos + 1_000_000_000L / editTimeMaxFps
        return true
    }

    /** Consecutive failed ticks; the vsync loop stops rescheduling itself at [maxTickFailures]. */
    private var tickFailures = 0
    private val maxTickFailures = 5

    private fun wake() {
        if (loopScheduled || released || gl == null) return
        val c = choreographer ?: return
        loopScheduled = true
        // postFrameCallback (API 16+) instead of postVsyncCallback (API 36) so the app can install on
        // older devices.
        c.postFrameCallback { frameTimeNanos ->
            loopScheduled = false
            val present = frameTimeNanos + displayPeriodNanos
            if (lastVsyncNanos != 0L) {
                val d = frameTimeNanos - lastVsyncNanos
                if (d in 4_000_000L..50_000_000L) displayPeriodNanos = (displayPeriodNanos * 7 + d) / 8   // smoothed
            }
            lastVsyncNanos = frameTimeNanos
            try {
                Trace.beginSection("cf.preview.tick")
                tick(present)
                tickFailures = 0
            } catch (t: Throwable) {
                // Report once per failure streak; a persistent failure (e.g. shader link) must not
                // re-run and re-publish every vsync.
                if (++tickFailures == 1) publish(error = "preview tick failed: ${t.message}")
            } finally {
                Trace.endSection()
            }
            if (tickFailures < maxTickFailures && needsLoop() && !throttledEditPending) wake() else lastVsyncNanos = 0L
        }
    }

    private fun needsLoop(): Boolean {
        val s = machine
        return s is State.Playing || s is State.Starting || s is State.Seeking || dirty || awaitingFrameSince != 0L
    }

    /**
     * ANR fix companion: a pending edit frame throttled past [nextEditRenderNanos] needs ONE
     * future wake, not a Choreographer re-post every vsync. `editWakeScheduled` collapses
     * repeated requests (every throttled tick asks again) into a single delayed post; the wake
     * itself is an ordinary [handler] message on the render thread, so the vsync chain ends and
     * the CPU idles until the frame is actually due.
     */
    private var editWakeScheduled = false
    /**
     * Set by tick() when it deferred a frame for the edit-time cap and cleared once the frame
     * renders: while set, the ONLY pending loop work is a throttled edit, so the vsync chain's
     * tail must NOT re-post (the delayed wake owns the reschedule).
     */
    private var throttledEditPending = false

    private fun scheduleEditRenderWake() {
        if (editWakeScheduled || released || gl == null) return
        val delayNanos = (nextEditRenderNanos - System.nanoTime()).coerceAtLeast(0L)
        // Round UP (+1 ms margin): firing a hair early would ping-pong a 0-delay reschedule.
        editWakeScheduled = true
        handler.postDelayed({
            editWakeScheduled = false
            if (!released && needsLoop()) wake()
        }, (delayNanos + 1_999_999L) / 1_000_000L)
    }

    private fun tick(presentNanos: Long) {
        val g = gl ?: return
        val o = orch ?: return
        val p = project ?: return
        val pl = plan ?: return
        if (!g.makeCurrent()) { publish(error = "preview surface lost"); teardownGl(); return }
        val nowMs = SystemClock.uptimeMillis()
        val st = machine
        val playing = st is State.Playing

        // which timeline instant is due
        var decision: FramePacer.Decision? = null
        val pos: Long
        if (playing) {
            if (clock.positionUs() >= durationUs) { dispatch(Event.ReachedEnd); return }
            decision = pacer.onPresent(presentNanos, displayPeriodNanos, clock)
            pos = decision.frameStartUs.coerceIn(0L, durationUs)
        } else {
            pos = clock.positionUs().coerceIn(0L, durationUs)
        }

        // decoder allocation (pure policy, executed here)
        Trace.beginSection("cf.preview.reconcile")
        val cap = DecoderBudget.compute(deviceMaxInstances, governor.quality.decoderCap, decoderHardCap)
        decoders.reconcile(pos, playing || st is State.Starting, nowMs, timeline, cap, o) { degraded ->
            if (degraded != _state.value.degraded) publish(degraded = degraded)
        }
        Trace.endSection()

        // start gating: do not start the clock until frames AND audio are ready
        if (st is State.Starting) {
            val ready = firstFramesReady(pos) && audio.isReady()
            if (ready) dispatch(Event.FirstFrameReady)
            else if (nowMs - startingSince > START_TIMEOUT_MS) dispatch(Event.StartTimeout)
        }

        // Safety net: if the audio engine could not start the clock (no AudioTrack…), free-run instead of freezing.
        if (machine is State.Playing && !clock.isPlaying && nowMs - playStartMs > CLOCK_START_GRACE_MS) clock.play()

        val activeNow = machine
        val mustRender = dirty || awaitingFrameSince != 0L ||
            (decision != null && decision.action == FramePacer.Action.RENDER) ||
            activeNow is State.Starting || activeNow is State.Seeking
        if (!mustRender) return
        // ANR fix: while NOT playing (edit invalidations / settle re-renders) the present rate is
        // capped at editTimeMaxFps — the vsync-per-change storm is what froze input dispatch for 10 s
        // on device. Starting/Seeking are EXEMPT (playback priming / seek settles are
        // latency-critical — see editThrottleApplies): the cap must never delay the first frame
        // after Play or stretch a seek settle right after an edit.
        if (editThrottleApplies(st, scrubbing, transientOverride != null) && !editRenderDue(System.nanoTime())) {
            // Not due yet — ONE delayed wake at the due instant instead of re-posting a
            // Choreographer callback every vsync (the busy-spin: wake() → tick() → not due →
            // wake() … burned a core while an edit waited out the cap). needsLoop() below then
            // sees a quiet machine and the vsync chain ends here.
            throttledEditPending = true
            scheduleEditRenderWake()
            return
        }
        throttledEditPending = false

        val t0 = System.nanoTime()

        // pull the wanted frame of every active layer
        val mode = if (scrubbing) SeekPolicy.Mode.SCRUB else SeekPolicy.Mode.EXACT
        val toLatch = ArrayList<Triple<String, app.clipforge.media.rendering.gl.VideoTextureSource, Long>>(4)
        // Frames that arrived too late for the previous vsync latch now (non-blocking).
        decoders.pendingLatchIds().forEach { id -> runCatching { o.videoSource(id)?.updateFrame() }; decoders.clearPendingLatch(id) }
        var settled = true
        for (clip in timeline.activeAt(pos)) {
            val d = decoders.decoder(clip.id)
            val src = o.videoSource(clip.id)
            if (d == null || src == null) {
                settled = settled && decoders.isBlockedOrRefused(clip.id)
                continue
            }
            val sourceUs = clip.sourceUsAt(pos)
            decoders.markUsed(clip, sourceUs, nowMs)
            val seen = src.arrivals()
            val r = d.frameFor(sourceUs, mode)
            when (r) {
                is PreviewVideoDecoder.FrameResult.Shown -> toLatch.add(Triple(clip.id, src, seen))
                is PreviewVideoDecoder.FrameResult.Waiting -> if (!d.failed) settled = false
                PreviewVideoDecoder.FrameResult.Hold -> Unit
            }
        }
        // Latch with ONE shared small budget (3 layers must not cost 3× the wait).
        val deadline = SystemClock.uptimeMillis() + LATCH_BUDGET_MS
        var missedLatch = false
        for ((id, src, seen) in toLatch) {
            val left = (deadline - SystemClock.uptimeMillis()).coerceAtLeast(0L)
            if (!src.awaitArrivalAfter(seen, left)) {
                decoders.addPendingLatch(id)
                // The layer's new frame missed this vsync: the composition below still
                // shows the stale pre-seek picture. Without this, a paused seek saw
                // settled=true, immediately went SeekLanded -> Paused and STOPPED the
                // render loop — the pending-latch update never ran and the stale frame
                // stayed on screen. Stay unsettled; dirty is re-armed after the compose
                // below clears it (missedLatch).
                settled = false
                missedLatch = true
            }
        }

        // compose with THE export renderer, then present on the right vsync
        val tgt = target ?: return
        Trace.beginSection("cf.preview.compose"); o.renderFrame(p, pl, pos, tgt.fbo, transientOverride); Trace.endSection()
        // An image that failed to decode surfaces as a visible preview error naming the source — never
        // a silent black layer.
        o.failedImageSourceIds.firstOrNull()?.let { failedId ->
            val name = p.mediaSources.images.firstOrNull { it.id == failedId }?.displayName
            if (name != null && curPreviewErrorImageId != failedId) {
                curPreviewErrorImageId = failedId
                publish(error = "Image '$name' could not be loaded and was skipped.")
            }
        } ?: run { if (curPreviewErrorImageId != null) curPreviewErrorImageId = null }
        presentPreviewFrame(g, tgt, decision?.presentationNanos ?: presentNanos)

        dirty = false
        // A layer whose frame missed the vsync latch above still shows the stale picture:
        // keep the loop alive so the NEXT tick's pending-latch update can present it.
        if (missedLatch) dirty = true
        if (settled && awaitingFrameSince != 0L) awaitingFrameSince = 0L
        if (awaitingFrameSince != 0L && nowMs - awaitingFrameSince > SETTLE_TIMEOUT_MS) awaitingFrameSince = 0L

        // The bounded timeout below keeps a stalled decoder from freezing the transport in Seeking
        // forever.
        val m = machine
        if (m is State.Seeking) {
            if (seekingSinceMs == 0L) seekingSinceMs = nowMs
            if (settled || nowMs - seekingSinceMs > SEEK_LAND_TIMEOUT_MS) {
                seekingSinceMs = 0L
                dispatch(Event.SeekLanded)
            }
        } else {
            seekingSinceMs = 0L
        }

        // bookkeeping
        _position.value = if (playing) clock.positionUs().coerceAtMost(durationUs) else pos
        val publishDue = stats.onPresented(nowMs)
        if (publishDue) publish()
        if (playing) {
            val summary = stats.onPlayingFrame(
                dropped = decision?.dropped ?: 0,
                renderNanos = System.nanoTime() - t0,
                nowMs = nowMs,
            )
            if (summary != null) closeStatsWindow(summary)
        }
    }

    private fun closeStatsWindow(summary: PreviewStatsTracker.WindowSummary) {
        val budgetMs = pacer.frameDurationUs / 1000.0
        val before = governor.quality
        val q = governor.onWindow(summary.frames, summary.dropped, summary.avgRenderMs, budgetMs)
        if (q != before) applyQuality(q)
        publish(perf = "%d fps · drop %d · %.1f ms · %d dec · %s".format(
            summary.frames, summary.dropped, summary.avgRenderMs, decoders.count, q.name))
        refreshDiagnostics()
    }

    /** Plain-text snapshot for bug reports (render thread; read from any thread). */
    private fun refreshDiagnostics() {
        val s = decoders.snapshot()
        diagnosticsText = formatPreviewDiagnostics(
            PreviewDiagnosticsSnapshot(
                state = machine,
                positionUs = clock.positionUs(),
                durationUs = durationUs,
                clockPlaying = clock.isPlaying,
                hardSnaps = clock.hardSnaps,
                quality = governor.quality,
                ceiling = governor.ceiling,
                deviceMaxInstances = deviceMaxInstances,
                displayPeriodNanos = displayPeriodNanos,
                tuning = tuning,
                editTimeMaxFps = editTimeMaxFps,
                decoderHardCap = decoderHardCap,
                totalPresented = stats.totalPresented,
                totalDropped = stats.totalDropped,
                audioUnderrunFrames = audio.underrunFrames,
                audioCappedCount = audio.cappedCount,
                decoderCount = s.count,
                decoderEntries = s.entries,
                blocked = s.blocked,
                failures = s.failures,
                refused = s.refused,
            )
        )
    }

    private fun firstFramesReady(pos: Long): Boolean = decoders.firstFramesReady(pos, timeline)

    // GL

    private fun initGl(surface: Surface) {
        teardownGl()
        val g = GlRenderContext.createWindow(surface) ?: run { publish(error = "EGL window creation failed"); return }
        if (!g.makeCurrent()) { g.release(); publish(error = "EGL makeCurrent failed"); return }
        gl = g
        val p = project
        val (w, h) = previewSizeFor(p, governor.quality)
        orch = CompositionOrchestrator(
            appContext, w, h,
            // A matte that finished after the loop went idle (paused video) needs one more
            // render to reach the screen; the stage never re-infers a picture it already has.
            onCutoutMatteReady = { handler.post { invalidate(); wake() } },
        )
        target = PreviewTarget(w, h)
        refreshDiagnostics()
        invalidate()
        if (machine is State.Released) return
        wake()
    }

    private fun teardownGl() {
        // Codecs must be gone BEFORE their Surfaces are destroyed (otherwise the codec thread errors out).
        val gone = decoders.takeAllForTeardown()
        val latch = CountDownLatch(gone.size)
        gone.forEach { it.release { latch.countDown() } }
        if (gone.isNotEmpty()) latch.await(800, TimeUnit.MILLISECONDS)
        runCatching { gl?.makeCurrent() }
        target?.release(); target = null
        orch?.releaseGl(); orch = null
        gl?.release(); gl = null
    }

    private fun applyQuality(q: QualityGovernor.Quality) {
        val (w, h) = previewSizeFor(project, q)
        val g = gl
        val t = target
        val needsResize = g != null && t != null && (t.width != w || t.height != h)
        if (needsResize && g?.makeCurrent() != true) {
            // M18: check the context BEFORE resizing either side — the orchestrator used to be
            // resized while the target stayed at the old size (a mismatched pair on failure).
            // The surface re-attach path re-creates both at the right size anyway.
            return
        }
        orch?.resize(w, h)
        if (needsResize) t?.resize(w, h)
        invalidate()
        publish(quality = q)
        wake()
    }

    private fun previewSizeFor(p: EditorProject?, q: QualityGovernor.Quality): Pair<Int, Int> {
        val cw = p?.canvas?.width ?: 1280
        val ch = p?.canvas?.height ?: 720
        // The tuning's long-side bound (HIGH preview quality raises it).
        return QualityGovernor.previewSize(cw, ch, q, tuning.longSideMax)
    }

    // state publishing

    private fun publish(
        error: String? = null,
        perf: String? = null,
        degraded: Boolean? = null,
        quality: QualityGovernor.Quality? = null,
        missing: List<String>? = null,
    ) {
        val cur = _state.value
        _state.value = cur.copy(
            isPlaying = machine is State.Playing,
            isStarting = machine is State.Starting,
            degraded = degraded ?: cur.degraded,
            quality = quality ?: governor.quality,
            presentedFrames = stats.totalPresented,
            droppedFrames = stats.totalDropped,
            audioUnderrunFrames = audio.underrunFrames,
            audioCappedCount = audio.cappedCount,
            missingSources = missing ?: cur.missingSources,
            // P2.11: CLEAR_ERROR is the explicit reset sentinel (a bare null means "unchanged"
            // for every other caller — a sticky error could never be cleared before).
            error = if (error === CLEAR_ERROR) null else error ?: cur.error,
            perf = perf ?: cur.perf,
        )
    }

    private companion object {
        const val START_TIMEOUT_MS = 500L
        const val CLOCK_START_GRACE_MS = 400L
        const val SETTLE_TIMEOUT_MS = 2000L
        /** P2.11: the publish() sentinel that resets a sticky preview error to null. */
        val CLEAR_ERROR: String? = "\u0000clear-error-sentinel"
        /**
         * How long a seek may stay unsettled (decoder stuck) before SeekLanded is forced — bounded so
         * the transport never freezes.
         */
        const val SEEK_LAND_TIMEOUT_MS = 500L
        /** Total time per frame spent waiting for freshly released frames to reach their textures. */
        const val LATCH_BUDGET_MS = 5L

        /** Radius of the eyedropper's sampling box, in pixels of the source texture. */
        const val EYEDROPPER_RADIUS_PX = 4

    }

}
