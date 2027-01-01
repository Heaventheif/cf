package app.clipforge.media.export

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File

/** What [InterleavedMuxWriter] needs from a container writer. */
internal interface MuxSink<F> {
    fun addTrack(format: F): Int
    fun start()
    fun writeSampleData(trackIndex: Int, byteBuf: java.nio.ByteBuffer, bufferInfo: MediaCodec.BufferInfo)
}

/** The Android muxer behind a [MuxSink]. */
internal class AndroidMuxSink(file: File) : MuxSink<MediaFormat> {
    private val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    override fun addTrack(format: MediaFormat): Int = muxer.addTrack(format)
    override fun start() = muxer.start()
    override fun writeSampleData(trackIndex: Int, byteBuf: java.nio.ByteBuffer, bufferInfo: MediaCodec.BufferInfo) =
        muxer.writeSampleData(trackIndex, byteBuf, bufferInfo)

    fun stop() = muxer.stop()
    fun release() = muxer.release()
}

/**
 * One muxer and the file it writes. [finish] stops and releases while keeping the file;
 * [abandon] releases and deletes it, so a partial file never survives a failed or cancelled
 * export. Every method logs the muxer's own reason before rethrowing.
 */
internal class MuxerSession(
    val file: File,
    private val sink: AndroidMuxSink = AndroidMuxSink(file),
) : MuxSink<MediaFormat> {

    var started: Boolean = false
        private set

    override fun addTrack(format: MediaFormat): Int = try {
        sink.addTrack(format)
    } catch (e: Exception) {
        Log.e(TAG, "muxer.addTrack failed: ${e.message} (format: $format)", e)
        throw e
    }

    override fun start() {
        try {
            sink.start()
            started = true
        } catch (e: Exception) {
            Log.e(TAG, "muxer.start failed: ${e.message}", e)
            throw e
        }
    }

    override fun writeSampleData(
        trackIndex: Int,
        byteBuf: java.nio.ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo,
    ) = sink.writeSampleData(trackIndex, byteBuf, bufferInfo)

    /** Stop (when started) and release. False when the muxer could not be stopped cleanly. */
    fun finish(): Boolean {
        val stopped = !started || runCatching { sink.stop() }
            .onFailure { Log.e(TAG, "muxer.stop failed: ${it.message}", it) }
            .isSuccess
        started = false
        runCatching { sink.release() }
        return stopped
    }

    /** Releases without stopping and deletes the partial file (failed or cancelled export). */
    fun abandon() {
        started = false
        runCatching { sink.release() }
        file.delete()
    }
}

internal const val TAG = "ClipForgeExport"

/**
 * The temp files of one export. [cleanup] deletes every registered file except [keep] and
 * returns the names it could not delete.
 */
internal class TempFileScope(private val files: MutableList<File> = mutableListOf()) {
    fun register(file: File): File {
        files += file
        return file
    }

    val registered: List<File> get() = files.toList()

    fun cleanup(keep: Set<File> = emptySet()): List<String> =
        files.filter { it !in keep && it.exists() && !it.delete() }.map { it.name }
}
