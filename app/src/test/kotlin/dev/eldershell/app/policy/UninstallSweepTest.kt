package dev.eldershell.app.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UninstallSweepTest {
    private class Device(blocked: Set<String>, var wanted: Set<String>? = setOf("own", "signal")) {
        val blocked = blocked.toMutableSet()
        var owner = true
        var locks = 0
        var inLock = false
        val readsInLock = mutableListOf<String>()
        var failUnblock = emptySet<String>()

        fun sweep(onLock: () -> Unit = {}) = sweepUninstallBlocksWith(
            isOwner = { owner },
            wanted = { wanted },
            blocked = {
                if (inLock) readsInLock += "all"
                blocked.toSet()
            },
            isBlocked = { it in blocked },
            unblock = {
                check(inLock) { "unblocked outside the lock" }
                check(it !in failUnblock) { "refused" }
                blocked -= it
            },
            locked = { body ->
                locks++
                inLock = true
                try {
                    onLock()
                    body()
                } finally {
                    inLock = false
                }
            },
        )
    }

    @Test
    fun nothingToLiftNeverTakesTheLock() {
        val device = Device(blocked = setOf("own", "signal"))
        assertEquals(emptySet<String>(), device.sweep())
        assertEquals(0, device.locks)
    }

    @Test
    fun anUnwantedBlockIsLiftedUnderTheLockWithoutASecondFullSweep() {
        val device = Device(blocked = setOf("own", "signal", "old"))
        assertEquals(emptySet<String>(), device.sweep())
        assertEquals(1, device.locks)
        assertEquals(setOf("own", "signal"), device.blocked)
        assertTrue(device.readsInLock.isEmpty())
    }

    @Test
    fun insideTheLockEverythingIsCheckedAgain() {
        // The setting changed meanwhile: "old" is wanted again; "gone" was unblocked by someone else.
        val device = Device(blocked = setOf("own", "old", "gone"))
        device.sweep(onLock = {
            device.wanted = setOf("own", "old")
            device.blocked -= "gone"
        })
        assertEquals(setOf("own", "old"), device.blocked)

        // No longer Device Owner when the lock is free: nothing is touched.
        val released = Device(blocked = setOf("own", "old"))
        assertEquals(emptySet<String>(), released.sweep(onLock = { released.owner = false }))
        assertEquals(setOf("own", "old"), released.blocked)
    }

    @Test
    fun withoutSettingsNothingIsLiftedAndTheSweepFails() {
        val device = Device(blocked = setOf("own", "added"), wanted = null)
        assertEquals(setOf(PolicyIds.UNINSTALL_SWEEP), device.sweep())
        assertEquals(setOf("own", "added"), device.blocked)
        assertEquals(0, device.locks)

        val later = Device(blocked = setOf("own", "added"))
        assertEquals(setOf(PolicyIds.UNINSTALL_SWEEP), later.sweep(onLock = { later.wanted = null }))
        assertEquals(setOf("own", "added"), later.blocked)
    }

    @Test
    fun failuresAreReportedPerPackageAndNotAsDeviceOwnerLoss() {
        val device = Device(blocked = setOf("own", "a", "b")).apply { failUnblock = setOf("a") }
        assertEquals(setOf(PolicyIds.uninstallBlocked("a")), device.sweep())
        assertFalse("b" in device.blocked)

        val notOwner = Device(blocked = setOf("x")).apply { owner = false }
        assertEquals(emptySet<String>(), notOwner.sweep())
        assertEquals(setOf("x"), notOwner.blocked)
    }

    @Test
    fun aPackageThatCannotBeReadIsSkippedNotFatal() {
        // One broken package must not stop the sweep or the release.
        val blocked = blockedAmong(listOf("a", "broken", "b", "c")) {
            if (it == "broken") throw SecurityException("binder")
            it != "b"
        }
        assertEquals(setOf("a", "c"), blocked)
    }
}
