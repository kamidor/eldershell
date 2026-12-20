package dev.eldershell.app.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OldAppPolicyCleanupTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A device on which an earlier version hid [hidden] and denied the notifications of [denied]. */
    private class Device(
        val hidden: MutableSet<String> = mutableSetOf(),
        val denied: MutableSet<String> = mutableSetOf(),
        var recorded: Set<String>? = emptySet(),
    ) : OldAppPolicyOps {
        val calls = mutableListOf<String>()
        val failing = mutableSetOf<String>()
        var recordsLeft = true
        var deleteFails = false

        override fun recordedPackages(): Set<String> = recorded ?: throw IllegalStateException("unreadable")

        override fun unhide(pkg: String): Boolean {
            calls += "unhide:$pkg"
            if (pkg in failing) throw SecurityException("refused")
            hidden -= pkg
            return true
        }

        override fun resetDeniedNotifications(pkg: String): Boolean {
            calls += "reset:$pkg"
            // A hidden app refuses grant changes.
            if (pkg in hidden) return false
            denied -= pkg
            return true
        }

        override fun deleteOldRecords(): Boolean {
            if (deleteFails) return false
            recordsLeft = false
            return true
        }
    }

    private val former = listOf("com.example.hidden", "com.example.noisy")

    @Test
    fun formerAndRecordedPackagesAreShownAndResetThenTheRecordsGo() {
        val device = Device(
            hidden = mutableSetOf("com.example.hidden", "com.example.recorded"),
            denied = mutableSetOf("com.example.noisy", "com.example.recorded"),
            recorded = setOf("com.example.recorded"),
        )
        assertTrue(cleanUpOldAppPolicies(device, former))
        assertEquals(emptySet<String>(), device.hidden)
        assertEquals(emptySet<String>(), device.denied)
        assertFalse(device.recordsLeft)
        // Shown before the grant reset, package by package.
        assertEquals(listOf("unhide:com.example.hidden", "reset:com.example.hidden"), device.calls.take(2))
    }

    @Test
    fun withoutARecordFileTheFormerListIsStillCleanedAndTheMarkDeleted() {
        val device = Device(hidden = mutableSetOf("com.example.hidden"), recorded = emptySet())
        assertTrue(cleanUpOldAppPolicies(device, former))
        assertEquals(emptySet<String>(), device.hidden)
        assertFalse(device.recordsLeft)
    }

    @Test
    fun aFailingPackageDoesNotStopTheOthersAndKeepsTheRecords() {
        val device = Device(
            hidden = mutableSetOf("com.example.hidden"),
            denied = mutableSetOf("com.example.noisy", "com.example.recorded"),
            recorded = setOf("com.example.recorded"),
        )
        device.failing += "com.example.hidden"
        assertFalse(cleanUpOldAppPolicies(device, former))
        assertEquals(emptySet<String>(), device.denied)
        // Kept, so the next run still knows the recorded names.
        assertTrue(device.recordsLeft)
        device.failing.clear()
        assertTrue(cleanUpOldAppPolicies(device, former))
        assertFalse(device.recordsLeft)
    }

    @Test
    fun anUnreadableRecordCleansTheFormerListButKeepsTheRecords() {
        val device = Device(hidden = mutableSetOf("com.example.hidden"), recorded = null)
        assertFalse(cleanUpOldAppPolicies(device, former))
        assertEquals(emptySet<String>(), device.hidden)
        assertTrue(device.recordsLeft)
    }

    @Test
    fun aFailedDeleteIsNotDone() {
        val device = Device().apply { deleteFails = true }
        assertFalse(cleanUpOldAppPolicies(device, former))
    }

    @Test
    fun aThrowingDeleteNeverEscapes() {
        val device = object : OldAppPolicyOps {
            override fun recordedPackages() = emptySet<String>()
            override fun unhide(pkg: String) = true
            override fun resetDeniedNotifications(pkg: String) = true
            override fun deleteOldRecords(): Boolean = throw SecurityException("no")
        }
        assertFalse(cleanUpOldAppPolicies(device, former))
    }

    @Test
    fun theDefaultListNamesEveryFormerPackageOnce() {
        val seen = mutableListOf<String>()
        val device = object : OldAppPolicyOps {
            override fun recordedPackages() = emptySet<String>()
            override fun unhide(pkg: String): Boolean {
                seen += pkg
                return true
            }
            override fun resetDeniedNotifications(pkg: String) = true
            override fun deleteOldRecords() = true
        }
        assertTrue(cleanUpOldAppPolicies(device))
        // The 40 formerly hidden and the 4 formerly denied packages.
        assertEquals(44, seen.size)
        assertEquals(seen.size, seen.toSet().size)
        assertTrue("com.xiaomi.midrop" in seen)
        assertTrue("com.facebook.katana" in seen)
    }

    @Test
    fun aRecordFileLeftOnlyAsTheBackupOfAnInterruptedWriteCounts() {
        // Power lost mid-commit leaves only app_ledger.xml.bak, which opening the file restores.
        val dir = tmp.newFolder("shared_prefs")
        assertFalse(recordFileExists(dir, "app_ledger"))
        java.io.File(dir, "app_ledger.xml.bak").writeText("<map />")
        assertTrue(recordFileExists(dir, "app_ledger"))
        java.io.File(dir, "app_ledger.xml.bak").delete()
        java.io.File(dir, "app_ledger.xml").writeText("<map />")
        assertTrue(recordFileExists(dir, "app_ledger"))
        assertFalse(recordFileExists(dir, "other"))
    }
}
