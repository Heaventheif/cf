package app.clipforge.media.preview

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Process
import android.os.Trace
import app.clipforge.core.model.media.AudioSampleRate
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.rendering.ContentVersion
import app.clipforge.media.audio.dsp.AudioDspChain
import app.clipforge.media.preview.core.AlignedPcmRing
import app.clipforge.media.preview.core.AudioPositionTracker
import app.clipforge.media.preview.core.AudioBlockMixer
import app.clipforge.media.preview.core.AudioSourceSpec
import app.clipforge.media.preview.core.AudioTime
import app.clipforge.media.preview.core.LinearResampler
import app.clipforge.media.preview.core.MasterClock
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** An audio source of the preview: the spec (timing/gain) plus where to decode it from. */
internal data class PreviewAudioSource(val spec: AudioSourceSpec, val uri: String) {
    /**
     * Identity of the DECODED stream: only what changes the aligned PCM (file, placement,
     * in-point, speed).
     */
    // M12: 64-bit structural key instead of the 32-bit uri.hashCode() (collisions shared one feeder).
    val key: String
        get() = ContentVersion.of(uri, spec.startUs, spec.durationUs, spec.sourceInUs, spec.speed).toString()
}

/**
 * PreviewAudioEngine — ONE mixed AudioTrack for the whole timeline, and the MASTER CLOCK. a
 * slow decoder can never stall the clock: missing frames are silence (counted as underruns).
 */
internal class PreviewAudioEngine(
    private val context: Context,
    private val clock: MasterClock,
    private val limiter: (Float) -> Float,
    private val onProblem: (String) -> Unit,
) {
    private sealed interface Cmd {
        data class Seek(val posUs: Long) : Cmd
        data object Play : Cmd
        data object Pause : Cmd
        data class Sources(val list: List<PreviewAudioSource>) : Cmd
        data object Release : Cmd
    }

    private val queue = LinkedBlockingQueue<Cmd>()
    private val thread = Thread({ loop() }, "cf-audio-mix")

    /**
     * Runs retired-feeder stop() OFF the mixer thread: stop() joins up to
     * STOP_JOIN_TIMEOUT_MS per feeder; running it inline could stall the mix loop for
     * MAX_FEEDERS × timeout. Single-threaded keeps the stop order deterministic.
     */
    private val retiredStoppers = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "cf-audio-retire").also { it.isDaemon = true }
    }
    /**
     * Pause-time clock state, published by the mixer thread on pause for
     * playedSinceRestart()'s AudioPositionTracker validation (same-thread confined).
     */
    private var restartFrameAtPause = 0L
    private var nextFrameAtPause = 0L
    private val pauseTracker = AudioPositionTracker(AudioSampleRate.HZ)

    @Volatile var hasSources: Boolean = false
        private set
    /** Audio sources omitted by the feeder budget at the last maintenance pass (UI hint). */
    @Volatile var cappedCount: Int = 0
        private set
    @Volatile var underrunFrames: Long = 0L
        private set
    @Volatile private var readyFlag = true
    /** Set synchronously by play()/pause() so a queued Play that was already cancelled by a Pause is ignored. */
    @Volatile private var wantPlay = false

    init { thread.start() }

    fun setSources(list: List<PreviewAudioSource>) { hasSources = list.isNotEmpty(); queue.put(Cmd.Sources(list)) }
    fun seek(posUs: Long) { readyFlag = false; queue.put(Cmd.Seek(posUs)) }
    fun play() { wantPlay = true; queue.put(Cmd.Play) }
    fun pause() { wantPlay = false; queue.put(Cmd.Pause) }
    fun release() { queue.put(Cmd.Release) }

    /** True when every source that sounds in the next 100 ms has data buffered (start gating). */
    fun isReady(): Boolean = readyFlag

    // mixer thread

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var sources = emptyList<PreviewAudioSource>()
        val feeders = HashMap<String, SourceFeeder>()
        var track: AudioTrack? = null
        var playing = false
        var nextFrame = 0L
        var restartFrame = 0L
        var trackBaseline = 0L
        var maintainCounter = 0
        val out = FloatArray(BLOCK * 2)
        val scratch = Array(MAX_ACTIVE) { FloatArray(BLOCK * 2) }
        val ts = AudioTimestamp()
        val tracker = AudioPositionTracker(AudioSampleRate.HZ)

        fun posUs() = AudioTime.framesToUs(nextFrame, AudioSampleRate.HZ)

        fun maintainFeeders() {
            val pos = posUs()
            val wanted = sources.filter { it.spec.startUs < pos + LOOKAHEAD_US && it.spec.endUs > pos - 500_000L }
                .sortedBy { it.spec.startUs }
            val keep = wanted.take(MAX_FEEDERS)
            cappedCount = wanted.size - keep.size
            val keepKeys = keep.map { it.key }.toSet()
            // Retired feeders stop OFF the mixer thread: SourceFeeder.stop() joins up to
            // STOP_JOIN_TIMEOUT_MS, and 8 retirements ran back-to-back could stall the mix
            // loop ~2 s (audible gap). Detach first, stop asynchronously.
            feeders.keys.filter { it !in keepKeys }.forEach {
                feeders.remove(it)?.let { old -> retiredStoppers.execute { old.stop() } }
            }
            keep.forEach { s ->
                val existing = feeders[s.key]
                if (existing == null) {
                    feeders[s.key] = SourceFeeder(context, s, onProblem).also { it.seek(pos) }
                } else {
                    // A parameter edit keeps the decoder (its key ignores effects): swap the chain.
                    existing.updateDsp(s.spec.dspEffects)
                }
            }
        }

        fun ensureTrack(): AudioTrack {
            track?.let { return it }
            val minBuf = AudioTrack.getMinBufferSize(AudioSampleRate.HZ, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
            val bytes = maxOf(minBuf * 2, BLOCK * 8 * 8)
            return AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(AudioSampleRate.HZ).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(bytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build().also { track = it }
        }

        fun mixBlock(frame: Long) {
            val startUs = AudioTime.framesToUs(frame, AudioSampleRate.HZ)
            val endUs = AudioTime.framesToUs(frame + BLOCK, AudioSampleRate.HZ)
            val active = sources.filter { it.spec.startUs < endUs && it.spec.endUs > startUs }.take(MAX_ACTIVE)
            val mixes = ArrayList<AudioBlockMixer.Active>(active.size)
            active.forEachIndexed { i, src ->
                val f = feeders[src.key]
                if (f != null) {
                    f.ring.read(frame, BLOCK, scratch[i]); mixes += AudioBlockMixer.Active(src.spec, scratch[i])
                    // Free what was consumed, keeping 200 ms behind so a pause can step back without a hole.
                    f.ring.discardBefore(frame - KEEP_BEHIND_FRAMES)
                }
            }
            AudioBlockMixer.mix(out, BLOCK, startUs, AudioSampleRate.HZ, mixes, limiter = limiter)
        }

        fun updateReady() {
            val pos = nextFrame
            readyFlag = sources.all { s ->
                val f = feeders[s.key] ?: return@all s.spec.startUs >= posUs() + 100_000L || s.spec.endUs <= posUs()
                val startF = AudioTime.usToFrames(s.spec.startUs, AudioSampleRate.HZ)
                val needUntil = maxOf(pos, startF) + READY_FRAMES
                s.spec.endUs <= posUs() || s.spec.startUs > posUs() + 100_000L || (!f.seekPending && (f.ring.headFrame() >= needUntil || f.finished))
            }
        }

        try {
            while (true) {
                val cmd = if (playing) queue.poll() else queue.poll(40, TimeUnit.MILLISECONDS)
                when (cmd) {
                    is Cmd.Sources -> {
                        sources = cmd.list
                        // Keep feeders whose source did not change (their ring is still valid); drop the rest.
                        val newKeys = cmd.list.map { it.key }.toSet()
                        val gone = feeders.keys.filter { it !in newKeys }
                        gone.forEach { key -> feeders.remove(key)?.let { old -> retiredStoppers.execute { old.stop() } } }
                        maintainFeeders()
                    }
                    is Cmd.Seek -> {
                        if (playing) { track?.pause(); track?.flush(); playing = false }
                        nextFrame = AudioTime.usToFrames(cmd.posUs, AudioSampleRate.HZ)
                        // Set the request, then nudge: a feeder parked in awaitWritable/
                        // awaitConsumption (PAUSED + full ring) must re-evaluate its
                        // seekPending abort predicate NOW, not after its 16–50 ms timeout.
                        feeders.values.forEach {
                            it.seek(cmd.posUs)
                            it.signalSeekArrived()
                        }
                        maintainFeeders()
                    }
                    is Cmd.Play -> if (wantPlay && !playing && sources.isNotEmpty()) {
                        val t = ensureTrack()
                        t.pause(); t.flush()
                        trackBaseline = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                        restartFrame = nextFrame
                        for (i in 0 until PREFILL_BLOCKS) { mixBlock(nextFrame); t.write(out, 0, BLOCK * 2, AudioTrack.WRITE_BLOCKING); nextFrame += BLOCK }
                        if (wantPlay) {
                            tracker.reset(restartFrame, trackBaseline, System.nanoTime())
                            pauseTracker.reset(restartFrame, trackBaseline, System.nanoTime())
                            restartFrameAtPause = restartFrame
                            t.play()
                            // First prefilled sample becomes audible after ~prefill + a little output latency.
                            clock.playAt(System.nanoTime() + 25_000_000L)
                            playing = true
                        } else {
                            nextFrame = restartFrame      // cancelled while prefilling: stay silent, clock untouched
                        }
                    }
                    is Cmd.Pause -> if (playing) {
                        track?.pause(); playing = false
                        // Publish the pause-time clock state BEFORE the validation read.
                        nextFrameAtPause = nextFrame
                        nextFrame = restartFrame + playedSinceRestart(track, trackBaseline, ts)
                    }
                    is Cmd.Release -> return
                    null -> Unit
                }
                if (!playing) {
                    if (cmd is Cmd.Seek || cmd is Cmd.Sources) updateReady()
                    else if (!readyFlag) updateReady()
                    continue
                }
                val t = track ?: continue
                Trace.beginSection("cf.audio.mix"); mixBlock(nextFrame); Trace.endSection()
                t.write(out, 0, BLOCK * 2, AudioTrack.WRITE_BLOCKING)
                nextFrame += BLOCK
                // Validated clock feedback (stale/duplicate/garbage timestamps rejected; playhead fallback smoothed).
                val now = System.nanoTime()
                val written = nextFrame - restartFrame
                val sample = (if (t.getTimestamp(ts)) tracker.onTimestamp(ts.framePosition, ts.nanoTime, now, written) else null)
                    ?: if (tracker.needsFallback(now)) {
                        tracker.onHeadPosition(t.playbackHeadPosition.toLong() and 0xFFFFFFFFL, now, written)
                    } else null
                if (sample != null) clock.onAudioSample(sample.audibleTimelineUs, sample.atNanos)
                if (++maintainCounter % 25 == 0) { maintainFeeders(); underrunFrames = feeders.values.sumOf { it.ring.underrunFrames } }
            }
        } catch (t: Throwable) {
            onProblem("audio engine stopped: ${t.message}")
            // The mixer thread is gone: no source will ever signal readiness again. Report
            // "no sources, ready" so the next Play starts the master clock at once (video keeps
            // playing without audio) instead of waiting the start timeout plus the free-run
            // grace period — ~900 ms of frozen picture on every start.
            hasSources = false
            readyFlag = true
        } finally {
            feeders.values.forEach { it.stop() }
            retiredStoppers.shutdown()
            try {
                retiredStoppers.awaitTermination(STOP_JOIN_TIMEOUT_MS * 4, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            runCatching { track?.stop() }
            runCatching { track?.release() }
        }
    }

    /**
     * Frames audibly played since this restart. The raw AudioTimestamp goes through the
     * SAME [AudioPositionTracker] validation the playing loop uses (stale/duplicate/
     * ahead-of-written readings rejected) — a garbage timestamp on pause used to teleport
     * the resume position. The validated head-position path is the fallback.
     */
    private fun playedSinceRestart(t: AudioTrack?, baseline: Long, ts: AudioTimestamp): Long {
        t ?: return 0L
        val now = System.nanoTime()
        val written = nextFrameAtPause - restartFrameAtPause
        if (t.getTimestamp(ts)) {
            val sample = pauseTracker.onTimestamp(ts.framePosition, ts.nanoTime, now, written)
            if (sample != null) {
                val played = AudioTime.usToFrames(sample.audibleTimelineUs, AudioSampleRate.HZ) - restartFrameAtPause
                return played.coerceAtLeast(0L)
            }
        }
        // M12: clamp the pause fallback to what was actually written (a garbage head position
        // must not teleport the resume point past the queued audio).
        return ((t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) - baseline)
            .coerceIn(0L, written.coerceAtLeast(0L))
    }

    // feeder

    /** Decodes one source into a timeline-aligned ring (own thread, sync MediaCodec). */
    private class SourceFeeder(
        private val context: Context,
        val src: PreviewAudioSource,
        private val onProblem: (String) -> Unit,
    ) {
        val ring = AlignedPcmRing(RING_FRAMES)
        @Volatile var finished = false
            private set
        @Volatile private var stopFlag = false
        @Volatile private var seekReq = Long.MIN_VALUE

        // The clip's audio effect chain (the SAME one the export renders). Volatile: the mixer
        // thread swaps it on an edit, the feeder thread reads it once per decoded block.
        @Volatile private var dspChain: AudioDspChain = AudioDspChain.forEffects(src.spec.dspEffects)
        private var dspEffects: List<EffectInstance> = src.spec.dspEffects
        private val thread = Thread({ run() }, "cf-afeed-${src.spec.id.take(24)}").also { it.isDaemon = true; it.start() }

        fun seek(posUs: Long) { seekReq = posUs }
        val seekPending: Boolean get() = seekReq != Long.MIN_VALUE

        /** Replaces the effect chain when the clip's audio effects changed (state starts fresh). */
        fun updateDsp(effects: List<EffectInstance>) {
            if (effects == dspEffects) return
            dspEffects = effects
            dspChain = AudioDspChain.forEffects(effects).also { it.reset() }
        }

        /**
         * Wakes the feeder's ring waits from OUTSIDE (the engine calls this on seek): the
         * parked awaitWritable/awaitConsumption abort predicates now include seekPending,
         * but a thread ALREADY parked must be nudged once to re-evaluate them.
         */
        fun signalSeekArrived() {
            ring.signalProducers()
        }
        fun stop() {
            stopFlag = true
            // P2.10: bounded cleanup — interrupt the (sleeping) feeder thread and give it a
            // short window to leave the codec/extractor block; a stuck native drain must not
            // block the caller beyond this join (the thread is daemon either way).
            thread.interrupt()
            try {
                thread.join(STOP_JOIN_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        private fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND + Process.THREAD_PRIORITY_MORE_FAVORABLE * 2)
            val spec = src.spec
            var ex: MediaExtractor? = null
            var codec: MediaCodec? = null
            try {
                ex = MediaExtractor().apply { setDataSource(context, Uri.parse(src.uri), null) }
                val track = (0 until ex.trackCount).firstOrNull {
                    ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: run { finished = true; return }
                ex.selectTrack(track)
                val fmt = ex.getTrackFormat(track)
                // P2.10: srcRate is MUTABLE — INFO_OUTPUT_FORMAT_CHANGED may announce a REAL
                // rate change; the resampler's ratio must follow it (a stale ratio pitched the
                // audio when the decoder's actual rate differed from the track format's).
                // The guarded reads degrade gracefully: a missing key keeps the documented
                // fallback instead of killing the source through the outer catch.
                var srcRate = app.clipforge.media.export.AudioPcmDecodeHelpers.sampleRateOr(fmt, DEFAULT_SAMPLE_RATE)
                codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!).also { it.configure(fmt, null, null, 0); it.start() }
                val ratio = srcRate * spec.speed / AudioSampleRate.HZ
                val resampler = LinearResampler(ratio)
                // M12: box anti-alias pre-filter (same window as AudioMixdown) when the resampler
                // DOWNSAMPLES (speed > 1x / high-rate source) — the preview used to alias.
                var aaWindow = app.clipforge.media.export.AudioMixdown.antiAliasWindow(ratio)
                var aaRingL = FloatArray(aaWindow)
                var aaRingR = FloatArray(aaWindow)
                var aaIdx = 0
                var aaCount = 0
                var aaSumL = 0f
                var aaSumR = 0f
                fun resetAntiAlias() {
                    aaRingL.fill(0f); aaRingR.fill(0f)
                    aaIdx = 0; aaCount = 0; aaSumL = 0f; aaSumR = 0f
                }
                val info = MediaCodec.BufferInfo()
                var srcChannels = app.clipforge.media.export.AudioPcmDecodeHelpers.channelCountOr(fmt, 1)
                var pcmFloat = false
                var positioned = false
                var inputEos = false
                var alignSourceUs = 0L
                var needAlign = false
                val endFrame = AudioTime.usToFrames(spec.endUs, AudioSampleRate.HZ)
                var stereo = FloatArray(8192 * 2)
                var outTmp = FloatArray(resampler.maxOutFrames(8192) * 2 + 16)

                while (!stopFlag) {
                    val req = seekReq
                    if (req != Long.MIN_VALUE) {
                        val startPos = maxOf(req, spec.startUs)
                        if (startPos >= spec.endUs) {
                            ring.reset(AudioTime.usToFrames(startPos, AudioSampleRate.HZ)); positioned = false; finished = true
                            if (seekReq == req) seekReq = Long.MIN_VALUE
                            continue
                        }
                        finished = false
                        alignSourceUs = spec.sourceUsAt(startPos)
                        ex.seekTo(alignSourceUs.coerceAtLeast(0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        codec.flush()
                        resampler.reset()
                        resetAntiAlias()
                        dspChain.reset()
                        ring.reset(AudioTime.usToFrames(startPos, AudioSampleRate.HZ))
                        needAlign = true; inputEos = false; positioned = true
                        if (seekReq == req) seekReq = Long.MIN_VALUE   // a NEWER request stays pending
                    }
                    // Phase 2.2: condition waits instead of Thread.sleep polls — the mixer's
                    // discardBefore signals the ring, so these wake exactly when progress happened
                    // (or on the bounded timeout while paused). The abort predicates include
                    // seekPending: a seek landing while this feeder is parked (PAUSED with a
                    // FULL ring — the mixer never discards while paused) must wake IMMEDIATELY,
                    // not after the timeout (the old livelock: paused + full ring + seek).
                    if (!positioned || ring.headFrame() >= endFrame) {
                        if (positioned) finished = true
                        ring.awaitConsumption(16L) { stopFlag || seekPending }
                        continue
                    }
                    if (ring.writableFrames() < RING_FRAMES / 4) {
                        ring.awaitWritable(RING_FRAMES / 4, 50L) { stopFlag || seekPending }
                        continue
                    }

                    // feed
                    if (!inputEos) {
                        val i = codec.dequeueInputBuffer(0)
                        if (i >= 0) {
                            val b = codec.getInputBuffer(i)!!
                            val n = ex.readSampleData(b, 0)
                            if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEos = true }
                            else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                        }
                    }
                    // drain
                    val o = codec.dequeueOutputBuffer(info, 4_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val of = codec.outputFormat
                        // P2.10: guard containsKey — some decoders omit keys on the output
                        // format; a missing key keeps the last known value (never a crash).
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            val newRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            if (newRate > 0 && newRate != srcRate) {
                                srcRate = newRate
                                val newRatio = newRate * spec.speed / AudioSampleRate.HZ
                                resampler.ratio = newRatio
                                aaWindow = app.clipforge.media.export.AudioMixdown.antiAliasWindow(newRatio)
                                aaRingL = FloatArray(aaWindow)
                                aaRingR = FloatArray(aaWindow)
                                resetAntiAlias()
                            }
                        }
                        pcmFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    } else if (o >= 0) {
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val buf = codec.getOutputBuffer(o)!!
                        buf.order(ByteOrder.nativeOrder())
                        buf.limit(info.offset + info.size)
                        buf.position(info.offset)
                        val bytesPer = if (pcmFloat) 4 else 2
                        var frames = info.size / (bytesPer * srcChannels)
                        if (frames > 0) {
                            if (stereo.size < frames * 2) stereo = FloatArray(frames * 2)
                            val fb = if (pcmFloat) buf.asFloatBuffer() else null
                            val sb = if (!pcmFloat) buf.asShortBuffer() else null
                            for (f in 0 until frames) {
                                val lRaw = if (fb != null) fb.get(f * srcChannels) else sb!!.get(f * srcChannels) / 32768f
                                val rRaw = if (srcChannels < 2) lRaw else if (fb != null) fb.get(f * srcChannels + 1) else sb!!.get(f * srcChannels + 1) / 32768f
                                val l: Float
                                val r: Float
                                if (aaWindow <= 1) {
                                    l = lRaw; r = rRaw
                                } else {
                                    // Box moving average over one output-sample step (bit-exact bypass at 1).
                                    if (aaCount == aaWindow) {
                                        aaSumL -= aaRingL[aaIdx]; aaSumR -= aaRingR[aaIdx]
                                    } else {
                                        aaCount++
                                    }
                                    aaRingL[aaIdx] = lRaw; aaRingR[aaIdx] = rRaw
                                    aaSumL += lRaw; aaSumR += rRaw
                                    aaIdx = (aaIdx + 1) % aaWindow
                                    l = aaSumL / aaCount
                                    r = aaSumR / aaCount
                                }
                                stereo[f * 2] = l; stereo[f * 2 + 1] = r
                            }
                            var offset = 0
                            if (needAlign) {
                                // The seek lands on the sync sample BEFORE the wanted time, possibly several buffers
                                // earlier: drop whole buffers that end before it, then the head of the first one that spans it.
                                val skip = (((alignSourceUs - info.presentationTimeUs).coerceAtLeast(0L)) * srcRate / 1_000_000L).toInt()
                                if (skip >= frames) offset = frames        // entirely before: dropped below (usable = 0), keep aligning
                                else { offset = skip; needAlign = false }
                            }
                            val usable = frames - offset
                            if (usable > 0) {
                                val need = resampler.maxOutFrames(usable) * 2 + 16
                                if (outTmp.size < need) outTmp = FloatArray(need)
                                val src2 = if (offset == 0) stereo else stereo.copyOfRange(offset * 2, frames * 2)
                                val produced = resampler.process(src2, usable, outTmp)
                                // Audio effects run on the 48 kHz output stream BEFORE the ring:
                                // the mixer applies the clip gain afterwards — the same
                                // effects-then-gain order as the export mixdown.
                                val dsp = dspChain
                                if (!dsp.isEmpty) {
                                    var i = 0
                                    val end = produced * 2
                                    while (i < end) {
                                        val (el, er) = dsp.process(outTmp[i], outTmp[i + 1])
                                        outTmp[i] = el
                                        outTmp[i + 1] = er
                                        i += 2
                                    }
                                }
                                val room = (endFrame - ring.headFrame()).coerceAtLeast(0L).toInt()
                                var written = 0
                                val toWrite = minOf(produced, room)
                                // seekPending in the loop guard: a seek arriving while the
                                // ring is FULL breaks the write loop at once — the seek's
                                // ring.reset() would otherwise discard this data anyway, and
                                // blocking here with the mixer paused was a LIVELOCK.
                                while (written < toWrite && !stopFlag && !seekPending) {
                                    val w = ring.write(outTmp, written, toWrite - written)
                                    written += w
                                    if (w == 0) ring.awaitWritable(1, 10L) { stopFlag || seekPending }
                                }
                            }
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (eos) { positioned = false; finished = true }
                    }
                }
            } catch (t: Throwable) {
                if (!stopFlag) onProblem("audio source ${src.uri} failed: ${t.message}")
                finished = true
            } finally {
                // A feeder that died before consuming its seek request kept seekReq set, so
                // seekPending stayed true and isReady() stayed false for as long as that source
                // was in the lookahead window — every Play and every post-seek resume then waited
                // the full start timeout (500 ms) for a feeder that would never become ready.
                seekReq = Long.MIN_VALUE
                runCatching { codec?.stop() }; runCatching { codec?.release() }; runCatching { ex?.release() }
            }
        }
    }

    private companion object {
        // The audio rate is the ONE shared constant: app.clipforge.core.model.media.AudioSampleRate.HZ
        // — 48 kHz.
        const val BLOCK = 480                      // 10 ms
        const val PREFILL_BLOCKS = 4
        const val KEEP_BEHIND_FRAMES = 9_600L      // 200 ms
        const val READY_FRAMES = 4_800             // 100 ms
        const val RING_FRAMES = 96_000             // 2 s
        const val LOOKAHEAD_US = 3_000_000L
        const val MAX_FEEDERS = 8
        const val MAX_ACTIVE = 16

        /** P2.10: bounded wait for a stopping feeder thread to leave its decode block. */
        const val STOP_JOIN_TIMEOUT_MS = 250L

        /** Fallback sample rate when the track format omits KEY_SAMPLE_RATE (48 kHz — the app rate). */
        const val DEFAULT_SAMPLE_RATE = 48_000
    }
}
