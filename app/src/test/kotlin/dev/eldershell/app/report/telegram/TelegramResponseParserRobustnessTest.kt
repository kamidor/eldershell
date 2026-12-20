package dev.eldershell.app.report.telegram

import dev.eldershell.app.Robustness
import dev.eldershell.app.Robustness.BOM
import dev.eldershell.app.net.MiniJson
import dev.eldershell.app.report.SendResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/**
 * Answers of the Bot API come from the network: whatever the body, the status and the `Retry-After` header,
 * [TelegramResponseParser.parse] returns, never throws, and stops the target ([SendResult.SetupNeeded]) or drops the
 * request ([SendResult.Rejected] for a 400) only for a body that is a JSON object with `"ok": false`. The bytes are
 * decoded as `TelegramHttp` does (`toString(UTF_8)`, malformed input becomes U+FFFD).
 */
class TelegramResponseParserRobustnessTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val okSample = """{"ok":true,"result":{"message_id":7,"chat":{"id":-100123,"type":"group"},"text":"x"}}"""
    private val chatSample =
        """{"ok":false,"error_code":400,"description":"Bad Request: chat not found","parameters":{"x":[1,2.5,null]}}"""
    private val migrateSample =
        """{"ok":false,"error_code":400,"description":"Bad Request: group upgraded",""" +
            """"parameters":{"migrate_to_chat_id":-1001234567890}}"""
    private val waitSample =
        """{"ok":false,"error_code":429,"description":"Too Many Requests: retry after 30",""" +
            """"parameters":{"retry_after":30}}"""
    private val samples = listOf(okSample, chatSample, migrateSample, waitSample)

    private val codes = listOf(200, 400, 401, 403, 404, 413, 429, 500, 302, 0, -1, 999)
    private val headers = listOf(null, "30", "-1", "9223372036854775808", "1e3")

    /** The parser's own limits, to tell independently whether a body is a Bot API answer. */
    private val limits = MiniJson.Limits(maxChars = 65_536, maxDepth = 16, maxStringChars = 4_096, maxValues = 2_000)

    private fun okField(body: String?): Any? = try {
        (body?.let { MiniJson.parse(it, limits) } as? Map<*, *>)?.let { if (it.containsKey("ok")) it["ok"] else NONE }
    } catch (e: Exception) {
        null
    }

    private var calls = 0

    /** Parses [body] with every status and header; fails on an exception or a result the contract does not allow. */
    private fun check(body: String?, what: () -> String) {
        val ok = okField(body)
        for (code in codes) {
            for (header in headers) {
                calls++
                val result = Robustness.expect({ "${what()} code $code header $header" }) {
                    TelegramResponseParser.parse(code, body, header)
                }
                Robustness.expect({ "${what()} code $code header $header: $result" }) {
                    assertAllowed(code, ok, result)
                }
            }
        }
    }

    private fun check(bytes: ByteArray, what: () -> String) = check(String(bytes, Charsets.UTF_8), what)

    private fun assertAllowed(code: Int, ok: Any?, result: SendResult) {
        val refusedByApi = ok == false
        val http = "http_$code"
        when (code) {
            200 -> assertEquals(if (ok == true) SendResult.Ok else SendResult.RetryLater("bad_response"), result)
            400 -> if (refusedByApi) {
                assertTrue(
                    result == SendResult.Rejected(http) || result == SendResult.SetupNeeded("chat_not_found") ||
                        result == SendResult.SetupNeeded("chat_migrated"),
                )
            } else {
                assertEquals(SendResult.RetryLater(http), result)
            }
            401, 403, 404 ->
                assertEquals(if (refusedByApi) SendResult.SetupNeeded(http) else SendResult.RetryLater(http), result)
            413 -> assertTrue(result == SendResult.Rejected(http) || result is SendResult.RetryLater)
            429 -> assertTrue(result is SendResult.RetryLater)
            else -> assertEquals(SendResult.RetryLater(http), result)
        }
        if (result is SendResult.RetryLater) {
            assertEquals(http.takeIf { code != 200 } ?: "bad_response", result.reason)
            result.retryAfterSeconds?.let {
                val range =
                    TelegramResponseParser.MIN_RETRY_AFTER_SECONDS..TelegramResponseParser.MAX_RETRY_AFTER_SECONDS
                assertTrue("$it", it in range)
            }
        }
        assertTrue(result !is SendResult.HeldBack)
    }

    @Test
    fun theSamplesMeanWhatTheySay() {
        assertEquals(SendResult.Ok, TelegramResponseParser.parse(200, okSample, null))
        assertEquals(SendResult.SetupNeeded("chat_not_found"), TelegramResponseParser.parse(400, chatSample, null))
        assertEquals(SendResult.SetupNeeded("chat_migrated"), TelegramResponseParser.parse(400, migrateSample, null))
        assertEquals(SendResult.RetryLater("http_429", 30), TelegramResponseParser.parse(429, waitSample, "99"))
        for (s in samples) check(s) { s }
    }

    @Test
    fun emptyWhitespaceAndOddEncodings() {
        val odd = listOf(
            null, "", " ", "\r\n", "\t\n ", "\u0000", BOM, "${BOM}$okSample", "$okSample\u0000", "\uD800",
            "{\"ok\":false,\"description\":\"\uD800 chat not found\"}",
            "{\"ok\":false,\"description\":\"\\uD800\\u0000chat not found\"}",
            "{\"ok\":false,\"description\":\"chat\u0000not found\"}",
            "{\r\n\"ok\"\r\n:\r\nfalse\r\n}\r\n", "\uFFFD", "null", "true", "false", "[]", "{}", "\"ok\"",
        )
        for (body in odd) check(body) { body?.let(Robustness::describe) ?: "null" }
        // A byte order mark or trailing NUL makes it no Bot API answer: never permanent.
        assertEquals(SendResult.RetryLater("http_401"), TelegramResponseParser.parse(401, "${BOM}$chatSample", null))
        assertEquals(SendResult.RetryLater("bad_response"), TelegramResponseParser.parse(200, "$okSample\u0000", null))
        for (bytes in listOf(byteArrayOf(0xC3.toByte()), byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()))) {
            check(bytes) { Robustness.describe(bytes) }
        }
    }

    @Test
    fun truncatedAtEveryByteIsNeverPermanentNorOk() {
        var n = 0
        for (sample in samples) {
            for (cut in Robustness.truncations(sample.toByteArray(Charsets.UTF_8))) {
                n++
                val body = String(cut, Charsets.UTF_8)
                check(body) { "cut at ${cut.size} of $sample" }
                for (code in listOf(400, 401, 403, 404)) {
                    assertEquals(
                        body,
                        SendResult.RetryLater("http_$code"),
                        TelegramResponseParser.parse(code, body, null),
                    )
                }
                assertEquals(body, SendResult.RetryLater("bad_response"), TelegramResponseParser.parse(200, body, null))
            }
        }
        assertEquals(samples.sumOf { it.length }, n)
    }

    @Test
    fun everyByteChanged() {
        var n = 0
        for (sample in samples) {
            for (changed in Robustness.byteChanges(sample.toByteArray(Charsets.UTF_8))) {
                n++
                check(changed) { "changed #$n ${Robustness.describe(changed)}" }
            }
        }
        assertTrue("$n", n > samples.sumOf { it.length } * 10)
    }

    @Test
    fun deepLongAndHugeBodies() {
        val bodies = listOf(
            "[".repeat(100_000) + "]".repeat(100_000),
            "{\"ok\":false,\"a\":" + "[".repeat(17) + "]".repeat(17) + "}",
            "{\"ok\":false,\"a\":" + "{\"b\":".repeat(10_000) + "1" + "}".repeat(10_000) + "}",
            "{\"ok\":false,\"description\":\"" + "a".repeat(4_097) + " chat not found\"}",
            "{\"ok\":false,\"" + "k".repeat(4_097) + "\":1}",
            "{\"ok\":false,\"a\":[" + List(2_000) { "0" }.joinToString(",") + "]}",
            "{\"ok\":false,\"a\":" + "1".repeat(41) + "}",
            "{\"ok\":false,\"a\":\"" + "a".repeat(70_000) + "\"}",
            " ".repeat(65_537) + chatSample,
            "{\"ok\":false,\"ok\":false}",
            "{\"ok\":true,\"ok\":true}",
            "{\"ok\":false,\"parameters\":{\"migrate_to_chat_id\":1,\"migrate_to_chat_id\":2}}",
        )
        for (body in bodies) {
            check(body) { Robustness.describe(body.take(200)) }
            // Each is beyond a limit or not JSON: no Bot API answer.
            assertEquals(SendResult.RetryLater("http_403"), TelegramResponseParser.parse(403, body, null))
        }
        // Just within the limits: still read.
        val within = "{\"ok\":false,\"a\":" + "[".repeat(15) + "]".repeat(15) + ",\"description\":\"chat not found\"}"
        assertEquals(SendResult.SetupNeeded("chat_not_found"), TelegramResponseParser.parse(400, within, null))
    }

    @Test
    fun wrongTypesForEveryKnownField() {
        val wrong = listOf(
            "null", "true", "false", "0", "1", "-1", "1.5", "\"\"", "\"true\"", "\"false\"", "[]", "{}", "[false]",
            "{\"ok\":false}", Long.MAX_VALUE.toString(), Long.MIN_VALUE.toString(), "1e3",
        )
        for (sample in samples) {
            for (field in listOf("ok", "description", "parameters", "migrate_to_chat_id", "retry_after", "result")) {
                val value = Regex("\"$field\":(\"[^\"]*\"|\\{[^}]*}|[^,}]*)")
                for (w in wrong) {
                    check(value.replace(sample) { "\"$field\":$w" }) { "$field=$w in $sample" }
                }
            }
        }
        // Only a Long is a migration target, only a Long a wait.
        for (w in listOf("\"-100\"", "-1.0e12", "1e3", "null", "[1]")) {
            val p = migrateSample.replace("-1001234567890", w)
            assertEquals(w, SendResult.Rejected("http_400"), TelegramResponseParser.parse(400, p, null))
            val r = waitSample.replace(":30}", ":$w}")
            assertEquals(w, SendResult.RetryLater("http_429", 7), TelegramResponseParser.parse(429, r, "7"))
        }
    }

    @Test
    fun numbersAndWaitsAtTheLimits() {
        val waits = mapOf(
            "0" to 5L,
            "-1" to 5L,
            "4" to 5L,
            "5" to 5L,
            "86400" to 86_400L,
            "86401" to 86_400L,
            Long.MAX_VALUE.toString() to 86_400L,
            Long.MIN_VALUE.toString() to 5L,
        )
        for ((w, expected) in waits) {
            val body = waitSample.replace(":30}", ":$w}")
            assertEquals(w, SendResult.RetryLater("http_429", expected), TelegramResponseParser.parse(429, body, null))
        }
        // Beyond Long, NaN, Infinity, leading zeros: no JSON, so the header's wait (or none).
        for (w in listOf("9223372036854775808", "-9223372036854775809", "1e999", "NaN", "Infinity", "030", "+30")) {
            val body = waitSample.replace(":30}", ":$w}")
            assertEquals(w, SendResult.RetryLater("http_429", 60), TelegramResponseParser.parse(429, body, "60"))
            assertEquals(w, SendResult.RetryLater("http_429", null), TelegramResponseParser.parse(429, body, null))
        }
        // The header alone: a whole number of seconds, else none (429) or refused for good (413).
        val headerWaits = mapOf(
            "0" to 5L, " 30 " to 30L, "-0" to 5L, "+30" to 30L, "86401" to 86_400L,
            Long.MAX_VALUE.toString() to 86_400L, "9223372036854775808" to null, "1e3" to null, "30.0" to null,
            "" to null, " " to null, "NaN" to null, "Infinity" to null, "\u0000" to null,
            "Wed, 21 Oct 2026 07:28:00 GMT" to null, "3".repeat(10_000) to null,
        )
        for ((h, expected) in headerWaits) {
            assertEquals(h, SendResult.RetryLater("http_429", expected), TelegramResponseParser.parse(429, null, h))
            val tooLarge = expected?.let { SendResult.RetryLater("http_413", it) } ?: SendResult.Rejected("http_413")
            assertEquals(h, tooLarge, TelegramResponseParser.parse(413, null, h))
        }
        assertEquals(
            SendResult.Rejected("http_413"),
            TelegramResponseParser.parse(413, null, Long.MIN_VALUE.toString()),
        )
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val extra =
            chatSample.replace("{\"ok\":false,", "{\"zz\":{\"a\":[1,{\"b\":null}]},\"ok\":false,\"retry\":1,")
        assertEquals(SendResult.SetupNeeded("chat_not_found"), TelegramResponseParser.parse(400, extra, null))
        assertEquals(SendResult.Ok, TelegramResponseParser.parse(200, "{\"ok\":true,\"x\":\"\\u0000\"}", null))
    }

    @Test
    fun seededRandomBytesTextAndMutations() {
        val structure = samples.joinToString("") + "{{{\"\"\"::,,,}}}[]0123456789-+.eE\\u"
        for (i in 0 until RANDOM_INPUTS) {
            val rnd = Robustness.random(i)
            val input = when (i % 3) {
                0 -> Robustness.randomBytes(rnd, 256)
                1 -> Robustness.randomText(rnd, 256, structure)
                else -> Robustness.mutate(rnd, samples[rnd.nextInt(samples.size)].toByteArray(Charsets.UTF_8))
            }
            check(input) { "seed ${Robustness.BASE_SEED}+$i ${Robustness.describe(input)}" }
        }
        if (calls == 0) fail("nothing checked")
    }

    private object NONE

    private companion object {
        const val RANDOM_INPUTS = 3_000
    }
}
