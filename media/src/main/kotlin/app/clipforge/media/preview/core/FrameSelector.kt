package app.clipforge.media.preview.core

/**
 * FrameSelector — given the decoded-but-not-yet-shown frames held by one decoder and the
 * wanted source time, picks the frame to show and which older ones to drop.
 */
object FrameSelector {
    sealed interface Result {
        /** Show pending[index]; the frames before it must be released UNRENDERED. */
        data class Show(val index: Int, val dropBefore: Int, val lagUs: Long) : Result
        /** The frame on screen is already the right one. */
        data object Hold : Result
        /** Nothing decoded is early enough yet: keep the current picture and wait. */
        data object Wait : Result
    }

    fun select(
        pending: List<Long>,
        targetUs: Long,
        frameDurUs: Long,
        renderedPtsUs: Long,
    ): Result {
        val half = (frameDurUs / 2).coerceAtLeast(1L)
        var best = -1
        for (i in pending.indices) {
            if (pending[i] <= targetUs + half) best = i else break
        }
        if (best < 0) {
            // All pending frames are in the future. If what is on screen is already
            // the right one, hold; otherwise wait for the decoder.
            return if (renderedPtsUs >= 0 && renderedPtsUs <= targetUs + half && targetUs - renderedPtsUs < frameDurUs + half) {
                Result.Hold
            } else Result.Wait
        }
        val pts = pending[best]
        // The on-screen frame is at least as good as the best pending one → hold, drop the rest older.
        if (renderedPtsUs >= pts) return Result.Hold
        return Result.Show(index = best, dropBefore = best, lagUs = (targetUs - pts).coerceAtLeast(0L))
    }
}
