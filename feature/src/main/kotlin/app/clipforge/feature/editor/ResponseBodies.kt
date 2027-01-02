package app.clipforge.feature.editor

import java.io.ByteArrayOutputStream
import java.io.InputStream
import org.json.JSONException
import org.json.JSONObject

/**
 * Bounded reading of the resolver's text bodies: its JSON answers and the reasons in its errors.
 */
internal object ResponseBodies {
    private const val MAX_SERVER_REASON_CHARS = 200

    /** Reads [input] as UTF-8 text, failing when it is longer than [maxBytes]. */
    fun readLimited(input: InputStream, maxBytes: Long): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), maxBytes + 1 - total).toInt())
            if (n < 0) break
            total += n
            if (total > maxBytes)
                DownloadFailures.badResponse("The download service sent an oversized answer.")
            out.write(buffer, 0, n)
        }
        return out.toString("UTF-8")
    }

    /** Reads at most [maxBytes] of [input] as UTF-8 text; a longer body is cut, never failed. */
    fun readCapped(input: InputStream, maxBytes: Long): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (total < maxBytes) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), maxBytes - total).toInt())
            if (n < 0) break
            total += n
            out.write(buffer, 0, n)
        }
        return out.toString("UTF-8")
    }

    /**
     * The server's own reason from `{"error":{"message":".."}}`, `{"error":".."}` or
     * `{"message":".."}`, as one printable line; null for any other body.
     */
    fun serverReason(body: String): String? {
        val text =
            try {
                val json = JSONObject(body)
                val error = json.opt("error")
                (error as? String)
                    ?: (error as? JSONObject)?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: json.optString("message").takeIf { it.isNotBlank() }
            } catch (_: JSONException) {
                null
            }
        return text?.let { singleLine(it) }?.takeIf { it.isNotBlank() }
    }

    private fun singleLine(text: String): String =
        text.replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim().take(MAX_SERVER_REASON_CHARS)
}
