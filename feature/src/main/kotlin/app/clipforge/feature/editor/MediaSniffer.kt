package app.clipforge.feature.editor

/**
 * Identifies a download from its first bytes, independently of the Content-Type header and of the
 * file extension: a server can label an error page `video/mp4`, and the bytes still say "text".
 */
internal object MediaSniffer {
    const val HEAD_BYTES = 16

    class Look(val mime: String?, val isText: Boolean)

    /**
     * What the first [length] bytes of [head] say; [mime] is null for a format without a known
     * signature.
     */
    fun look(head: ByteArray, length: Int = head.size): Look {
        if (length == 0) return Look(null, false)
        // A known signature wins over the text heuristic: a short JPEG head is all high bytes
        // and would otherwise read as text.
        val media = mediaMime(head, length)
        if (media != null) return Look(media, false)
        if (isText(head, length)) return Look(null, true)
        return Look(null, false)
    }

    private fun mediaMime(b: ByteArray, n: Int): String? =
        audioMime(b, n) ?: pictureMime(b, n) ?: containerMime(b, n)

    private fun audioMime(b: ByteArray, n: Int): String? =
        when {
            b.at(0, "ID3", n) -> "audio/mpeg"
            b.at(0, "OggS", n) -> "audio/ogg"
            b.at(0, "fLaC", n) -> "audio/flac"
            // MPEG audio sync word: the layer bits are 0 for AAC (ADTS) and nonzero for MP3.
            b.u8(0, n) == 0xFF && (b.u8(1, n) and 0xE0) == 0xE0 ->
                if ((b.u8(1, n) and 0x06) == 0) "audio/aac" else "audio/mpeg"
            else -> null
        }

    private fun pictureMime(b: ByteArray, n: Int): String? =
        when {
            b.at(0, "\u0089PNG", n) -> "image/png"
            b.u8(0, n) == 0xFF && b.u8(1, n) == 0xD8 && b.u8(2, n) == 0xFF -> "image/jpeg"
            b.at(0, "GIF8", n) -> "image/gif"
            b.at(0, "BM", n) -> "image/bmp"
            else -> null
        }

    /** RIFF, ISO base media and EBML containers: the bytes after the signature tell the kind. */
    private fun containerMime(b: ByteArray, n: Int): String? =
        when {
            b.at(0, "RIFF", n) && b.at(8, "WEBP", n) -> "image/webp"
            b.at(0, "RIFF", n) && b.at(8, "WAVE", n) -> "audio/wav"
            b.at(0, "RIFF", n) && b.at(8, "AVI ", n) -> "video/x-msvideo"
            b.at(4, "ftyp", n) -> isoBaseMime(b, n)
            b.u8(0, n) == 0x1A && b.u8(1, n) == 0x45 && b.u8(2, n) == 0xDF && b.u8(3, n) == 0xA3 ->
                "video/x-matroska"
            else -> null
        }

    /**
     * ISO base media (MP4, M4A, 3GP, QuickTime): the major brand tells an audio-only file from a
     * video one.
     */
    private fun isoBaseMime(b: ByteArray, n: Int): String =
        when {
            b.at(8, "M4A", n) || b.at(8, "M4B", n) || b.at(8, "M4P", n) -> "audio/mp4"
            b.at(8, "3gp", n) -> "video/3gpp"
            b.at(8, "qt", n) -> "video/quicktime"
            else -> "video/mp4"
        }

    /**
     * True for a text body: after any byte-order mark and whitespace it opens with markup (`<`,
     * `{`, `[`, `#`), or its first bytes are all tab, newline, printable ASCII or non-ASCII UTF-8.
     * Every supported media signature contains a byte below 0x09 or a NUL, so it never reads as
     * text.
     */
    private fun isText(b: ByteArray, n: Int): Boolean {
        var start = if (hasUtf8Bom(b, n)) 3 else 0
        while (start < n && b.u8(start, n) in WHITESPACE) start++
        if (start < n && b.u8(start, n).toChar() in OPENERS) return true
        for (i in start until n) {
            val v = b.u8(i, n)
            if (v !in WHITESPACE && v !in 0x20..0x7E && v < 0x80) return false
        }
        return n - start >= MIN_TEXT_BYTES
    }

    private fun hasUtf8Bom(b: ByteArray, n: Int): Boolean =
        n >= 3 && b.u8(0, n) == 0xEF && b.u8(1, n) == 0xBB && b.u8(2, n) == 0xBF

    /** Byte [index] of the first [n] bytes, or -1 past the end. */
    private fun ByteArray.u8(index: Int, n: Int): Int =
        if (index < n) this[index].toInt() and 0xFF else -1

    /** True when [text] in Latin-1 starts at [offset] inside the first [n] bytes. */
    private fun ByteArray.at(offset: Int, text: String, n: Int): Boolean {
        if (offset + text.length > n) return false
        for (i in text.indices) {
            if (u8(offset + i, n) != text[i].code) return false
        }
        return true
    }

    private val WHITESPACE = intArrayOf(0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x20)
    private val OPENERS = "<{[#".toCharArray().toSet()
    private const val MIN_TEXT_BYTES = 4
}
