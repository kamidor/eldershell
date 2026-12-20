package dev.eldershell.app.report.telegram

import dev.eldershell.app.report.Report

/**
 * A request body: its [parts] written one after the other, [size] bytes in all. The parts are not copied (a report
 * file stays the one array it was encoded into).
 */
internal class RequestBody(val parts: List<ByteArray>) {
    val size: Long = parts.sumOf { it.size.toLong() }

    /** The whole body in one array: for tests. */
    fun toByteArray(): ByteArray {
        val out = ByteArray(size.toInt())
        var at = 0
        for (part in parts) {
            part.copyInto(out, at)
            at += part.size
        }
        return out
    }
}

/** Request bodies for the Bot API, built by hand (no JSON or HTTP library). Pure. */
internal object MultipartBody {
    const val TRUNCATED = "\n… (truncated)"

    /** Room the multipart framing (headers, chat id, caption) gets in the upload limit next to the file. */
    const val FRAMING_RESERVE_BYTES = 8 * 1024

    /**
     * [text] if it has at most [maxChars] characters, else its start plus [TRUNCATED], [maxChars] in all. Never cuts
     * a surrogate pair in half.
     */
    fun truncate(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        var end = (maxChars - TRUNCATED.length).coerceAtLeast(0)
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end) + TRUNCATED
    }

    /** [s] as a JSON string literal (quotes included); control characters and non-ASCII-safe ones escaped. */
    fun jsonString(s: String): String = buildString(s.length + 2) {
        append('"')
        for (c in s) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c < ' ' || c == ' ' || c == ' ' -> append("\\u%04x".format(c.code))
                else -> append(c)
            }
        }
        append('"')
    }

    /** `sendMessage` as JSON: plain text (no `parse_mode`: reason ids carry `_` and `<`), no link preview. */
    fun messageJson(chatId: String, text: String): ByteArray = (
        "{\"chat_id\":" + jsonString(chatId) + ",\"text\":" + jsonString(text) +
            ",\"link_preview_options\":{\"is_disabled\":true}}"
        ).toByteArray(Charsets.UTF_8)

    /**
     * The report as a UTF-8 file of at most [maxBytes]: [Report.text] shortened (oldest events left out, with its
     * note) until it fits. Null if not even the status fits.
     */
    fun reportFile(report: Report, maxBytes: Int): ByteArray? {
        var maxChars = maxBytes
        repeat(MAX_FIT_ROUNDS) {
            val bytes = report.text(maxChars).toByteArray(Charsets.UTF_8)
            if (bytes.size <= maxBytes) return bytes
            // Shrink by the share it is too large, and a little more, so that a few rounds suffice.
            val next = (maxChars.toLong() * maxBytes / bytes.size * 9 / 10).toInt()
            maxChars = if (next < maxChars) next else maxChars - 1
            if (maxChars <= 0) return null
        }
        return null
    }

    /**
     * `multipart/form-data` (RFC 7578, CRLF framing): the text [fields] in order, then the file [fileBytes] as
     * [fileField] named [fileName], as three parts: the framing before the file, [fileBytes] itself (not copied) and
     * the closing framing. Null if [boundary] occurs in any content (the caller takes another one) or a name is not a
     * plain token.
     */
    fun multipart(
        boundary: String,
        fields: List<Pair<String, String>>,
        fileField: String,
        fileName: String,
        fileContentType: String,
        fileBytes: ByteArray,
    ): RequestBody? {
        if (!BOUNDARY.matches(boundary)) return null
        val names = fields.map { it.first } + fileField
        if (names.any { !NAME.matches(it) } || !FILE_NAME.matches(fileName) || !CONTENT_TYPE.matches(fileContentType)) {
            return null
        }
        if (fields.any { boundary in it.second } || contains(fileBytes, boundary.toByteArray(Charsets.US_ASCII))) {
            return null
        }
        val head = StringBuilder()
        for ((name, value) in fields) {
            head.append("--$boundary$CRLF")
            head.append("Content-Disposition: form-data; name=\"$name\"$CRLF")
            head.append("Content-Type: text/plain; charset=utf-8$CRLF$CRLF")
            head.append(value)
            head.append(CRLF)
        }
        head.append("--$boundary$CRLF")
        head.append("Content-Disposition: form-data; name=\"$fileField\"; filename=\"$fileName\"$CRLF")
        head.append("Content-Type: $fileContentType$CRLF$CRLF")
        // Names, file name, type and boundary are ASCII (checked above): UTF-8 encodes them unchanged.
        val tail = "$CRLF--$boundary--$CRLF".toByteArray(Charsets.US_ASCII)
        return RequestBody(listOf(head.toString().toByteArray(Charsets.UTF_8), fileBytes, tail))
    }

    /** A random boundary from [randomHex] (24 hex characters wanted). */
    fun boundary(randomHex: String): String = "----ElderShell$randomHex"

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    private const val CRLF = "\r\n"
    private const val MAX_FIT_ROUNDS = 12
    private val BOUNDARY = Regex("^[A-Za-z0-9-]{1,70}$")
    private val NAME = Regex("^[a-z_]{1,32}$")
    private val FILE_NAME = Regex("^[A-Za-z0-9._-]{1,64}$")
    private val CONTENT_TYPE = Regex("^[a-z]+/[a-z0-9.+-]+(; charset=[a-z0-9-]+)?$")
}
