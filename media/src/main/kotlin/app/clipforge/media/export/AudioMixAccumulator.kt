package app.clipforge.media.export

import app.clipforge.core.model.media.AudioSampleRate
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.tanh

/**
 * Float accumulator and 16-bit WAV writer of the audio mixdown. The accumulator is a
 * 32-bit float stereo file (8 bytes per frame) so overlapping loud clips sum without
 * clipping; [finalizeWav] applies the soft limiter once in a streaming pass.
 */
internal object AudioMixAccumulator {

    private const val HEADER_BYTES = 44L

    /** Accumulator layout: 2 channels x 4-byte float per frame. */
    const val ACC_BYTES_PER_FRAME = 8L

    /** Level below which the final stage leaves the signal untouched. */
    private const val SOFT_KNEE = 0.95f

    /** Truncates [acc] to zero and fills [totalFrames] stereo frames with silence. */
    fun prepare(acc: RandomAccessFile, totalFrames: Long) {
        acc.setLength(0L)
        val zeros = ByteArray(65_536)
        var remaining = totalFrames * ACC_BYTES_PER_FRAME
        while (remaining > 0) {
            val n = min(remaining, zeros.size.toLong()).toInt()
            acc.write(zeros, 0, n)
            remaining -= n
        }
    }

    /**
     * Final-stage limiter applied ONCE to the finished mix. Samples at or below [SOFT_KNEE] pass
     * bit-exact; above it the overshoot is squeezed smoothly (tanh) so |result| never exceeds 1.0.
     */
    fun softLimit(sample: Float): Float {
        val a = abs(sample)
        if (a <= SOFT_KNEE) return sample
        val over = (a - SOFT_KNEE) / (1f - SOFT_KNEE)
        val shaped = SOFT_KNEE + (1f - SOFT_KNEE) * tanh(over)
        return if (sample >= 0f) shaped else -shaped
    }

    /**
     * Scratch buffer reused by [accumulate] (DEBT-1) so the mix loop does not allocate a new
     * byte array for every decoded chunk. Per thread: two mixes on two threads (an audio-only
     * export while another job mixes) must never read and write the same buffer.
     */
    private val scratch = ThreadLocal.withInitial { ByteArray(0) }

    private fun scratchOf(need: Int): ByteArray {
        var bytes = scratch.get()
        if (bytes.size < need) {
            bytes = ByteArray(need)
            scratch.set(bytes)
        }
        return bytes
    }

    /**
     * Adds [count] stereo frames of [src] into the 32-bit float accumulator at [startFrame]. A
     * pure float sum: nothing is clamped, limited or rescaled here.
     */
    fun accumulate(acc: RandomAccessFile, startFrame: Long, src: FloatArray, count: Int) {
        val need = count * ACC_BYTES_PER_FRAME.toInt()
        val bytes = scratchOf(need)
        val pos = startFrame * ACC_BYTES_PER_FRAME
        acc.seek(pos)
        acc.readFully(bytes, 0, need)
        val bb = ByteBuffer.wrap(bytes, 0, need).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count * 2) {
            bb.putFloat(i * 4, bb.getFloat(i * 4) + src[i])
        }
        acc.seek(pos)
        acc.write(bytes, 0, need)
    }

    /**
     * Converts the float accumulator to the 16-bit WAV in ONE streaming pass, applying [softLimit]
     * to every sample (identity below the knee).
     */
    fun finalizeWav(acc: RandomAccessFile, output: File, totalFrames: Long) {
        // RIFF chunk sizes are 32-bit: a WAV past ~6.2 hours would wrap negative.
        require(totalFrames * 4 <= 0xFFFF_FFFFL - HEADER_BYTES) {
            "WAV output exceeds the 4 GB RIFF limit"
        }
        RandomAccessFile(output, "rw").use { wav ->
            wav.setLength(0L)
            writeHeader(wav, totalFrames * 4)
            wav.seek(HEADER_BYTES)
            val framesPerChunk = 16_384
            val inBytes = ByteArray(framesPerChunk * ACC_BYTES_PER_FRAME.toInt())
            val outBytes = ByteArray(framesPerChunk * 4)
            var frame = 0L
            while (frame < totalFrames) {
                val n = min(totalFrames - frame, framesPerChunk.toLong()).toInt()
                acc.seek(frame * ACC_BYTES_PER_FRAME)
                acc.readFully(inBytes, 0, n * ACC_BYTES_PER_FRAME.toInt())
                val src = ByteBuffer.wrap(inBytes, 0, n * ACC_BYTES_PER_FRAME.toInt())
                    .order(ByteOrder.LITTLE_ENDIAN)
                val dst = ByteBuffer.wrap(outBytes, 0, n * 4).order(ByteOrder.LITTLE_ENDIAN)
                repeat(n * 2) {
                    dst.putShort((softLimit(src.getFloat()) * 32767f).toInt().toShort())
                }
                wav.write(outBytes, 0, n * 4)
                frame += n
            }
        }
    }

    private fun writeHeader(raf: RandomAccessFile, dataBytes: Long) {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray())
        h.putInt((36 + dataBytes).toInt())
        h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray())
        h.putInt(16)
        h.putShort(1)                 // PCM
        h.putShort(2)                 // stereo
        h.putInt(AudioSampleRate.HZ)
        h.putInt(AudioSampleRate.HZ * 4)   // byte rate
        h.putShort(4)                 // block align
        h.putShort(16)                // bits
        h.put("data".toByteArray())
        h.putInt(dataBytes.toInt())
        raf.seek(0)
        raf.write(h.array())
    }
}
