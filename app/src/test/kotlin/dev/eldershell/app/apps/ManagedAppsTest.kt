package dev.eldershell.app.apps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ManagedAppsTest {
    private val a = ManagedApp("org.example.a", "Alpha")
    private val b = ManagedApp("org.example.b", "Beta")
    private val c = ManagedApp("org.example.c", "Gamma")

    @Test
    fun addAppendsAtEndAndKeepsExistingOrder() {
        val list = emptyList<ManagedApp>().withAdded(b).withAdded(a).withAdded(c)
        assertEquals(listOf(b, a, c), list)
    }

    @Test
    fun addingDuplicatePackageChangesNothing() {
        val list = listOf(a, b)
        assertSame(list, list.withAdded(ManagedApp("org.example.a", "Other label")))
    }

    @Test
    fun removeKeepsOrderOfTheRest() {
        assertEquals(listOf(a, c), listOf(a, b, c).without(b.packageName))
        assertEquals(listOf(a, b), listOf(a, b).without("org.example.unknown"))
    }

    @Test
    fun serialiseThenParseKeepsOrderAndLabels() {
        val list = listOf(c, a, b)
        assertEquals(list, parseManagedApps(serializeManagedApps(list)))
    }

    @Test
    fun labelsWithTabsAndNewlinesCannotBreakTheFormat() {
        val tricky = ManagedApp("org.example.t", "Zeile1\nZeile2\tTab\r")
        val parsed = parseManagedApps(serializeManagedApps(listOf(a, tricky, b)))
        assertEquals(listOf("org.example.a", "org.example.t", "org.example.b"), parsed.map { it.packageName })
        assertEquals("Zeile1 Zeile2 Tab", parsed[1].label)
    }

    @Test
    fun emptyAndNullGiveEmptyList() {
        assertEquals(emptyList<ManagedApp>(), parseManagedApps(null))
        assertEquals(emptyList<ManagedApp>(), parseManagedApps(""))
        assertEquals("", serializeManagedApps(emptyList()))
    }

    @Test
    fun garbageLinesAreSkipped() {
        val raw = "\n  \nnot a package\tx\n../../etc\tx\norg.example.a\tAlpha\n\t\u0000\norg.example.b\tBeta\n.bad.\tx"
        assertEquals(listOf(a, b), parseManagedApps(raw))
    }

    @Test
    fun duplicateLinesKeepTheFirst() {
        val raw = "org.example.a\tAlpha\norg.example.b\tBeta\norg.example.a\tZweitesLabel"
        assertEquals(listOf(a, b), parseManagedApps(raw))
    }

    @Test
    fun missingLabelFallsBackToPackageName() {
        assertEquals(listOf(ManagedApp("org.example.a", "org.example.a")), parseManagedApps("org.example.a"))
        assertEquals(listOf(ManagedApp("org.example.a", "org.example.a")), parseManagedApps("org.example.a\t  "))
    }

    @Test
    fun germanSortingIgnoresCaseAndHandlesUmlauts() {
        val sorted = sortedByGermanLabel(
            listOf(
                InstalledApp("p.z", "Zebra"),
                InstalledApp("p.o", "Österreich"),
                InstalledApp("p.b", "banane"),
                InstalledApp("p.a", "Apfel"),
                InstalledApp("p.o2", "Ofen"),
            ),
        )
        assertEquals(listOf("Apfel", "banane", "Ofen", "Österreich", "Zebra"), sorted.map { it.label })
    }

    @Test
    fun manageEntriesPutAppsOnThePageFirstEachGroupSortedGerman() {
        val entries = manageEntries(
            installed = listOf(
                InstalledApp("p.z", "Zebra"),
                InstalledApp("p.o", "Österreich"),
                InstalledApp("p.b", "banane"),
                InstalledApp("p.a", "Apfel"),
            ),
            managed = listOf(ManagedApp("p.z", "Zebra"), ManagedApp("p.gone", "Ofen"), ManagedApp("p.b", "banane")),
        )
        assertEquals(listOf("banane", "Ofen", "Zebra", "Apfel", "Österreich"), entries.map { it.label })
        assertEquals(listOf(true, false, true, true, true), entries.map { it.installed })
    }

    @Test
    fun manageEntriesWithNothingOnThePageAreSortedByLabel() {
        val entries = manageEntries(listOf(InstalledApp("p.2", "Beta"), InstalledApp("p.1", "alpha")), emptyList())
        assertEquals(listOf("p.1", "p.2"), entries.map { it.packageName })
    }

    @Test
    fun anEntryWhoseLookupThrowsFallsBackWithoutTouchingTheOthers() {
        val resolved = resolveEach(
            listOf("clock", "broken", "radio"),
            fallback = { "$it:stored" },
        ) { if (it == "broken") throw IllegalStateException("app in the middle of an update") else "$it:found" }
        assertEquals(listOf("clock:found", "broken:stored", "radio:found"), resolved)
    }
}
