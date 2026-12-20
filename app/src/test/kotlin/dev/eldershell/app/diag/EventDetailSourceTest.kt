package dev.eldershell.app.diag

import dev.eldershell.app.KotlinLexer.lex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Guards the event log against free text: event details are built from fixed tokens, ids, numbers and exception
 * class names, never from exception messages (an `ActivityNotFoundException` names the `tel:` URI, an
 * `IOException` the file path).
 *
 * This is a tripwire against the common slips, not a proof. Comments are removed first. In every main source file,
 * reading a throwable's message (`e.message`, `error?.localizedMessage`, `stackTraceToString()`) is banned. Each event
 * call (`Events.*(`, the updater's `event(` and `checkFailed(`, and the wrappers that record events) is read as a
 * whole call expression, also across lines; in it, a throwable may not be interpolated (`$t`, `${t}`, `${t ?: x}`,
 * `${t!!}`), concatenated (`+ t`) or turned into a string (`t.toString()`), since its `toString` carries the message,
 * and no `.message` may be read except `event.message` (a `LoggedEvent`). `$it` counts as a throwable only inside
 * `t?.let { }` / `t.let { }` on a throwable name. `${t.javaClass.simpleName}` is fine.
 *
 * It cannot see: throwables under other names, a message passed through a variable or a function built away from the
 * event call (`val s = describe(t); Events.record(kind, s)`), free text that is no exception message (a server's
 * release tag, a settings value), or event calls through a wrapper not listed in [EVENT_SITE].
 */
class EventDetailSourceTest {
    /**
     * Known violations, by path below `src/main/kotlin/dev/eldershell/app/` and trimmed line text. They are tolerated
     * until fixed; an entry that no longer matches anything is fine (the fix may land elsewhere first).
     */
    private val knownExceptions = emptySet<Pair<String, String>>()

    @Test
    fun noEventDetailCarriesAnExceptionMessage() {
        val root = sourceRoot()
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("no Kotlin sources under $root", files.size > 20)
        val found = mutableListOf<String>()
        var eventSites = 0
        for (file in files) {
            val path = file.relativeTo(root).invariantSeparatorsPath
            val text = file.readText()
            val lines = text.lines()
            val scan = scan(text)
            eventSites += scan.eventSites
            for (line in scan.lines) {
                val source = lines[line].trim()
                if ((path to source) !in knownExceptions) found += "$path:${line + 1}: $source"
            }
        }
        // The scan must have seen the known event call sites, or it checked nothing.
        assertTrue("only $eventSites event call sites found", eventSites >= 10)
        if (found.isNotEmpty()) {
            fail("event details must not carry exception messages:\n" + found.joinToString("\n"))
        }
    }

    @Test
    fun theRulesCatchTheUsualForms() {
        val bad = listOf(
            "Events.record(EventKind.RETURN_HOME_FAILED, \"start:\${t.message}\")",
            "val detail = e.message ?: \"none\"",
            "val detail = error?.message ?: \"none\"",
            "note = \"\${failure?.message ?: \"\"}\"",
            "guardSetupFailed(\"start:\" + error.localizedMessage)",
            "event(EventKind.UPDATE_FAILED, \"\$code \${t}\")",
            "Events.record(EventKind.BOOT, \"failed: \$e\")",
            "Events.record(EventKind.BOOT, \"failed: \$error\")",
            "Events.record(EventKind.BOOT, \"start:\" + t)",
            "Events.record(EventKind.BOOT, t.toString())",
            "Events.record(EventKind.BOOT, it?.toString() ?: \"\")",
            "Events.guardSetupFailed(\"start:\$t\")",
            "guardSetupFailed(\"start:\$t\")",
            "callVolumeFailed(\"call_start:\" + failure)",
            "unreadableEvent(true, \"\$throwable\")",
            "Events.record(EventKind.BOOT, \"x\" + detail.message)",
            "Events.record(\n    EventKind.RETURN_HOME_FAILED,\n    \"start:\$t\",\n)",
            "Events.record(\n    EventKind.BOOT,\n    \"start:\" +\n        cause,\n)",
            "val trace = t.stackTraceToString()",
            "note = \"\${failure.cause.message}\"",
            // Second round: `)` in a string must not end the call early.
            "Events.record(EventKind.BOOT, \"step 1) \$t\")",
            "Events.record(EventKind.BOOT, \"x\" + ')'.toString() + t)",
            "Events.record(EventKind.BOOT, \"start:\${t ?: \"none\"}\")",
            "Events.record(EventKind.BOOT, \"start:\${t!!}\")",
            "record.recordFailed(step.reason.id + (error?.let { \":\$it\" } ?: \"\"))",
            "error?.let { Events.record(EventKind.BOOT, \"start:\$it\") }",
            "t.let { Events.record(EventKind.BOOT, \"start:\${it}\") }",
            "failure?.let { guardSetupFailed(\"start:\" + it) }",
            "return checkFailed(values, now, level, \"parse_\${e.message}\")",
            "events.forEach { Events.record(it.kind, it.message) }",
            // A raw string ending in four quotes ends on the last three: the event call after it is code again.
            "val s = \"\"\"say \"hi\"\"\"\"\nEvents.record(EventKind.BOOT, \"\$t\")",
        )
        for (sample in bad) assertTrue(sample, scan(sample).lines.isNotEmpty())
        val good = listOf(
            "Events.record(EventKind.RETURN_HOME_FAILED, \"\${prefix}start:\${t.javaClass.simpleName}\")",
            "Events.record(EventKind.GUARD_SETUP_FAILED, \"foreground:\${t?.javaClass?.simpleName}\")",
            "Events.record(EventKind.BOOT, \"start:\" + t.javaClass.simpleName)",
            "Events.record(EventKind.SETTINGS_UNREADABLE, \"\$errorClass; restrictions left as they are\")",
            "append(sanitize(event.message))",
            "Events.record(event.kind, event.message)",
            "Log.w(TAG, \"photo not loaded (\${e.javaClass.simpleName})\")",
            "event(EventKind.UPDATE_FAILED, \"\$code \$reason \$note\")",
            "// Never log e.message here",
            "/* Events.record(EventKind.BOOT, \"\$t\"), e.message */",
            "/**\n * Not `t.toString()` nor e.message.\n */\nval x = 1",
            "Events.record(EventKind.BOOT, \"see https://example.org/\$code\") // e.message",
            // A char literal '"' does not open a string, so the comment after it is still removed.
            "val c = '\"'\n// e.message\nval d = \"\\\"\"",
            "Events.record(EventKind.BOOT, \"\${if (ok) \"a\" else \"b\"} \$code\")",
            // Second round.
            "events.map { \"\${it.kind}: \${it.message}\" }",
            "/* outer /* inner */ e.message */\nval x = 1",
            "val s = \"\"\"say \"hi\"\"\"\"\n// e.message",
            "Events.record(EventKind.BOOT, \"open (\")\nLog.w(TAG, \"failed: \$t\")",
            "Events.record(EventKind.BOOT, \"x\" + '('.toString())\nLog.w(TAG, \"failed: \$t\")",
            "reasons.forEach { Events.record(EventKind.BOOT, \"start:\$it\") }",
            "record.recordFailed(step.reason.id + (error?.let { \":\${it.javaClass.simpleName}\" } ?: \"\"))",
        )
        for (sample in good) assertEquals(sample, emptyList<Int>(), scan(sample).lines)
    }

    @Test
    fun violationsAreReportedOnTheLineOfTheOffendingText() {
        val text = "fun f() {\n    Events.record(\n        EventKind.BOOT,\n        \"start:\$t\",\n    )\n}\n"
        assertEquals(listOf(3), scan(text).lines)
    }

    /**
     * Event details and logs carry fixed reason ids for the network (`net.NetworkUse`), never what names a network:
     * no main source reads a Wi-Fi name (SSID, BSSID), the transport info that holds it or a network's extra info.
     * A tripwire like the rest: comments and string literals are not code.
     */
    @Test
    fun noSourceReadsWhatNamesANetwork() {
        val root = sourceRoot()
        val found = mutableListOf<String>()
        for (file in root.walkTopDown().filter { it.isFile && it.extension == "kt" }) {
            val code = lex(file.readText()).code
            code.lines().forEachIndexed { i, line ->
                if (NETWORK_NAME.containsMatchIn(line)) {
                    found +=
                        "${file.relativeTo(root).invariantSeparatorsPath}:${i + 1}"
                }
            }
        }
        assertEquals("network names read in: $found", emptyList<String>(), found)
        for (bad in listOf("info.ssid", "wifiInfo.getSSID()", "caps.transportInfo", "network.extraInfo", "WifiInfo")) {
            assertTrue(bad, NETWORK_NAME.containsMatchIn(lex(bad).code))
        }
        // A comment that names it is no read.
        assertEquals(false, NETWORK_NAME.containsMatchIn(lex("val x = 1 // ssid").code))
    }

    private fun sourceRoot(): File {
        val candidates = listOf("src/main/kotlin/dev/eldershell/app", "app/src/main/kotlin/dev/eldershell/app")
        return candidates.map(::File).firstOrNull { it.isDirectory }
            ?: error("main sources not found from ${File("").absolutePath}")
    }

    /** [lines]: 0-based lines with a violation; [eventSites]: event calls seen. */
    private class Scan(val lines: List<Int>, val eventSites: Int)

    /**
     * [text]: the source with comments replaced by spaces. [code]: the same, with string and char literals blanked
     * as well (the code in `${}` templates stays, its `${` and `}` are blanked). Both keep every offset and line.
     */
    private companion object {
        /** The names throwables usually have here. */
        const val THROWABLE = "e|t|ex|exc|err|error|throwable|cause|failure"

        /** A throwable's message read directly, anywhere. */
        val MESSAGE = Regex("""\b($THROWABLE)\??\.(message|localizedMessage)\b""")

        /** Message or trace text, whatever the variable is called. */
        val ANY_TRACE = Regex("""localizedMessage|stackTraceToString|printStackTrace""")

        /** An event call; the match ends at its opening parenthesis. */
        val EVENT_SITE = Regex(
            """\bEvents\.\w+\(|\b(event|guardSetupFailed|guardCorrectionFailed|callVolumeFailed|unreadableEvent|""" +
                """recordUnreadable|recordChanged|recordFailed|checkFailed)\(""",
        )

        /** In an event call: a throwable interpolated, concatenated or turned into a string, or any `.message`. */
        val IN_EVENT = listOf(
            Regex("""\$($THROWABLE)\b"""),
            Regex("""\$\{\s*($THROWABLE)\s*(}|!!|\?:)"""),
            Regex("""\+\s*($THROWABLE)\b(?!\s*\??\.)"""),
            Regex("""\b($THROWABLE|it)\??\.toString\(\)"""),
            Regex("""\b(?!event\b)\w+\??\.message\b"""),
        )

        /** What names a network: a Wi-Fi's SSID or BSSID, the transport info or extra info that carries it. */
        val NETWORK_NAME = Regex("""(?i)\bb?ssid\b|getB?SSID|transportInfo|extraInfo|\bWifiInfo\b|connectionInfo""")

        /** `it` used as text; a violation only inside `t?.let { }` on a throwable name ([LET_ON_THROWABLE]). */
        val IT_TEXT = Regex("\\\$it\\b|" + """\$\{\s*it\s*(}|!!|\?:)|\+\s*it\b(?!\s*\??\.)""")
        val LET_ON_THROWABLE = Regex("""\b($THROWABLE)\s*\??\.let\s*$""")

        fun scan(source: String): Scan {
            val lexed = lex(source)
            val text = lexed.text
            val lineStarts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
            fun lineOf(offset: Int) = lineStarts.indexOfLast { it <= offset }
            val bad = sortedSetOf<Int>()
            for (rule in listOf(MESSAGE, ANY_TRACE)) {
                rule.findAll(text).forEach { bad += lineOf(it.range.first) }
            }
            var sites = 0
            for (site in EVENT_SITE.findAll(lexed.code)) {
                sites++
                val open = site.range.last
                val close = closingParen(lexed.code, open)
                val call = text.substring(open, close)
                for (rule in IN_EVENT) rule.findAll(call).forEach { bad += lineOf(open + it.range.first) }
                for (match in IT_TEXT.findAll(call)) {
                    val at = open + match.range.first
                    if (insideLetOnThrowable(lexed.code, at)) bad += lineOf(at)
                }
            }
            return Scan(bad.toList(), sites)
        }

        /** The innermost lambda around [at] in [code] is `{ }` after `<throwable>?.let`. */
        fun insideLetOnThrowable(code: String, at: Int): Boolean {
            var depth = 0
            for (i in at - 1 downTo 0) {
                when (code[i]) {
                    '}' -> depth++
                    '{' -> if (depth == 0) {
                        return LET_ON_THROWABLE.containsMatchIn(code.substring(maxOf(0, i - 80), i))
                    } else {
                        depth--
                    }
                }
            }
            return false
        }

        /** Index after the parenthesis in [code] that closes the one at [open] (the end of [code] if none). */
        fun closingParen(code: String, open: Int): Int {
            var depth = 0
            for (i in open until code.length) {
                when (code[i]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) return i + 1
                }
            }
            return code.length
        }
    }
}
