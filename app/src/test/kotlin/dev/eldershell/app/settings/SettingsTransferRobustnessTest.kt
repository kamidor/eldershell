package dev.eldershell.app.settings

import dev.eldershell.app.Robustness
import dev.eldershell.app.Robustness.BOM
import dev.eldershell.app.Robustness.LINE_SEPARATOR
import dev.eldershell.app.Robustness.NBSP
import dev.eldershell.app.policy.Restrictions
import dev.eldershell.app.settings.SettingsTransfer.Parsed
import dev.eldershell.app.settings.SettingsTransfer.Refusal
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * The settings file is picked by the caretaker and may be anything. Whatever the bytes, [SettingsTransfer.parse]
 * returns: a structurally broken file is refused as a whole, and the import (as `HomeActivity` and the admin backend
 * run it: [DeviceSettingsStore.replace] only for [Parsed.Ok]) then writes nothing. A well-formed file with unusable
 * values imports with those values made safe and listed in [Parsed.Ok.adjusted]; keys this version does not know are
 * listed and not applied (the documented behaviour, see [SettingsTransfer]).
 */
class SettingsTransferRobustnessTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val current = DeviceSettings.DEFAULTS.copy(minRingPercent = 80, lowBatteryPercent = 30)

    private val exported = DeviceSettings.DEFAULTS.copy(
        minRingPercent = 40,
        minNotificationPercent = 90,
        confirmBeforeCall = false,
        uninstallBlockedAdded = setOf("com.example.a", "com.example.b"),
        unmanagedRestrictions = setOf(Restrictions.FACTORY_RESET),
        callVolumeTargetPercent = 90,
        callVolumeFloorPercent = 70,
        lowBatteryPercent = 15,
        returnHomeAfterCall = false,
        fontScalePercent = 130,
    )

    private val sample = SettingsTransfer.exportText(exported, "1.0 (1)", newerVersion = 99, unknownKeys = listOf("z"))
        .toByteArray(Charsets.UTF_8)

    private val header = SettingsTransfer.HEADER + ", app x, schema 1"
    private val version = "${SettingsCodec.KEY_VERSION}=${SettingsCodec.SCHEMA_VERSION}"
    private val knownKeys =
        SettingsCodec.allValues(DeviceSettings.DEFAULTS).keys.filter { it != SettingsCodec.KEY_VERSION }

    private var accepted = 0
    private var refused = 0

    /**
     * Parses [bytes] and runs the import against a store holding [current]; fails on anything the contract does not
     * allow. Returns the parse result.
     */
    private fun check(bytes: ByteArray?, what: () -> String): Parsed = Robustness.expect(what) {
        val copy = bytes?.copyOf()
        val parsed = SettingsTransfer.parse(bytes)
        copy?.let { assertArrayEquals("input changed", it, bytes) }
        assertEquals("not deterministic", parsed, SettingsTransfer.parse(bytes))
        when (parsed) {
            is Parsed.Refused -> {
                refused++
                // NOT_TEXT also stands for an exception caught at the boundary: only for bytes that really are not text.
                if (parsed.reason == Refusal.NOT_TEXT) assertTrue("refused as not text", !isText(bytes))
            }
            is Parsed.Ok -> {
                accepted++
                assertValid(parsed)
            }
        }
        assertImport(parsed)
        parsed
    }

    private fun check(text: String, what: () -> String = { Robustness.describe(text) }) =
        check(text.toByteArray(Charsets.UTF_8), what)

    /** Strict UTF-8 without control characters other than tab and line breaks, within the size limit. */
    private fun isText(bytes: ByteArray?): Boolean {
        if (bytes == null) return false
        if (bytes.size > SettingsTransfer.MAX_BYTES) return true
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: Exception) {
            return false
        }
        return text.none { (it < ' ' && it != '\n' && it != '\r' && it != '\t') || it == '\u007f' }
    }

    private fun assertValid(p: Parsed.Ok) {
        assertTrue(p.fileVersion in 1..SettingsCodec.SCHEMA_VERSION)
        // Only safe values: what the store would make of them is what the file gave.
        assertEquals(SettingsCodec.sanitize(p.settings), p.settings)
        assertTrue(p.unknownKeys.none { SettingsCodec.isKnownKey(it) || it == SettingsCodec.KEY_VERSION })
        assertEquals(p.unknownKeys.sorted(), p.unknownKeys)
        assertEquals(p.adjusted.sortedBy { it.key }, p.adjusted)
        assertTrue(p.adjusted.all { SettingsCodec.isKnownKey(it.key) })
        val used = SettingsCodec.allValues(p.settings)
        assertTrue(p.adjusted.all { used[it.key] == it.used && it.used != it.inFile.trim() })
    }

    /** The import as the app runs it: replace only for [Parsed.Ok], against the settings the confirmation showed. */
    private fun assertImport(parsed: Parsed) {
        val initial =
            SettingsCodec.encode(current) + (SettingsCodec.KEY_VERSION to SettingsCodec.SCHEMA_VERSION.toString())
        val file = FakeSettingsFile(initial)
        val store = DeviceSettingsStore(file, unreadableEvent = { _, _ -> }, changedEvent = { _, _ -> })
        val shown = store.current()
        if (parsed is Parsed.Ok) {
            assertEquals(DeviceSettingsStore.ReplaceResult.DONE, store.replace("import", shown, parsed.settings))
            assertEquals(parsed.settings, store.current())
            assertEquals(parsed.settings, DeviceSettingsStore(FakeSettingsFile(file.disk)).current())
            assertTrue(parsed.unknownKeys.none { it in file.disk })
        } else {
            assertEquals(0, file.writes)
            assertEquals(initial, file.disk)
            assertEquals(current, store.current())
        }
    }

    private fun refusal(text: String) = (check(text) as Parsed.Refused).reason

    private fun ok(text: String) = check(text) as Parsed.Ok

    @Test
    fun theSampleImports() {
        val p = check(sample) { "sample" } as Parsed.Ok
        assertEquals(SettingsCodec.sanitize(exported), p.settings)
        assertEquals(emptyList<SettingsTransfer.Adjusted>(), p.adjusted)
    }

    @Test
    fun emptyWhitespaceNulBomAndLineEnds() {
        assertEquals(Refusal.NOT_TEXT, (check(null) { "null" } as Parsed.Refused).reason)
        for (text in listOf("", " ", "\n", "\r\n\r\n", "\t \n ", "$BOM", "${BOM}${BOM}$header\n$version\n")) {
            assertEquals(Robustness.describe(text), Refusal.NOT_SETTINGS, refusal(text))
        }
        val notText =
            listOf("\u0000", "$header\n$version\n\u0000", "$header\n\u000B$version", "$header\n$version\u007f")
        for (text in notText) {
            assertEquals(Robustness.describe(text), Refusal.NOT_TEXT, refusal(text))
        }
        // A byte order mark in front, any line ends, blank lines, comments and spaces around keys are fine.
        val good = "${BOM}\r\n$header\r\n\r\n# c\r\n  ${SettingsCodec.KEY_MIN_RING} = 50 \r\n\t$version\r"
        assertEquals(50, ok(good).settings.minRingPercent)
        // A byte order mark elsewhere is no key.
        assertEquals(Refusal.MALFORMED_LINE, refusal("$header\n${BOM}$version\n"))
        // Invalid UTF-8: a cut sequence, an overlong NUL, a lone surrogate (CESU), a code point beyond U+10FFFF.
        val bad = listOf(
            byteArrayOf(0xC3.toByte()),
            byteArrayOf(0xC0.toByte(), 0x80.toByte()),
            byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),
            byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()),
            byteArrayOf(0xFF.toByte()),
        )
        for (b in bad) {
            val bytes = "$header\n$version\n# ".toByteArray(Charsets.UTF_8) + b + "\n".toByteArray(Charsets.UTF_8)
            assertEquals(Robustness.describe(bytes), Parsed.Refused(Refusal.NOT_TEXT), check(bytes) { "bad utf-8" })
        }
        // A lone surrogate in a Kotlin string becomes '?' in UTF-8: no key, no value of a known key.
        check("$header\n$version\n${SettingsCodec.KEY_MIN_RING}=5\uD800\n")
    }

    @Test
    fun truncatedAtEveryByte() {
        var n = 0
        // The format has no end marker: a cut after the version's first digit can import (the keys after the cut
        // take their defaults, a cut value is read as it is); every cut before it is refused.
        val versionValue = String(sample, Charsets.UTF_8).indexOf("${SettingsCodec.KEY_VERSION}=") +
            SettingsCodec.KEY_VERSION.length + 1
        for (cut in Robustness.truncations(sample)) {
            n++
            val p = check(cut) { "cut at ${cut.size}" }
            if (cut.size <= versionValue) assertTrue("cut at ${cut.size}", p is Parsed.Refused)
        }
        assertEquals(sample.size, n)
        assertTrue("$refused refused", refused > 0)
    }

    @Test
    fun everyByteChanged() {
        var n = 0
        for (changed in Robustness.byteChanges(sample)) {
            n++
            check(changed) { "changed #$n ${Robustness.describe(changed)}" }
        }
        assertTrue("$n", n > sample.size * 10)
        assertTrue("$accepted accepted", accepted > 0)
        assertTrue("$refused refused", refused > 0)
    }

    /** The segment-by-segment check accepts exactly what the one-pattern form did, and no length overflows a stack. */
    @Test
    fun packageNamesAreCheckedWithoutDeepRecursion() {
        val old = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
        val samples = listOf(
            "", ".", "a", "a.", ".a", "a.b", "a..b", "a.b.", "A.b_1.C9", "1a.b", "a.1b", "a._b", "a.b c", "a.b\n",
            "a.b\r\n", "\na.b", "a-b.c", "a.b.c.d.e", "ä.b", "a.b\u0000", "com.example.app", "a,b.c", " a.b", "a.b ",
        )
        for (sample in samples) {
            assertEquals("package name '$sample'", old.matches(sample), SettingsCodec.isPackageName(sample))
        }
        assertTrue(SettingsCodec.isPackageName("a.".repeat(200_000) + "a"))
        assertTrue(!SettingsCodec.isPackageName("a.".repeat(200_000)))
    }

    @Test
    fun sizeAndLengthLimits() {
        val big = "$header\n$version\n" + "#".repeat(SettingsTransfer.MAX_BYTES)
        assertEquals(Refusal.TOO_LARGE, refusal(big))
        val atLimit = "$header\n$version\n#".let { it + "x".repeat(SettingsTransfer.MAX_BYTES - it.length) }
        assertEquals(SettingsTransfer.MAX_BYTES, atLimit.length)
        ok(atLimit)
        // Multi-byte characters count as bytes.
        assertEquals(Refusal.TOO_LARGE, refusal("$header\n$version\n#" + "ä".repeat(SettingsTransfer.MAX_BYTES / 2)))
        // Long keys and values.
        assertEquals(Refusal.MALFORMED_LINE, refusal("$header\n$version\n" + "a".repeat(101) + "=1\n"))
        ok("$header\n$version\n" + "a".repeat(100) + "=1\n")
        assertEquals(Refusal.MALFORMED_LINE, refusal("$header\n$version\nx=" + "1".repeat(4_001) + "\n"))
        for (key in knownKeys) {
            check("$header\n$version\n$key=" + "9".repeat(4_000) + "\n") { "long $key" }
        }
        // Many lines and a huge package list stay within the size limit and are read.
        val lines = List(1_500) { "k$it=$it" }.joinToString("\n")
        assertEquals(1_500, ok("$header\n$version\n$lines\n").unknownKeys.size)
        val packages = List(300) { "com.p$it" }.joinToString(",")
        val p = ok("$header\n$version\n${SettingsCodec.KEY_UNINSTALL_ADD}=${packages.take(4_000)}\n")
        assertTrue(p.settings.uninstallBlockedAdded.isNotEmpty())
        val blankLines =
            "$header\n" + "\n".repeat(SettingsTransfer.MAX_BYTES - header.length - version.length - 2) + version
        ok(blankLines)
        // A package name of 2,000 segments, as long as a value may be: read without trouble, every time.
        val longName = "a.".repeat(1_999) + "a"
        for (key in listOf(SettingsCodec.KEY_UNINSTALL_ADD, SettingsCodec.KEY_UNINSTALL_REMOVE)) {
            repeat(50) {
                val p = ok("$header\n$version\n$key=$longName\n")
                val packages = if (key == SettingsCodec.KEY_UNINSTALL_ADD) {
                    p.settings.uninstallBlockedAdded
                } else {
                    p.settings.uninstallBlockedRemoved
                }
                assertEquals(setOf(longName), packages)
            }
        }
    }

    @Test
    fun duplicateKeysAreRefused() {
        for (key in knownKeys + SettingsCodec.KEY_VERSION + "unknown.key") {
            val text = "$header\n$version\n$key=1\n$key=1\n"
            assertEquals(key, Parsed.Refused(Refusal.DUPLICATE_KEY, key), check(text))
        }
        // Even after a valid file: nothing of it is applied.
        val text = String(sample, Charsets.UTF_8) + "${SettingsCodec.KEY_MIN_RING}=90\n"
        assertEquals(Parsed.Refused(Refusal.DUPLICATE_KEY, SettingsCodec.KEY_MIN_RING), check(text))
    }

    @Test
    fun wrongValuesForEveryKnownKey() {
        val values = listOf(
            "", " ", "true", "false", "TRUE", "yes", "1", "0", "-1", "30", "50", "100", "101", "2147483647",
            "2147483648", "-2147483648", "-2147483649", "9223372036854775807", "9223372036854775808", "1e2", "50.0",
            "NaN", "Infinity", "-Infinity", "050", "+50", "0x32", "٥٠", "５０", "5 0",
            "stable", "beta", "off", "BETA", "com.example.a", "com.example.a,,com.example.a", "a..b", ",", "=",
            "x=y", "#", "\t", "$NBSP", "${LINE_SEPARATOR}", "$BOM",
        )
        var n = 0
        for (key in knownKeys) {
            for (v in values) {
                n++
                val p = check("$header\n$version\n$key=$v\n") { "$key=$v" }
                if (p !is Parsed.Ok) continue
                // A value the import does not take as written is listed, with what it takes instead.
                val used = SettingsCodec.allValues(p.settings).getValue(key)
                val listed = p.adjusted.singleOrNull { it.key == key }
                if (key == SettingsCodec.KEY_UNINSTALL_ADD || key == SettingsCodec.KEY_UNINSTALL_REMOVE) continue
                if (listed == null) {
                    assertEquals("$key=$v", v.trim(), used)
                } else {
                    assertEquals("$key=$v", used, listed.used)
                }
            }
        }
        assertTrue(n > 500)
    }

    @Test
    fun schemaVersionsAtTheLimits() {
        val newer = SettingsCodec.SCHEMA_VERSION + 1
        val cases = mapOf(
            "0" to Refusal.NO_VERSION, "-1" to Refusal.NO_VERSION, "" to Refusal.NO_VERSION,
            "1.0" to Refusal.NO_VERSION, "1e0" to Refusal.NO_VERSION, "NaN" to Refusal.NO_VERSION,
            "9223372036854775808" to Refusal.NO_VERSION, "-9223372036854775809" to Refusal.NO_VERSION,
            "$newer" to Refusal.NEWER_SCHEMA, "9223372036854775807" to Refusal.NEWER_SCHEMA,
        )
        for ((v, reason) in cases) {
            val text = "$header\n${SettingsCodec.KEY_VERSION}=$v\n${SettingsCodec.KEY_MIN_RING}=90\n"
            assertEquals(v, reason, refusal(text))
        }
        for (v in listOf("1", " 1 ", "01", "+1", "${SettingsCodec.SCHEMA_VERSION}")) {
            val p = ok("$header\n${SettingsCodec.KEY_VERSION}=$v\n${SettingsCodec.KEY_MIN_RING}=90\n")
            assertEquals(v, 90, p.settings.minRingPercent)
        }
    }

    @Test
    fun malformedLinesRefuseTheWholeFile() {
        val body = String(sample, Charsets.UTF_8)
        for (line in listOf("just words", "=1", " = ", "Key=1", "key name=1", "kä=1", "k-1=1", "[section]", "k:1")) {
            // Anywhere in an otherwise valid file: refused, so nothing of the file is applied.
            assertEquals(line, Refusal.MALFORMED_LINE, refusal("$body$line\n"))
            val lines = body.lines()
            val middle = (lines.take(3) + line + lines.drop(3)).joinToString("\n")
            assertEquals(line, Refusal.MALFORMED_LINE, refusal(middle))
        }
    }

    @Test
    fun seededRandomBytesTextAndMutations() {
        val structure = String(sample, Charsets.UTF_8) + "\n\n\r===##..,,0123456789-+abcdefghijklmnopqrstuvwxyz_"
        val prefix = "$header\n".toByteArray(Charsets.UTF_8)
        for (i in 0 until RANDOM_INPUTS) {
            val rnd = Robustness.random(i)
            val input = when (i % 4) {
                0 -> Robustness.randomBytes(rnd, 512)
                1 -> prefix + Robustness.randomText(rnd, 512, structure)
                2 -> Robustness.randomText(rnd, 512, structure)
                else -> Robustness.mutate(rnd, sample)
            }
            check(input) { "seed ${Robustness.BASE_SEED}+$i ${Robustness.describe(input)}" }
        }
        assertTrue("$accepted accepted", accepted > 0)
    }

    private companion object {
        const val RANDOM_INPUTS = 4_000
    }
}
