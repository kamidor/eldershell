package dev.eldershell.app.net

/** JSON `null`, distinct from a missing key. */
object JsonNull

/** The input is not JSON this reader accepts; [message] is a short id (never input text). */
class JsonException(message: String) : Exception(message)

/**
 * A strict JSON reader for untrusted input (RFC 8259, no extensions): objects become [LinkedHashMap], arrays [List],
 * strings [String], integers [Long], other numbers [Double], `true`/`false` [Boolean], `null` [JsonNull]. Every limit
 * in [Limits] is checked while reading, so hostile input costs at most [Limits.maxChars] of memory and time and can
 * never overflow the stack. A byte order mark, a duplicate key, trailing content, an integer outside [Long] and a
 * non-finite number are refused. Pure; the platform's `org.json` is a stub in JVM unit tests, which is why this exists.
 */
class MiniJson private constructor(private val text: String, private val limits: Limits) {
    data class Limits(
        val maxChars: Int = 1 shl 20,
        val maxDepth: Int = 32,
        val maxStringChars: Int = 65_536,
        val maxValues: Int = 200_000,
    )

    private var pos = 0
    private var values = 0

    companion object {
        /** Throws [JsonException] for anything it does not accept. */
        fun parse(text: String, limits: Limits = Limits()): Any {
            if (text.length > limits.maxChars) throw JsonException("too_large")
            val reader = MiniJson(text, limits)
            reader.skipWhitespace()
            val value = reader.value(depth = 0)
            reader.skipWhitespace()
            if (reader.pos != text.length) throw JsonException("trailing")
            return value
        }

        private const val MAX_NUMBER_CHARS = 40
    }

    private fun value(depth: Int): Any {
        if (depth > limits.maxDepth) throw JsonException("too_deep")
        if (++values > limits.maxValues) throw JsonException("too_many_values")
        if (pos >= text.length) throw JsonException("truncated")
        return when (text[pos]) {
            '{' -> obj(depth)
            '[' -> array(depth)
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", JsonNull)
            else -> number()
        }
    }

    private fun obj(depth: Int): Map<String, Any> {
        pos++
        val map = LinkedHashMap<String, Any>()
        skipWhitespace()
        if (peek() == '}') {
            pos++
            return map
        }
        while (true) {
            if (peek() != '"') throw JsonException("expected_key")
            val key = string()
            skipWhitespace()
            if (peek() != ':') throw JsonException("expected_colon")
            pos++
            skipWhitespace()
            val v = value(depth + 1)
            if (map.put(key, v) != null) throw JsonException("duplicate_key")
            skipWhitespace()
            when (peek()) {
                ',' -> {
                    pos++
                    skipWhitespace()
                }
                '}' -> {
                    pos++
                    return map
                }
                else -> throw JsonException("expected_comma")
            }
        }
    }

    private fun array(depth: Int): List<Any> {
        pos++
        val list = ArrayList<Any>()
        skipWhitespace()
        if (peek() == ']') {
            pos++
            return list
        }
        while (true) {
            list += value(depth + 1)
            skipWhitespace()
            when (peek()) {
                ',' -> {
                    pos++
                    skipWhitespace()
                }
                ']' -> {
                    pos++
                    return list
                }
                else -> throw JsonException("expected_comma")
            }
        }
    }

    private fun string(): String {
        pos++
        val out = StringBuilder()
        while (true) {
            if (pos >= text.length) throw JsonException("truncated")
            val c = text[pos++]
            when {
                c == '"' -> return out.toString()
                c == '\\' -> out.append(escape())
                c < ' ' -> throw JsonException("control_char")
                else -> out.append(c)
            }
            if (out.length > limits.maxStringChars) throw JsonException("string_too_long")
        }
    }

    private fun escape(): Char {
        if (pos >= text.length) throw JsonException("truncated")
        return when (val e = text[pos++]) {
            '"', '\\', '/' -> e
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                if (pos + 4 > text.length) throw JsonException("truncated")
                val hex = text.substring(pos, pos + 4)
                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) throw JsonException("bad_escape")
                pos += 4
                hex.toInt(16).toChar()
            }
            else -> throw JsonException("bad_escape")
        }
    }

    private fun literal(word: String, value: Any): Any {
        if (!text.startsWith(word, pos)) throw JsonException("bad_literal")
        pos += word.length
        return value
    }

    private fun number(): Any {
        val start = pos
        if (peek() == '-') pos++
        when {
            peek() == '0' -> pos++
            peek() in '1'..'9' -> while (peek() in '0'..'9') pos++
            else -> throw JsonException("unexpected_char")
        }
        var integer = true
        if (peek() == '.') {
            integer = false
            pos++
            if (peek() !in '0'..'9') throw JsonException("bad_number")
            while (peek() in '0'..'9') pos++
        }
        if (peek() == 'e' || peek() == 'E') {
            integer = false
            pos++
            if (peek() == '+' || peek() == '-') pos++
            if (peek() !in '0'..'9') throw JsonException("bad_number")
            while (peek() in '0'..'9') pos++
        }
        if (pos - start > MAX_NUMBER_CHARS) throw JsonException("number_too_long")
        val token = text.substring(start, pos)
        if (integer) return token.toLongOrNull() ?: throw JsonException("number_range")
        val d = token.toDouble()
        if (!d.isFinite()) throw JsonException("number_range")
        return d
    }

    private fun peek(): Char = if (pos < text.length) text[pos] else '\u0000'

    private fun skipWhitespace() {
        while (pos < text.length && text[pos].let { it == ' ' || it == '\t' || it == '\n' || it == '\r' }) pos++
    }
}
