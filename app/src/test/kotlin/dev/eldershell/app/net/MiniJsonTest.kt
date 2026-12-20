package dev.eldershell.app.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class MiniJsonTest {
    private fun refused(text: String, limits: MiniJson.Limits = MiniJson.Limits()): String {
        try {
            MiniJson.parse(text, limits)
        } catch (e: JsonException) {
            return e.message.orEmpty()
        }
        fail("accepted: ${text.take(60)}")
        return ""
    }

    @Test
    fun readsEveryKind() {
        val v = MiniJson.parse(
            """ { "a": [1, -2, 3.5, 1e3, true, false, null, "x\"\\\/\b\f\n\r\t\u00e4"], "b": {}, "c": [] } """,
        )
        val m = v as Map<*, *>
        assertEquals(listOf(1L, -2L, 3.5, 1000.0, true, false, JsonNull, "x\"\\/\b\u000C\n\r\tä"), m["a"])
        assertEquals(emptyMap<String, Any>(), m["b"])
        assertEquals(emptyList<Any>(), m["c"])
        assertEquals(listOf("a", "b", "c"), m.keys.toList())
        assertSame(JsonNull, MiniJson.parse("null"))
        assertEquals(0L, MiniJson.parse("0"))
        assertEquals(Long.MAX_VALUE, MiniJson.parse(Long.MAX_VALUE.toString()))
    }

    @Test
    fun refusesMalformed() {
        val cases = mapOf(
            "" to "truncated",
            "[" to "truncated",
            "[1,]" to "unexpected_char",
            "[1 2]" to "expected_comma",
            "{\"a\" 1}" to "expected_colon",
            "{a:1}" to "expected_key",
            "{\"a\":1,}" to "expected_key",
            "{\"a\":1 \"b\":2}" to "expected_comma",
            "\"abc" to "truncated",
            "\"a\u0001\"" to "control_char",
            "\"\\x\"" to "bad_escape",
            "\"\\u12\"" to "truncated",
            "\"\\u12\"  " to "bad_escape",
            "\"\\u12g4\"" to "bad_escape",
            "tru" to "bad_literal",
            "nul" to "bad_literal",
            "01" to "trailing",
            "-" to "unexpected_char",
            "1." to "bad_number",
            "1e" to "bad_number",
            ".5" to "unexpected_char",
            "+1" to "unexpected_char",
            "[1] x" to "trailing",
            "\uFEFF[]" to "unexpected_char",
            "NaN" to "unexpected_char",
            "{\"a\":1,\"a\":2}" to "duplicate_key",
            "99999999999999999999" to "number_range",
            "1e999" to "number_range",
            "1" + "0".repeat(45) to "number_too_long",
        )
        for ((text, reason) in cases) assertEquals(text.take(30), reason, refused(text))
    }

    @Test
    fun enforcesLimits() {
        assertEquals("too_deep", refused("[".repeat(100_000)))
        assertEquals("too_deep", refused("[".repeat(34) + "]".repeat(34)))
        MiniJson.parse("[".repeat(33) + "]".repeat(33))
        assertEquals("too_large", refused(" ".repeat(11), MiniJson.Limits(maxChars = 10)))
        assertEquals("string_too_long", refused("\"" + "a".repeat(11) + "\"", MiniJson.Limits(maxStringChars = 10)))
        assertEquals("too_many_values", refused("[1,2,3,4]", MiniJson.Limits(maxValues = 4)))
        MiniJson.parse("[1,2,3]", MiniJson.Limits(maxValues = 4))
    }
}
