package dev.eldershell.app.ui

import android.graphics.Bitmap
import dev.eldershell.app.apps.InstalledApp
import dev.eldershell.app.apps.ManageEntry
import dev.eldershell.app.apps.ManagedApp
import dev.eldershell.app.apps.ManagedAppsBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManageListTest {
    private class Backend(
        val apps: () -> List<InstalledApp> = { listOf(InstalledApp("b.app", "Beta"), InstalledApp("a.app", "Alpha")) },
        val stored: () -> List<ManagedApp> = { listOf(ManagedApp("b.app", "Beta")) },
        val change: () -> List<ManagedApp> = { emptyList() },
    ) : ManagedAppsBackend {
        override fun launchableApps() = apps()
        override fun managed() = stored()
        override fun add(app: ManagedApp) = change()
        override fun remove(packageName: String) = change()
        override fun icon(packageName: String, sizePx: Int): Bitmap? = null
    }

    @Test
    fun loadsTheRowsWithTheAppsOnThePageFirst() {
        val list = loadManageList(Backend())
        assertFalse(list.failed)
        assertEquals(listOf("b.app", "a.app"), list.rows.map { it.packageName })
        assertEquals(listOf(ManagedApp("b.app", "Beta")), list.managed)
    }

    @Test
    fun aFailingPackageQueryOrStoredListGivesAnEmptyListThatSaysSo() {
        val failures = listOf<Backend>(
            Backend(apps = { throw RuntimeException("package manager died") }),
            // An app with a broken label resource.
            Backend(apps = { throw IllegalStateException("Resources\$NotFoundException") }),
            Backend(stored = { throw ClassCastException("not a String") }),
            Backend(apps = { throw OutOfMemoryError() }),
        )
        failures.forEach { backend ->
            val list = loadManageList(backend)
            assertTrue(list.failed)
            assertEquals(emptyList<ManageEntry>(), list.rows)
            assertEquals(emptyList<ManagedApp>(), list.managed)
        }
    }

    @Test
    fun aFailingChangeIsNullAndNeverThrows() {
        val row = ManageEntry("a.app", "Alpha", installed = true)
        val stored = listOf(ManagedApp("a.app", "Alpha"))
        assertEquals(stored, toggleManaged(Backend(change = { stored }), row, on = false))
        val broken = Backend(change = { throw ClassCastException("not a String") })
        assertNull(toggleManaged(broken, row, on = false))
        assertNull(toggleManaged(broken, row, on = true))
    }

    @Test
    fun aChangeThatCouldNotBeStoredCountsAsFailed() {
        val row = ManageEntry("a.app", "Alpha", installed = true)
        val other = ManagedApp("b.app", "Beta")
        val withRow = listOf(other, ManagedApp("a.app", "Alpha"))
        // Stored: the list comes back turned the other way.
        assertTrue(changeStored(withRow, row, on = false))
        assertTrue(changeStored(listOf(other), row, on = true))
        // A write that failed (commit() false) returns the list as before; an exception returns null.
        assertFalse(changeStored(listOf(other), row, on = false))
        assertFalse(changeStored(withRow, row, on = true))
        assertFalse(changeStored(null, row, on = false))
        // Through toggleManaged with a store that keeps the old list.
        val unchanged = Backend(change = { listOf(other) })
        assertFalse(changeStored(toggleManaged(unchanged, row, on = false), row, on = false))
    }
}
