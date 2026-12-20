package dev.eldershell.app.report.telegram

import dev.eldershell.app.KotlinLexer.lex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Tripwire for the Telegram package (`report/telegram/`) and the network code its token-bearing URLs pass through
 * (`net/`), stricter than `diag.EventDetailSourceTest`: those URLs carry the bot token, and so may the message of any
 * exception of a connection. The source is lexed first ([lex]: comments, strings, raw strings, char literals and
 * templates), so neither a quote in a char literal nor a brace in a string can hide a call. In these files:
 * - a caught throwable may only be named as `x.javaClass.simpleName` or tested with `x is …`; only a caught
 *   `CancellationException` may be thrown on (`throw x`: any other would reach the crash handler's log). It is never
 *   logged, interpolated, concatenated, turned into a string or passed on;
 * - no `.message`, `localizedMessage`, `stackTraceToString`, `printStackTrace`, `responseMessage`,
 *   `getResponseMessage`, `getStackTraceString` or `Log.println` anywhere, and no `runCatching` (its throwable would
 *   escape the catch rule);
 * - a `Log.*(…)` call has exactly two arguments, the second one string literal or template, nothing concatenated (no
 *   throwable, neither as a third argument nor as the second of `Log.w(tag, t)`), and `logWarning(…)` has one.
 */
class TelegramSourceTest {
    @Test
    fun noThrowableOrMessageLeavesThePackage() {
        val files = listOf("report/telegram", "net").flatMap { dir ->
            val found = listOf("src/main/kotlin/dev/eldershell/app/$dir", "app/src/main/kotlin/dev/eldershell/app/$dir")
                .map(::File).firstOrNull { it.isDirectory } ?: error("$dir sources not found")
            found.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
        assertTrue("sources: $files", files.map { it.name }.containsAll(SCANNED))
        val found = files.flatMap { f -> violations(f.readText()).map { "${f.name}: $it" } }
        assertEquals("sources that may leak the token:\n" + found.joinToString("\n"), emptyList<String>(), found)
    }

    @Test
    fun theRulesCatchTheUsualForms() {
        val bad = listOf(
            "try { x() } catch (t: Throwable) { Log.w(TAG, \"failed\", t) }",
            "try { x() } catch (e: IOException) { log(\"failed \$e\") }",
            "try { x() } catch (e: IOException) { log(\"failed \${e}\") }",
            "try { x() } catch (e: IOException) { log(\"failed \" + e) }",
            "try { x() } catch (e: IOException) { log(e.toString()) }",
            "try { x() } catch (e: IOException) { result(e.cause) }",
            "try { x() } catch (e: IOException) { failure(e, route) }",
            "try { x() } catch (ex: Exception) {\n    Log.e(TAG, \"x\",\n        ex)\n}",
            "val m = t.message",
            "val m = error?.localizedMessage",
            "val s = t.stackTraceToString()",
            "conn.responseMessage",
            "conn.getResponseMessage()",
            "Log.w(TAG, \"x\", cause)",
            "Log.e(\"T\", \"a, b\", whatever)",
            "logWarning(\"x\", t)",
            "runCatching { x() }.onFailure { log(\"\$it\") }",
            // The two-argument throwable overloads, the trace as text, the raw log call.
            "Log.w(TAG, t)",
            "Log.wtf(TAG, error)",
            "Log.w(TAG, message)",
            "val s = Log.getStackTraceString(t)",
            "Log.println(Log.WARN, TAG, s)",
            // Thrown on: the crash handler logs it with its message.
            "try { x() } catch (e: IOException) { throw e }",
            "try { x() } catch (t: Throwable) { if (y) throw t }",
            // A quote in a char literal or a raw string, a brace in a string, a nested comment: none hides a call.
            "fun q() = append('\"')\ntry { x() } catch (t: Throwable) { Log.w(TAG, \"failed\", t) }",
            "val r = \"\"\" \" \"\"\"\ntry { x() } catch (e: IOException) { log(\"a \$e\") }",
            "try { x() } catch (t: Throwable) { log(\"}\"); log(\"b \$t\") }",
            "try { x() } catch (t: Throwable) { log('}'.toString()); log(\"b \" + t) }",
            "/* a /* nested */ \" */\ntry { x() } catch (e: IOException) { log(\"x\" + e) }",
            "Log.w(TAG, \"a, b\".let { t })",
            // A caught throwable concatenated or templated into the message, and a concatenation of anything.
            "try { x() } catch (failure: Throwable) { Log.w(TAG, \"failed: \" + failure + \".\") }",
            "try { x() } catch (failure: Throwable) { Log.w(TAG, \"failed: \$failure\") }",
            "Log.w(TAG, \"failed: \" + failure + \".\")",
            "Log.w(TAG, \"a\" + \"b\")",
        )
        for (sample in bad) assertTrue(sample, violations(sample).isNotEmpty())
        val good = listOf(
            "try { x() } catch (t: Throwable) { log(\"failed (\${t.javaClass.simpleName})\") }",
            "try { x() } catch (e: CancellationException) { throw e }",
            "try { x() } catch (e: kotlinx.coroutines.CancellationException) { throw e }",
            "try { x() } catch (t: Throwable) { when { t is NetworkStopped -> 1 } }",
            "try { x() } catch (e: Exception) { false }",
            "Log.w(TAG, \"x (\${t.javaClass.simpleName})\")",
            "Log.w(TAG, \"\$message\")",
            "Log.w(TAG, \"a, b\")",
            "Log.w(TAG, \"a + b\")",
            "logWarning(\"store: x\")",
            "// t.message and Log.w(TAG, \"x\", t) in a comment",
            "/* t.message /* Log.w(TAG, t) */ still a comment */",
            "val t = 1; val s = \"\$t\"",
            "val q = '\"'; val s = \"t.message\"",
            "val r = \"\"\"Log.w(TAG, t) \$x\"\"\"",
        )
        for (sample in good) assertEquals(sample, emptyList<String>(), violations(sample))
    }

    private companion object {
        /** The files that receive or open the token-bearing URL, besides the Telegram package itself. */
        val SCANNED = listOf(
            "TelegramHttp.kt",
            "TelegramTarget.kt",
            "TelegramWiring.kt",
            "TelegramEndpoint.kt",
            "HttpSupport.kt",
            "NetworkRoute.kt",
            "SystemNetwork.kt",
            "TransportPolicy.kt",
        )

        val BANNED = Regex(
            """\.message\b|localizedMessage|stackTraceToString|printStackTrace|responseMessage|ResponseMessage|""" +
                """getStackTraceString|\bLog\.println\b|runCatching|onFailure|exceptionOrNull""",
        )
        val CATCH = Regex("""catch\s*\(\s*(\w+)\s*:\s*([\w.]+)\s*\)\s*\{""")
        val LOG_CALL = Regex("""\bLog\.(v|d|i|w|e|wtf)\(""")
        val LOG_WARNING = Regex("""\blogWarning\(""")

        fun violations(source: String): List<String> {
            val lexed = lex(source)
            val code = lexed.code
            val text = lexed.text
            val found = mutableListOf<String>()
            BANNED.findAll(code).forEach { found += "banned: ${it.value}" }
            for (m in LOG_CALL.findAll(code)) {
                val args = arguments(code, text, m.range.last)
                // The message: one string literal or template, nothing around it ("a".let { t }, "a" + t + "."): no
                // `+` in the code view (literal parts blanked, so a `+` in the text does not count).
                // Not caught: a plain template of a name that is not a caught throwable here ("failed: $failure"
                // with a throwable passed in as a parameter); the rule cannot tell its type from "http_$code".
                val message = args.getOrNull(1)?.let { text.substring(it.first, it.last + 1).trim() }
                val messageCode = args.getOrNull(1)?.let { code.substring(it.first, it.last + 1).trim() }
                when {
                    args.size != 2 -> found += "Log with ${args.size} arguments"
                    message == null || message.length < 2 || !message.startsWith('"') || !message.endsWith('"') ||
                        messageCode == null || '+' in messageCode ->
                        found += "Log without a plain string message"
                }
            }
            for (m in LOG_WARNING.findAll(code)) {
                if (arguments(code, text, m.range.last).size >= 2) found += "logWarning with throwable"
            }
            for (m in CATCH.findAll(code)) {
                val name = m.groupValues[1]
                val mayRethrow = m.groupValues[2].substringAfterLast('.') == "CancellationException"
                val open = m.range.last
                val close = closing(code, open)
                val body = code.substring(open, close)
                for (u in Regex("""\b$name\b""").findAll(body)) {
                    val after = body.substring(u.range.last + 1)
                    val before = body.substring(0, u.range.first)
                    val allowed = after.startsWith(".javaClass.simpleName") ||
                        Regex("""^\s+is\b""").containsMatchIn(after) ||
                        (mayRethrow && Regex("""\bthrow\s+$""").containsMatchIn(before))
                    if (!allowed) found += "caught $name used: ${body.take(80)}"
                }
                // A plain template ("$t") is blanked in the code view: look for it in the text.
                if (Regex("""\$$name\b""").containsMatchIn(text.substring(open, close))) {
                    found += "caught $name in a string: ${body.take(80)}"
                }
            }
            return found
        }

        /**
         * The ranges of the top-level arguments of the call whose `(` is at [open] in the code view (string contents
         * blanked, so their commas and brackets do not count); an empty one after a trailing comma is left out.
         */
        fun arguments(code: String, text: String, open: Int): List<IntRange> {
            val args = mutableListOf<IntRange>()
            var depth = 0
            var start = open + 1
            for (i in open until code.length) {
                when (code[i]) {
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> if (--depth == 0) {
                        args += start until i
                        return args.filter { text.substring(it.first, it.last + 1).isNotBlank() }
                    }
                    ',' -> if (depth == 1) {
                        args += start until i
                        start = i + 1
                    }
                }
            }
            return args
        }

        /** Index after the brace in [code] that closes the one at [open] (the end of [code] if none). */
        fun closing(code: String, open: Int): Int {
            var depth = 0
            for (i in open until code.length) {
                when (code[i]) {
                    '{' -> depth++
                    '}' -> if (--depth == 0) return i + 1
                }
            }
            return code.length
        }
    }
}
