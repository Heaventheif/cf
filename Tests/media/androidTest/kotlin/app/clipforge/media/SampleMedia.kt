package app.clipforge.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import app.clipforge.media.rendering.gl.GlRenderContext
import org.junit.Assert.assertTrue
import java.io.File

/**
 * Deterministic test media shared by the instrumented tests: an H.264 MP4 of colour-changing
 * frames generated on the device (no external fixtures, no network).
 */
object SampleMedia {
    /** Generates an H.264 MP4 of changing colour frames (deterministic). */
    fun generateVideo(context: Context, seconds: Int = 2, fps: Int = 30): File {
        val output = File(context.cacheDir, "cf_sample_${SystemClock.uptimeMillis()}.mp4")
        val width = 320
        val height = 180
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = encoder.createInputSurface()
        encoder.start()
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val offCtx = GlRenderContext.createOffscreen()
            ?: error("no EGL offscreen context on this device")
        val gl = GlRenderContext.createWindowOn(surface, offCtx)
            ?: error("no EGL window surface for the encoder input")
        try {
            var track = -1
            var muxerStarted = false
            val info = MediaCodec.BufferInfo()
            var frame = 0
            val total = seconds * fps
            while (frame < total) {
                // Draw a solid colour frame (hue advances per frame — moving bars).
                val t = frame % 30
                gl.makeCurrent()
                android.opengl.GLES30.glClearColor(
                    (frame % 3 == 0).let { if (it) 0.9f else 0.1f },
                    (t % 2).toFloat(), 0.3f, 1f,
                )
                android.opengl.GLES30.glClear(android.opengl.GLES30.GL_COLOR_BUFFER_BIT)
                android.opengl.EGLExt.eglPresentationTimeANDROID(
                    gl.display, gl.eglSurface, frame * 1_000_000L / fps * 1000L,
                )
                gl.swap()
                var drainAll = false
                while (!drainAll) {
                    val out = encoder.dequeueOutputBuffer(info, 10_000)
                    if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    } else if (out >= 0) {
                        val buf = encoder.getOutputBuffer(out)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && muxerStarted) {
                            muxer.writeSampleData(track, buf, info)
                        }
                        encoder.releaseOutputBuffer(out, false)
                    }
                    drainAll = out == MediaCodec.INFO_TRY_AGAIN_LATER
                }
                frame++
            }
            encoder.signalEndOfInputStream()
            while (true) {
                val out = encoder.dequeueOutputBuffer(info, 10_000)
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    muxerStarted = true
                } else if (out >= 0) {
                    val buf = encoder.getOutputBuffer(out)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && muxerStarted) {
                        muxer.writeSampleData(track, buf, info)
                    }
                    encoder.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (out == MediaCodec.INFO_TRY_AGAIN_LATER) break
            }
            if (muxerStarted) muxer.stop()
        } finally {
            runCatching { muxer.release() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { surface.release() }
            runCatching { gl.release() }
            runCatching { offCtx.release() }
        }
        assertTrue("generated sample must be non-empty", output.length() > 0)
        return output
    }
}
