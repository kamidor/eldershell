package dev.eldershell.app

/**
 * A small Kotlin lexer for the source tripwires (`diag.EventDetailSourceTest`, `report.telegram.TelegramSourceTest`):
 * line and nested block comments, string, raw string and char literals, and `${}` templates, whose expressions are
 * code again.
 */
internal object KotlinLexer {
    /**
     * Two views of one source, both as long as it, so offsets match: [text] has comments blanked and literals kept;
     * [code] has comments and the literal parts of strings and chars blanked (newlines kept), `${}` expressions kept.
     */
    class Lexed(val text: String, val code: String)

    private const val CODE = 0
    private const val STRING = 1
    private const val RAW = 2

    /** Splits [src] into [Lexed.text] and [Lexed.code]; nested block comments and `${}` templates are followed. */
    fun lex(src: String): Lexed {
        val text = StringBuilder(src.length)
        val code = StringBuilder(src.length)
        fun keep(s: CharSequence) {
            text.append(s)
            code.append(s)
        }
        fun blank(s: CharSequence, inText: Boolean) {
            for (ch in s) {
                val b = if (ch == '\n') '\n' else ' '
                text.append(if (inText) ch else b)
                code.append(b)
            }
        }
        // For each open `${}` template: the string mode to go back to and the brace depth outside it.
        val returnModes = ArrayDeque<Int>()
        val outerDepths = ArrayDeque<Int>()
        var mode = CODE
        var depth = 0
        var i = 0
        while (i < src.length) {
            val c = src[i]
            if (mode == CODE) {
                when {
                    src.startsWith("//", i) -> {
                        val end = src.indexOf('\n', i).let { if (it < 0) src.length else it }
                        blank(src.substring(i, end), inText = false)
                        i = end
                        continue
                    }
                    src.startsWith("/*", i) -> {
                        var nesting = 0
                        var k = i
                        while (k < src.length) {
                            if (src.startsWith("/*", k)) {
                                nesting++
                                k += 2
                            } else if (src.startsWith("*/", k)) {
                                k += 2
                                if (--nesting == 0) break
                            } else {
                                k++
                            }
                        }
                        val end = minOf(k, src.length)
                        blank(src.substring(i, end), inText = false)
                        i = end
                        continue
                    }
                    src.startsWith("\"\"\"", i) -> {
                        blank("\"\"\"", inText = true)
                        i += 3
                        mode = RAW
                        continue
                    }
                    c == '"' -> {
                        blank("\"", inText = true)
                        i++
                        mode = STRING
                        continue
                    }
                    c == '\'' -> {
                        val end = if (i + 1 < src.length && src[i + 1] == '\\') src.indexOf('\'', i + 3) else i + 2
                        val stop = if (end < 0) src.length else minOf(end + 1, src.length)
                        blank(src.substring(i, stop), inText = true)
                        i = stop
                        continue
                    }
                    c == '{' && returnModes.isNotEmpty() -> depth++
                    c == '}' && returnModes.isNotEmpty() -> if (depth == 0) {
                        blank("}", inText = true)
                        i++
                        mode = returnModes.removeLast()
                        depth = outerDepths.removeLast()
                        continue
                    } else {
                        depth--
                    }
                }
                keep(c.toString())
                i++
            } else {
                when {
                    mode == STRING && c == '\\' -> {
                        blank(src.substring(i, minOf(i + 2, src.length)), inText = true)
                        i += 2
                    }
                    mode == STRING && c == '"' -> {
                        blank("\"", inText = true)
                        i++
                        mode = CODE
                    }
                    mode == RAW && src.startsWith("\"\"\"", i) -> {
                        // A raw string ends on the last three of its closing quotes.
                        var k = i
                        while (k + 3 < src.length && src[k + 3] == '"') k++
                        blank(src.substring(i, k + 3), inText = true)
                        i = k + 3
                        mode = CODE
                    }
                    src.startsWith("\${", i) -> {
                        blank("\${", inText = true)
                        i += 2
                        returnModes.addLast(mode)
                        outerDepths.addLast(depth)
                        depth = 0
                        mode = CODE
                    }
                    else -> {
                        blank(c.toString(), inText = true)
                        i++
                    }
                }
            }
        }
        return Lexed(text.toString(), code.toString())
    }
}
