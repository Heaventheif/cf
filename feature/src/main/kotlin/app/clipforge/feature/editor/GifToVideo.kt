@file:Suppress("DEPRECATION") // android.graphics.Movie: the simplest timed GIF decoder.

package app.clipforge.feature.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

private const val FPS = 20
private const val MIN_DURATION_MS = 3_000
private const val MAX_DURATION_MS = 30_000
private const val TIMEOUT_US = 10_000L

/**
 * Encodes an animated GIF as an H.264 MP4. Short GIFs loop up to 3 s; transparency becomes
 * black. Returns false for a still or unreadable GIF. Blocking: call off the main thread.
 */
internal fun gifToMp4(gif: ByteArray, out: File): Boolean {
    val movie = Movie.decodeByteArray(gif, 0, gif.size) ?: return false
    val loopMs = movie.duration()
    if (loopMs <= 0 || movie.width() <= 0 || movie.height() <= 0) return false
    val totalMs = (loopMs * ((MIN_DURATION_MS + loopMs - 1) / loopMs).coerceAtLeast(1))
        .coerceAtMost(MAX_DURATION_MS)

    // Encoders dislike tiny or odd sizes: long side 320..640, both sides multiples of 16.
    val longSide = maxOf(movie.width(), movie.height())
    val scale = longSide.coerceIn(320, 640).toFloat() / longSide
    fun align(v: Int) = ((v * scale / 16f).toInt() * 16).coerceAtLeast(128)
    val width = align(movie.width())
    val height = align(movie.height())

    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_BIT_RATE, width * height * 6)
        setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    }
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.scale(width.toFloat() / movie.width(), height.toFloat() / movie.height())
    val pixels = IntArray(width * height)
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    try {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        return encodeFrames(codec, muxer, canvas, movie, bitmap, pixels, totalMs * FPS / 1000, loopMs, width, height)
    } finally {
        runCatching { codec.stop() }
        codec.release()
        runCatching { muxer.release() }
        bitmap.recycle()
    }
}

/**
 * Feeds every GIF frame to the encoder and drains the muxer until end of stream. False when a
 * codec buffer could not be obtained.
 */
private fun encodeFrames(
    codec: MediaCodec,
    muxer: MediaMuxer,
    canvas: Canvas,
    movie: Movie,
    bitmap: Bitmap,
    pixels: IntArray,
    frames: Int,
    loopMs: Int,
    width: Int,
    height: Int,
): Boolean {
    val info = MediaCodec.BufferInfo()
    val mux = MuxState()
    var frame = 0
    while (!mux.done) {
        if (frame <= frames) {
            frame = feedGifFrame(codec, canvas, movie, bitmap, pixels, frame, frames, loopMs, width, height)
            if (frame < 0) return false
        }
        if (!drainEncoder(codec, muxer, info, mux)) return false
    }
    muxer.stop()
    return true
}

/** Track index and progress of the muxer session an encoder loop is draining into. */
private class MuxState {
    var track = 0
    var muxing = false
    var done = false
}

/**
 * Drains one encoder output buffer into the muxer. False when a buffer could not be read; sets
 * [state].done once the end-of-stream buffer went through.
 */
private fun drainEncoder(
    codec: MediaCodec,
    muxer: MediaMuxer,
    info: MediaCodec.BufferInfo,
    state: MuxState,
): Boolean {
    val output = codec.dequeueOutputBuffer(info, TIMEOUT_US)
    if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
        state.track = muxer.addTrack(codec.outputFormat)
        muxer.start()
        state.muxing = true
    } else if (output >= 0) {
        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
        if (state.muxing && !config && info.size > 0) {
            val buffer = codec.getOutputBuffer(output) ?: return false
            muxer.writeSampleData(state.track, buffer, info)
        }
        state.done = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        codec.releaseOutputBuffer(output, false)
    }
    return true
}

/**
 * Queues GIF frame number [frame] (or the end-of-stream buffer when it is [frames]) into the
 * encoder. Returns the next frame number, or -1 when the encoder offers no input image.
 */
private fun feedGifFrame(
    codec: MediaCodec,
    canvas: Canvas,
    movie: Movie,
    bitmap: Bitmap,
    pixels: IntArray,
    frame: Int,
    frames: Int,
    loopMs: Int,
    width: Int,
    height: Int,
): Int {
    val index = codec.dequeueInputBuffer(TIMEOUT_US)
    if (index < 0) return frame
    val timeUs = frame * 1_000_000L / FPS
    if (frame == frames) {
        codec.queueInputBuffer(index, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
    } else {
        canvas.drawColor(Color.BLACK)
        movie.setTime((timeUs / 1000 % loopMs).toInt())
        movie.draw(canvas, 0f, 0f)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val image = codec.getInputImage(index) ?: return -1
        fillYuv(image, pixels, width, height)
        codec.queueInputBuffer(index, 0, width * height * 3 / 2, timeUs, 0)
    }
    return frame + 1
}

/** BT.601 limited-range RGB to YUV 4:2:0, honouring the encoder's plane strides. */
private fun fillYuv(image: android.media.Image, pixels: IntArray, width: Int, height: Int) {
    val (y, u, v) = image.planes
    for (row in 0 until height) {
        for (col in 0 until width) {
            val p = pixels[row * width + col]
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            y.buffer.put(row * y.rowStride + col * y.pixelStride, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte())
            if (row % 2 == 0 && col % 2 == 0) {
                val at = row / 2 * u.rowStride + col / 2 * u.pixelStride
                u.buffer.put(at, (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte())
                val atV = row / 2 * v.rowStride + col / 2 * v.pixelStride
                v.buffer.put(atV, (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte())
            }
        }
    }
}
