package dev.eldershell.app.update

import dev.eldershell.app.Robustness
import dev.eldershell.app.Robustness.BOM
import dev.eldershell.app.Robustness.NBSP
import dev.eldershell.app.net.JsonException
import dev.eldershell.app.net.MiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/**
 * The release list comes from the network: whatever it holds, [ReleaseJson.parse] returns usable releases only or
 * throws [JsonException] (the only exception the updater catches), within the limits of [MiniJson]. The bytes are
 * decoded as `UpdateHttp` does (`String(bytes, UTF_8)`, malformed input becomes U+FFFD).
 */
class ReleaseJsonRobustnessTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val sha = "ab".repeat(32)

    private val sample = (
        """[{"url":"https://api.github.com/x","tag_name":"v0.3.0","draft":false,"prerelease":false,""" +
            """"published_at":"2026-12-01T10:00:00Z","body":"Notes \u00e4\n","assets":[""" +
            """{"id":10,"name":"eldershell-3.apk","size":1000,"state":"uploaded","digest":"sha256:$sha"},""" +
            """{"id":11,"name":"eldershell-3.apk.sha256","size":80,"state":"uploaded","digest":null}]},""" +
            """{"tag_name":"v0.4.0-beta","draft":false,"prerelease":true,"published_at":"2026-12-02T10:00:00.5Z",""" +
            """"assets":[{"id":20,"name":"eldershell-4.apk","size":2000,"state":"uploaded"}]}]"""
        ).toByteArray(Charsets.UTF_8)

    private var accepted = 0
    private var refused = 0

    /** Parses [text]; fails on anything but a valid [ParsedReleases] or a [JsonException]. */
    private fun check(text: String, what: () -> String): ParsedReleases? = Robustness.expect(what) {
        val result = try {
            ReleaseJson.parse(text)
        } catch (e: JsonException) {
            refused++
            return@expect null
        }
        accepted++
        assertValid(result)
        result
    }

    private fun check(bytes: ByteArray, what: () -> String) = check(String(bytes, Charsets.UTF_8), what)

    private fun assertValid(p: ParsedReleases) {
        assertTrue(p.releases.size <= ReleaseJson.MAX_RELEASES)
        assertEquals(p.releases.size, p.releases.map { it.versionCode }.distinct().size)
        for (r in p.releases) {
            assertTrue(r.versionCode > 0)
            assertEquals(ReleaseJson.apkName(r.versionCode), r.apk.name)
            assertTrue(r.apk.id > 0)
            assertTrue(r.apk.size in 1..ReleaseJson.MAX_APK_BYTES)
            assertTrue(r.apk.sha256 == null || Regex("^[0-9a-f]{64}$").matches(r.apk.sha256))
            assertTrue(r.tag == "?" || Regex("^[A-Za-z0-9._+-]{1,40}$").matches(r.tag))
            r.checksum?.let {
                assertTrue(it.id > 0)
                assertEquals(r.apk.name + ".sha256", it.name)
                assertTrue(it.size in 1..ReleaseJson.MAX_CHECKSUM_BYTES)
            }
        }
        assertTrue(p.skipped.values.all { it > 0 })
        // What is kept for a "not modified" answer reads back as the same releases.
        assertEquals(p.releases, ReleaseListCodec.decode(ReleaseListCodec.encode(p.releases)))
    }

    private fun refused(text: String) = try {
        ReleaseJson.parse(text)
        fail("accepted: ${Robustness.describe(text)}")
    } catch (e: JsonException) {
        // expected
    }

    @Test
    fun theSampleIsUsable() {
        val p = check(sample) { "sample" }!!
        assertEquals(listOf(3, 4), p.releases.map { it.versionCode })
    }

    @Test
    fun emptyWhitespaceAndOddEncodings() {
        for (text in listOf(
            "", " ", "\n\r\t ", "\u000B", NBSP, BOM, "$BOM[]", "\u0000", "[\u0000]", "\"\\u0000\"",
            "[\"\\u0000\"]", "\uD800", "[\"\uD800\"]", "[\"\\uD800\"]", "[\"\uDC00\uD800\"]", "\uFFFD",
            "[]\r\n", "\r\n[\r\n]\r\n", "[]\u0000", "null", "true", "0", "\"\"", "{}",
        )) {
            check(text) { Robustness.describe(text) }
        }
        assertEquals(ParsedReleases(emptyList(), emptyMap()), ReleaseJson.parse(" [ ] \r\n"))
        // A byte order mark is not JSON; invalid UTF-8 becomes U+FFFD, which is not JSON either.
        refused("$BOM[]")
        for (bytes in listOf(byteArrayOf(0xC3.toByte()), byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()))) {
            check(bytes) { Robustness.describe(bytes) }
            refused(String(bytes, Charsets.UTF_8))
        }
        // Inside a string: a lone surrogate and U+FFFD are text, a raw control character is refused.
        val odd = String(sample, Charsets.UTF_8).replace("Notes", "\uD800\u0000\\u0000\uFFFD")
        check(odd) { "odd body" }
    }

    @Test
    fun truncatedAtEveryByte() {
        var n = 0
        for (cut in Robustness.truncations(sample)) {
            n++
            // A list cut short is never read as a shorter list.
            Robustness.expect({ "cut at ${cut.size}" }) { refused(String(cut, Charsets.UTF_8)) }
        }
        assertEquals(sample.size, n)
    }

    @Test
    fun everyByteChanged() {
        var n = 0
        for (changed in Robustness.byteChanges(sample)) {
            n++
            check(changed) { "changed #$n ${Robustness.describe(changed)}" }
        }
        assertTrue(n > sample.size * 10)
        assertTrue("$accepted accepted", accepted > 0)
        assertTrue("$refused refused", refused > 0)
    }

    @Test
    fun deepNestingIsRefusedWithoutStackOverflow() {
        for (depth in listOf(MiniJson.Limits().maxDepth + 2, 1_000, 100_000)) {
            refused("[".repeat(depth) + "]".repeat(depth))
            refused("[" + "{\"a\":".repeat(depth) + "1" + "}".repeat(depth) + "]")
            refused("[".repeat(depth))
        }
        // Unknown fields may nest as deep as the limit allows.
        val nested = "[".repeat(20) + "]".repeat(20)
        val text = String(sample, Charsets.UTF_8).replace("\"body\":\"Notes", "\"x\":$nested,\"body\":\"Notes")
        assertEquals(2, check(text) { "nested extra" }!!.releases.size)
    }

    @Test
    fun longStringsKeysNumbersAndHugeArrays() {
        val limits = MiniJson.Limits()
        val long = "a".repeat(limits.maxStringChars + 1)
        refused("[\"$long\"]")
        refused("[{\"$long\":1}]")
        refused("[" + "1".repeat(10_000) + "]")
        refused("[" + "1".repeat(limits.maxChars + 1) + "]")
        refused("[" + " ".repeat(limits.maxChars) + "]")
        refused("[" + "0,".repeat(limits.maxValues) + "0]")
        // Within the limits: read, and only the first MAX_RELEASES releases are looked at.
        val atLimit = "a".repeat(limits.maxStringChars)
        check("[{\"tag_name\":\"$atLimit\"}]") { "string at limit" }
        val many = check("[" + List(50_000) { "0" }.joinToString(",") + "]") { "many" }!!
        assertEquals(ReleaseJson.MAX_RELEASES, many.skipped["not_object"])
        assertEquals(50_000 - ReleaseJson.MAX_RELEASES, many.skipped["over_limit"])
        // A release with very many assets, and many keys in one object.
        val assets = List(10_000) { """{"id":${it + 1},"name":"x$it","size":1,"state":"uploaded"}""" }
        val text =
            String(sample, Charsets.UTF_8).replaceFirst("\"assets\":[", "\"assets\":[${assets.joinToString(",")},")
        assertEquals(2, check(text) { "many assets" }!!.releases.size)
        val keys = List(50_000) { "\"k$it\":$it" }.joinToString(",")
        check("[{$keys}]") { "many keys" }
        // A value as long as allowed in each string field of the first release: only that release is affected.
        val first = String(sample, Charsets.UTF_8)
        val fill = limits.maxStringChars - 30
        val longValues = mapOf(
            "\"v0.3.0\"" to "\"v" + "1".repeat(fill) + "\"",
            "\"2026-12-01T10:00:00Z\"" to "\"2026-12-01T10:00:00." + "1".repeat(fill) + "Z\"",
            "\"eldershell-3.apk\"" to "\"eldershell-" + "9".repeat(fill) + ".apk\"",
            "\"uploaded\"" to "\"" + "u".repeat(fill) + "\"",
            "\"sha256:$sha\"" to "\"sha256:" + "a".repeat(fill) + "\"",
        )
        for ((value, long) in longValues) {
            val p = check(first.replaceFirst(value, long)) { "long $value" }!!
            val expected = if (value == "\"v0.3.0\"") listOf(3, 4) else listOf(4)
            assertEquals(value, expected, p.releases.map { it.versionCode })
        }
    }

    @Test
    fun duplicateKeysAreRefused() {
        val text = String(sample, Charsets.UTF_8)
        for (key in listOf("tag_name", "draft", "prerelease", "published_at", "assets", "id", "name", "size")) {
            val dup = text.replaceFirst("\"$key\":", "\"$key\":1,\"$key\":")
            Robustness.expect({ key }) { refused(dup) }
        }
    }

    @Test
    fun wrongTypesForEveryKnownField() {
        val text = String(sample, Charsets.UTF_8)
        val wrong = listOf(
            "null", "true", "false", "0", "-1", "1.5", "1e3", "\"\"", "\"x\"", "[]", "{}", "[1]", "{\"a\":1}",
            Long.MAX_VALUE.toString(), Long.MIN_VALUE.toString(), "\"9999999999\"", "\"eldershell-3.apk\"",
        )
        var n = 0
        for (field in listOf(
            "tag_name", "draft", "prerelease", "published_at", "assets", "id", "name", "size", "state", "digest",
        )) {
            val value = Regex("\"$field\":(\"[^\"]*\"|\\[[^\\]]*]|[^,}\\]]*)")
            for (w in wrong) {
                val changed = value.replace(text) { "\"$field\":$w" }
                n++
                check(changed) { "$field=$w" }
            }
        }
        // The id must be a positive Long, the size within the APK limit.
        for (id in listOf("0", "-10", "10.0", "1e1", "\"10\"")) {
            val p = check(text.replaceFirst("\"id\":10,", "\"id\":$id,")) { "id $id" }!!
            assertEquals(id, listOf(4), p.releases.map { it.versionCode })
        }
        assertTrue(n >= 170)
    }

    @Test
    fun numbersAtAndBeyondTheLimits() {
        val text = String(sample, Charsets.UTF_8)
        val sizes = mapOf(
            "9223372036854775807" to false,
            "9223372036854775808" to null,
            "-9223372036854775808" to false,
            "-9223372036854775809" to null,
            "99999999999999999999999999" to null,
            "${ReleaseJson.MAX_APK_BYTES}" to true,
            "${ReleaseJson.MAX_APK_BYTES + 1}" to false,
            "1.7976931348623157e308" to false,
            "1e309" to null,
            "-1e309" to null,
            "4.9e-324" to false,
            "1e-400" to false,
            "1000.0" to false,
            "1E3" to false,
            "0" to false,
            "-0" to false,
            "01000" to null,
            "+1000" to null,
            ".5" to null,
            "1." to null,
            "1e" to null,
            "0x10" to null,
            "NaN" to null,
            "Infinity" to null,
            "-Infinity" to null,
            "1" + "0".repeat(39) to null,
        )
        // true: the release is used; false: it is skipped; null: the whole list is refused.
        for ((size, used) in sizes) {
            val changed = text.replaceFirst("\"size\":1000,", "\"size\":$size,")
            val p = check(changed) { "size $size" }
            when (used) {
                null -> assertEquals(size, null, p)
                true -> assertEquals(size, listOf(3, 4), p!!.releases.map { it.versionCode })
                false -> assertEquals(size, listOf(4), p!!.releases.map { it.versionCode })
            }
        }
        // A version code beyond Int is no APK name (nine digits at most).
        for (code in listOf("999999999", "2147483647", "2147483648", "9999999999", "0", "03")) {
            val p = check(text.replace("eldershell-3.apk", "eldershell-$code.apk")) { "code $code" }!!
            val expected = if (code == "999999999") listOf(4, 999_999_999) else listOf(4)
            assertEquals(code, expected, p.releases.map { it.versionCode }.sorted())
        }
        // Times beyond what the selection can add a delay to are not read.
        for (time in listOf("+292278994-01-01T00:00:00Z", "2026-13-01T00:00:00Z", "2026-02-30T00:00:00Z", "")) {
            val p = check(text.replaceFirst("2026-12-01T10:00:00Z", time)) { "time $time" }!!
            assertEquals(time, listOf(4), p.releases.map { it.versionCode })
        }
    }

    @Test
    fun unknownFieldsAndLineBreaksAreFine() {
        val text = String(sample, Charsets.UTF_8)
        val extra = text.replace("\"draft\":", "\"zz\":{\"a\":[1,{\"b\":null}],\"c\":\"\\u0000\"},\"draft\":")
        assertEquals(listOf(3, 4), check(extra) { "extra" }!!.releases.map { it.versionCode })
        val crlf = text.replace(",", ",\r\n").replace("{", "{\r\n  ")
        assertEquals(listOf(3, 4), check(crlf) { "crlf" }!!.releases.map { it.versionCode })
    }

    @Test
    fun seededRandomBytesTextAndMutations() {
        val structure = String(sample, Charsets.UTF_8) + "[[[{{{\"\"\"::,,,]]]}}}0123456789-+.eE\\u"
        for (i in 0 until RANDOM_INPUTS) {
            val rnd = Robustness.random(i)
            val input = when (i % 3) {
                0 -> Robustness.randomBytes(rnd, 512)
                1 -> Robustness.randomText(rnd, 512, structure)
                else -> Robustness.mutate(rnd, sample)
            }
            check(input) { "seed ${Robustness.BASE_SEED}+$i ${Robustness.describe(input)}" }
        }
        assertTrue("$accepted accepted", accepted > 0)
    }

    private companion object {
        const val RANDOM_INPUTS = 6_000
    }
}
