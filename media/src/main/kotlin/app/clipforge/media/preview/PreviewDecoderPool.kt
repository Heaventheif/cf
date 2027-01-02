package app.clipforge.media.preview

import android.content.Context
import app.clipforge.media.preview.core.ClipSpec
import app.clipforge.media.preview.core.DecoderAllocator
import app.clipforge.media.preview.core.PreviewTimeline
import app.clipforge.media.rendering.gl.CompositionOrchestrator

/**
 * PreviewDecoderPool — owns every preview decoder and its bookkeeping. RENDER-THREAD
 * CONFINED: only GlPreviewController's render loop calls the methods here; decoder-thread
 * callbacks arrive through [postToRenderThread]. The pool decides nothing about allocation
 * policy (pure DecoderAllocator) — it executes the plan and tracks lifecycle/failures.
 */
internal class PreviewDecoderPool(
    private val appContext: Context,
    private val isRenderThread: () -> Boolean,
    private val postToRenderThread: (() -> Unit) -> Unit,
    private val orchestrator: () -> CompositionOrchestrator?,
    private val releaseVideoSourceLater: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val onFailureHandled: () -> Unit,
) {

    /** Read-only view for diagnostics (render thread only). */
    data class Snapshot(
        val count: Int,
        val entries: List<String>,
        val blocked: Set<String>,
        val failures: Map<String, Int>,
        val refused: Set<String>,
    )

    private val allocator = DecoderAllocator()
    private val decoders = LinkedHashMap<String, PreviewVideoDecoder>()
    private val residents = HashMap<String, DecoderAllocator.Resident>()
    private val blocked = HashSet<String>()
    private val failures = HashMap<String, Int>()
    private val pendingLatch = HashSet<String>()
    private val refused = HashSet<String>()
    private var zombieCounter = 0

    /** Number of live decoders (diagnostics; render thread only). */
    val count: Int get() = decoders.size

    private fun requireRenderThread() {
        check(isRenderThread()) { "PreviewDecoderPool is render-thread confined" }
    }

    /** Clears per-project retry/block state when a new project is applied (warm decoders stay). */
    fun resetForProject() {
        requireRenderThread()
        blocked.clear()
        failures.clear()
    }

    /**
     * Executes the pure allocator plan for one tick: close, handoff, open. [cap] comes from
     * DecoderBudget; [onDegraded] reports the refused-layer flag.
     */
    fun reconcile(
        pos: Long,
        playing: Boolean,
        nowMs: Long,
        timeline: PreviewTimeline,
        cap: Int,
        orchestrator: CompositionOrchestrator,
        onDegraded: (Boolean) -> Unit,
    ) {
        requireRenderThread()
        val alloc = allocator.plan(pos, playing, timeline, residents, cap, nowMs)
        refused.clear()
        refused.addAll(alloc.refused)
        alloc.close.forEach { closeDecoder(it, orchestrator) }
        alloc.handoffs.forEach { h ->
            val d = decoders.remove(h.fromClipId)
            residents.remove(h.fromClipId)
            if (d != null) {
                d.retarget(h.to)
                decoders[h.to.id] = d
                orchestrator.renameVideoSource(h.fromClipId, h.to.id)
                residents[h.to.id] = DecoderAllocator.Resident(h.to, nowMs, d.lastSourceUs())
            }
        }
        alloc.open.forEach { if (it.clip.id !in blocked) openDecoder(it.clip, nowMs, orchestrator) }
        onDegraded(alloc.degraded)
    }

    fun decoder(id: String): PreviewVideoDecoder? = decoders[id]

    fun isBlockedOrRefused(id: String): Boolean = id in blocked || id in refused

    fun markUsed(clip: ClipSpec, sourceUs: Long, nowMs: Long) {
        residents[clip.id]?.let { residents[clip.id] = it.copy(lastUsedMs = nowMs, lastSourceUs = sourceUs) }
    }

    fun pendingLatchIds(): List<String> = pendingLatch.toList()

    fun clearPendingLatch(id: String) {
        pendingLatch.remove(id)
    }

    fun addPendingLatch(id: String) {
        pendingLatch.add(id)
    }

    /** Drops every pending-latch marker (transport FlushPipelines). */
    fun clearPendingLatches() {
        requireRenderThread()
        pendingLatch.clear()
    }

    /** Start gating: every active layer either has no decoder, failed/blocked, or is near ready. */
    fun firstFramesReady(pos: Long, timeline: PreviewTimeline): Boolean = timeline.activeAt(pos).all { c ->
        val d = decoders[c.id]
        d == null || d.failed || c.id in blocked || d.hasFrameNear(c.sourceUsAt(pos))
    }

    /**
     * Captures every decoder and clears the pool bookkeeping for surface/detach teardown.
     * The caller owns releasing the returned instances (and their Surfaces afterwards).
     */
    fun takeAllForTeardown(): List<PreviewVideoDecoder> {
        requireRenderThread()
        val gone = decoders.values.toList()
        decoders.clear()
        residents.clear()
        pendingLatch.clear()
        return gone
    }

    /** Render-thread snapshot for diagnostics formatting. */
    fun snapshot(): Snapshot {
        requireRenderThread()
        return Snapshot(
            count = decoders.size,
            entries = decoders.entries.map { (id, d) -> "$id[open=${d.isOpen} failed=${d.failed}]" },
            blocked = blocked.toSet(),
            failures = failures.toMap(),
            refused = refused.toSet(),
        )
    }

    private fun openDecoder(clip: ClipSpec, nowMs: Long, o: CompositionOrchestrator) {
        val surface = o.attachVideoSource(clip.id) ?: run {
            onError("no GL surface for ${clip.id}")
            return
        }
        // The failing INSTANCE travels with the report: a late error of a decoder that was
        // already replaced must not close the healthy re-open under the same clip id.
        var created: PreviewVideoDecoder? = null
        created = PreviewVideoDecoder(appContext, clip, surface) { msg ->
            val failing = created
            postToRenderThread { onDecoderFailed(clip.id, failing, msg) }
        }
        decoders[clip.id] = created
        residents[clip.id] = DecoderAllocator.Resident(clip, nowMs, clip.sourceInUs)
    }

    private fun closeDecoder(id: String, o: CompositionOrchestrator) {
        val d = decoders.remove(id)
        residents.remove(id)
        pendingLatch.remove(id)
        if (d == null) return
        // Free the clip id immediately (a re-open must not collide), destroy the OES surface only AFTER the codec is gone.
        val zombie = "$id#z${zombieCounter++}"
        o.renameVideoSource(id, zombie)
        d.release { releaseVideoSourceLater(zombie) }
    }

    private fun onDecoderFailed(clipId: String, decoder: PreviewVideoDecoder?, msg: String) {
        requireRenderThread()
        val o = orchestrator() ?: return
        if (decoder != null && decoders[clipId] !== decoder) return
        closeDecoder(clipId, o)
        val n = (failures[clipId] ?: 0) + 1
        failures[clipId] = n
        if (n > MAX_REOPEN) {
            blocked.add(clipId)
            onError("Clip could not be decoded in preview: $msg")
        }
        onFailureHandled()
    }

    private companion object {
        const val MAX_REOPEN = 2
    }
}
