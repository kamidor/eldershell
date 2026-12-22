package dev.eldershell.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * The release data that must agree: the newest CHANGELOG.md entry ("## <versionName> (<versionCode>) - <date>") and
 * appVersionName / appVersionCode in app/build.gradle.kts, which scripts/release.sh and the updater rely on. Part of
 * `./gradlew check`. A version raise therefore needs its CHANGELOG.md entry in the same change.
 */
class ReleaseConsistencyTest {
    data class Entry(val name: String, val code: Int, val date: String)

    @Test
    fun theNewestChangelogEntryIsTheBuiltVersion() {
        val (name, code) = builtVersion(read("build.gradle.kts"))
        val entries = changelogEntries(read("../CHANGELOG.md"))
        assertTrue("CHANGELOG.md has no version entry", entries.isNotEmpty())
        assertEquals(
            "the newest CHANGELOG.md entry must be '## $name ($code) - <date>' (appVersionName, appVersionCode)",
            Entry(name, code, entries.first().date),
            entries.first(),
        )
    }

    @Test
    fun theChangelogListsEveryVersionOnceNewestFirstWithARealDate() {
        val entries = changelogEntries(read("../CHANGELOG.md"))
        assertEquals(entries.map { it.code }.sortedDescending(), entries.map { it.code })
        assertEquals("a version code is listed twice", entries.size, entries.map { it.code }.toSet().size)
        assertEquals("a version name is listed twice", entries.size, entries.map { it.name }.toSet().size)
        entries.forEach { LocalDate.parse(it.date) }
    }

    @Test
    fun theBuildFileParserReadsTheTwoValues() {
        val text = "val other = 1\nval appVersionCode = 12\nval appVersionName = \"1.2.3-beta\"\n"
        assertEquals("1.2.3-beta" to 12, builtVersion(text))
    }

    @Test
    fun theChangelogParserReadsHeadingsOnly() {
        val text = "# Changelog\n\n## 0.3.0 (8) - 2027-01-02\n\n- text ## 1.0 (9) - 2027-01-03\n## Unreleased\n" +
            "## 0.2.0 (2) - 2026-12-20\n"
        assertEquals(listOf(Entry("0.3.0", 8, "2027-01-02"), Entry("0.2.0", 2, "2026-12-20")), changelogEntries(text))
        // A heading that starts like a version but is malformed is an error, not a missing entry.
        assertThrows(AssertionError::class.java) { changelogEntries("## 0.3.0 (8)\n") }
        assertThrows(AssertionError::class.java) { changelogEntries("## 0.3.0 (8) - TBD\n## 0.2.0 (2) - 2026-12-20\n") }
    }

    private fun builtVersion(gradle: String): Pair<String, Int> {
        val code = Regex("""^val appVersionCode = (\d+)$""", RegexOption.MULTILINE).find(gradle)
        val name = Regex("""^val appVersionName = "([0-9A-Za-z._-]+)"$""", RegexOption.MULTILINE).find(gradle)
        assertTrue("appVersionCode / appVersionName not found in app/build.gradle.kts", code != null && name != null)
        return name!!.groupValues[1] to code!!.groupValues[1].toInt()
    }

    /** Every heading that starts with a digit is a version heading and must have the exact format. */
    private fun changelogEntries(text: String): List<Entry> {
        val strict = Regex("""^(\S+) \((\d+)\) - (\d{4}-\d{2}-\d{2})$""")
        return Regex("""^## (\d.*)$""", RegexOption.MULTILINE).findAll(text).map {
            val match = strict.matchEntire(it.groupValues[1])
            assertNotNull("malformed CHANGELOG.md heading: ${it.value}", match)
            Entry(match!!.groupValues[1], match.groupValues[2].toInt(), match.groupValues[3])
        }.toList()
    }

    /** A file below the module directory: the working directory is the module (Gradle) or the repository root. */
    private fun read(path: String): String {
        val module = listOf(".", "app").map { File(it) }.first { File(it, "src/main").isDirectory }
        return File(module, path).readText()
    }
}
