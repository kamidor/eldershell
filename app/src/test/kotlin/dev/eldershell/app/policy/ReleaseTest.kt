package dev.eldershell.app.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.locks.ReentrantLock

class ReleaseTest {
    private val signal = "org.example.signal"
    private val own = "own.app"

    private inner class Ops : ReleaseOps {
        val restrictions = Restrictions.USER_RESTRICTIONS.toMutableSet()
        val installed = mutableSetOf(own, signal)
        val blocked = mutableSetOf(own, signal)
        val ucd = Restrictions.userControlDisabledPackages(own, listOf(signal)).toMutableList()
        var homeSet = true
        var deviceOwner = true
        val calls = mutableListOf<String>()

        var failClearRestriction: String? = null
        var restrictionStays: String? = null
        var silentlyIgnoreUnblock: String? = null
        var failUnblock: String? = null
        var grantResult = true
        val defaultGrants = mutableSetOf<String>()
        var failGrantRead = false
        var localStateResult = true
        var failClearHome = false
        var failClearUcd = false
        var ignoreClearUcd = false

        override fun clearRestriction(key: String) {
            if (key == failClearRestriction) throw SecurityException("nope")
            if (key != restrictionStays) restrictions -= key
        }
        override fun activeRestrictions() = restrictions.toSet()
        override fun clearHome() {
            if (failClearHome) throw IllegalStateException("nope")
            homeSet = false
        }

        override fun isPresent(pkg: String) = pkg in installed
        override fun isUninstallBlocked(pkg: String) = pkg in blocked
        override fun unblockUninstall(pkg: String) {
            calls += "unblock:$pkg"
            if (pkg == failUnblock) throw SecurityException("nope")
            if (pkg != silentlyIgnoreUnblock) blocked -= pkg
        }
        override fun clearUserControlDisabled() {
            if (failClearUcd) throw SecurityException("nope")
            if (!ignoreClearUcd) ucd.clear()
        }
        override fun userControlDisabled() = ucd.toList()
        override fun isGrantDefault(permission: String): Boolean {
            if (failGrantRead) throw SecurityException("nope")
            return permission in defaultGrants
        }
        override fun resetGrant(permission: String): Boolean {
            calls += "resetGrant:$permission"
            if (grantResult) defaultGrants += permission
            return grantResult
        }
        override fun clearLocalState(): Boolean {
            calls += "clearLocalState"
            return localStateResult
        }
        override fun clearDeviceOwner() {
            calls += "clearDeviceOwner"
            deviceOwner = false
        }

        /** The owner check after the clear fails (a Binder error), whatever happened. */
        var ownerUnreadable = false
        override fun isDeviceOwner(): Boolean? = if (ownerUnreadable) null else deviceOwner
    }

    @Test
    fun anUnreadableOwnerCheckAfterTheClearIsNoRelease() {
        // A failed read-back proves nothing; the local state stays.
        val ops = Ops().apply { ownerUnreadable = true }
        val outcome = release(ops)
        assertEquals(ReleaseOutcome(false, listOf(PolicyIds.DEVICE_OWNER)), outcome)
        assertFalse("clearLocalState" in ops.calls)
    }

    @Test
    fun theSweepRunsBeforeTheLockWhenNothingWasBlockedMeanwhile() {
        val lock = ReentrantLock()
        var sweeps = 0
        val result = releaseWithSweepFirst(
            blocksSet = { 7L },
            sweep = {
                assertFalse("swept under the lock", lock.isHeldByCurrentThread)
                sweeps++
                setOf("a")
            },
            lock = lock,
        ) { sweep ->
            assertTrue(lock.isHeldByCurrentThread)
            sweep()
        }
        assertEquals(setOf("a"), result)
        assertEquals(1, sweeps)
    }

    @Test
    fun aBlockSetBetweenTheSweepAndTheLockMakesTheReleaseSweepAgain() {
        var blocksSet = 1L
        val lock = ReentrantLock()
        val blocked = mutableSetOf("a")
        val sweptUnderLock = mutableListOf<Boolean>()
        val result = releaseWithSweepFirst(
            blocksSet = { blocksSet },
            sweep = {
                sweptUnderLock += lock.isHeldByCurrentThread
                // An enforce blocks "b" right after the first look (a package added and removed again meanwhile).
                blocked.toSet().also {
                    blocked += "b"
                    blocksSet++
                }
            },
            lock = lock,
        ) { sweep -> sweep() }
        assertTrue("b" in result)
        assertEquals(listOf(false, true), sweptUnderLock)
    }

    @Test
    fun aSweepThatFailedBeforeTheLockFailsInsideItToo() {
        val result = releaseWithSweepFirst(
            blocksSet = { 0L },
            sweep = { throw IllegalStateException("no list") },
            lock = ReentrantLock(),
        ) { sweep -> PolicyPlan.of(null, 35, own).releaseUninstallTargets(listOf(signal), sweep) }
        assertEquals(listOf(own, signal) to false, result)
    }

    private val permissions = Restrictions.selfGrantedPermissions(35, missedCalls = true)
    private val userControl = Restrictions.userControlDisabledPackages(own, listOf(signal))
    private fun release(ops: Ops) = releaseDeviceOwner(
        ops,
        Restrictions.OWN_RESTRICTIONS,
        Restrictions.uninstallBlockedPackages(own, listOf(signal)),
        userControl,
        permissions,
    )

    @Test
    fun cleanReleaseGivesUpDeviceOwner() {
        val ops = Ops()
        val outcome = release(ops)
        assertEquals(ReleaseOutcome(true, emptyList()), outcome)
        assertFalse(ops.deviceOwner)
        assertTrue(ops.restrictions.isEmpty())
        assertTrue(ops.blocked.isEmpty())
        assertTrue(ops.ucd.isEmpty())
        assertFalse(ops.homeSet)
    }

    @Test
    fun aRestrictionThatIsNotOursIsLiftedBestEffort() {
        // no_config_brightness: in no list of the app (a vendor ROM's, or an earlier version's): tried and gone.
        val foreign = "no_config_brightness"
        val ops = Ops().apply { restrictions += foreign }
        assertEquals(ReleaseOutcome(true, emptyList()), release(ops))
        assertTrue(ops.restrictions.isEmpty())
    }

    @Test
    fun aRestrictionThatIsNotOursAndThrowsOnClearDoesNotKeepDeviceOwner() {
        val foreign = "no_config_brightness"
        val ops = Ops().apply {
            restrictions += foreign
            failClearRestriction = foreign
        }
        assertEquals(ReleaseOutcome(true, emptyList()), release(ops))
        assertFalse(ops.deviceOwner)
    }

    @Test
    fun aRestrictionThatIsNotOursAndSilentlyStaysDoesNotKeepDeviceOwner() {
        val foreign = "no_config_brightness"
        val ops = Ops().apply {
            restrictions += foreign
            restrictionStays = foreign
        }
        assertEquals(ReleaseOutcome(true, emptyList()), release(ops))
        assertFalse(ops.deviceOwner)
    }

    @Test
    fun oneOfOurRestrictionsLeftKeepsDeviceOwnerAndOnlyItIsNamed() {
        val foreign = "no_config_brightness"
        val ops = Ops().apply {
            restrictions += foreign
            failClearRestriction = foreign
            restrictionStays = Restrictions.FACTORY_RESET
        }
        val outcome = release(ops)
        assertEquals(ReleaseOutcome(false, listOf(PolicyIds.restriction(Restrictions.FACTORY_RESET))), outcome)
        assertTrue(ops.deviceOwner)
    }

    @Test
    fun aFormerRestrictionOfOursIsReadBackStrictly() {
        // A key passed as ours (as FORMER_USER_RESTRICTIONS would be) that stays keeps Device Owner.
        val former = "no_config_brightness"
        val ops = Ops().apply {
            restrictions += former
            restrictionStays = former
        }
        val outcome = releaseDeviceOwner(
            ops,
            Restrictions.OWN_RESTRICTIONS + former,
            Restrictions.uninstallBlockedPackages(own, listOf(signal)),
            userControl,
            permissions,
        )
        assertEquals(ReleaseOutcome(false, listOf(PolicyIds.restriction(former))), outcome)
        assertTrue(ops.deviceOwner)
    }

    @Test
    fun aPresentBlockedPackageIsUnblockedAndReadBack() {
        // Present means installed for the user, also hidden (the real ops ask
        // isPackagePresent, not getPackageInfo, which reports a hidden package as not installed).
        val ops = Ops()
        assertEquals(ReleaseOutcome(true, emptyList()), release(ops))
        assertTrue("unblock:$signal" in ops.calls)
        assertFalse(signal in ops.blocked)

        val stuck = Ops().apply { silentlyIgnoreUnblock = signal }
        assertEquals(ReleaseOutcome(false, listOf(PolicyIds.uninstallBlocked(signal))), release(stuck))
        assertTrue(stuck.deviceOwner)
    }

    @Test
    fun missingSignalDoesNotBlockRelease() {
        val ops = Ops().apply {
            installed -= signal
            blocked -= signal
        }
        assertTrue(release(ops).released)
        assertFalse("unblock:$signal" in ops.calls)
    }

    @Test
    fun failedRestrictionKeepsDeviceOwner() {
        val ops = Ops().apply { failClearRestriction = Restrictions.FACTORY_RESET }
        val outcome = release(ops)
        assertFalse(outcome.released)
        assertEquals(listOf(PolicyIds.restriction(Restrictions.FACTORY_RESET)), outcome.failedIds)
        assertTrue(ops.deviceOwner)
        assertFalse("clearDeviceOwner" in ops.calls)
    }

    @Test
    fun uninstallBlockThatStaysIsCaughtByReadBack() {
        val ops = Ops().apply { silentlyIgnoreUnblock = own }
        val outcome = release(ops)
        assertFalse(outcome.released)
        assertEquals(listOf(PolicyIds.uninstallBlocked(own)), outcome.failedIds)
        assertTrue(ops.deviceOwner)
    }

    @Test
    fun throwingUnblockKeepsDeviceOwner() {
        val ops = Ops().apply { failUnblock = signal }
        val outcome = release(ops)
        assertFalse(outcome.released)
        assertEquals(listOf(PolicyIds.uninstallBlocked(signal)), outcome.failedIds)
    }

    @Test
    fun homeFailureKeepsDeviceOwner() {
        val ops = Ops().apply { failClearHome = true }
        assertEquals(ReleaseOutcome(false, listOf(PolicyIds.HOME)), release(ops))
        assertTrue(ops.deviceOwner)
    }

    @Test
    fun grantReturningFalseKeepsDeviceOwner() {
        val ops = Ops().apply { grantResult = false }
        val outcome = release(ops)
        assertFalse(outcome.released)
        assertEquals(permissions.map(PolicyIds::permission), outcome.failedIds)
        assertTrue(ops.deviceOwner)
    }

    @Test
    fun localStateFailureIsReportedButDoesNotBlock() {
        val ops = Ops().apply { localStateResult = false }
        assertEquals(ReleaseOutcome(true, listOf(PolicyIds.LOCAL_STATE)), release(ops))
        assertFalse(ops.deviceOwner)
    }

    @Test
    fun deviceOwnerThatStaysIsReportedAndLocalStateIsKept() {
        val inner = Ops()
        val ops = object : ReleaseOps by inner {
            override fun isDeviceOwner() = true
        }
        val outcome = releaseDeviceOwner(ops, Restrictions.USER_RESTRICTIONS, listOf(own), userControl, permissions)
        assertEquals(ReleaseOutcome(false, listOf(PolicyIds.DEVICE_OWNER)), outcome)
        assertFalse("clearLocalState" in inner.calls)
    }

    @Test
    fun localStateIsClearedOnlyAfterDeviceOwnerIsGone() {
        val ops = Ops()
        release(ops)
        assertEquals(listOf("clearDeviceOwner", "clearLocalState"), ops.calls.filter { it.startsWith("clear") })
    }

    @Test
    fun throwingDeviceOwnerClearKeepsLocalState() {
        val inner = Ops()
        val ops = object : ReleaseOps by inner {
            override fun clearDeviceOwner() = throw SecurityException("nope")
        }
        val outcome = releaseDeviceOwner(ops, Restrictions.USER_RESTRICTIONS, listOf(own), userControl, permissions)
        assertEquals(ReleaseOutcome(false, listOf(PolicyIds.DEVICE_OWNER)), outcome)
        assertFalse("clearLocalState" in inner.calls)
    }

    @Test
    fun userControlLeftOverWithEmptyConfigBlocksRelease() {
        // Nothing configured, but the platform still reports a package (e.g. configured by an older version).
        val ops = Ops().apply { ignoreClearUcd = true }
        val outcome = releaseDeviceOwner(ops, Restrictions.USER_RESTRICTIONS, listOf(own), emptyList(), permissions)
        assertEquals(
            ReleaseOutcome(false, listOf(PolicyIds.userControlDisabled(own), PolicyIds.userControlDisabled(signal))),
            outcome,
        )
        assertTrue(ops.deviceOwner)
    }

    @Test
    fun throwingUserControlClearWithEmptyConfigBlocksRelease() {
        val ops = Ops().apply {
            failClearUcd = true
            ucd.clear()
        }
        val outcome = releaseDeviceOwner(ops, Restrictions.USER_RESTRICTIONS, listOf(own), emptyList(), permissions)
        assertEquals(ReleaseOutcome(false, listOf(PolicyIds.USER_CONTROL_DISABLED)), outcome)
        assertTrue(ops.deviceOwner)
    }

    @Test
    fun userControlReadBackNamesWhatIsLeft() {
        val ops = Ops().apply {
            ignoreClearUcd = true
            ucd += "org.example.other"
        }
        val outcome = release(ops)
        assertEquals(
            listOf(own, signal, "org.example.other").map(PolicyIds::userControlDisabled),
            outcome.failedIds,
        )
    }

    @Test
    fun throwingReadBackBlocksRelease() {
        val inner = Ops()
        val ops = object : ReleaseOps by inner {
            override fun activeRestrictions(): Set<String> = throw IllegalStateException("nope")
        }
        val outcome = releaseDeviceOwner(ops, Restrictions.USER_RESTRICTIONS, listOf(own), userControl, permissions)
        assertFalse(outcome.released)
        assertEquals(Restrictions.USER_RESTRICTIONS.map(PolicyIds::restriction), outcome.failedIds)
        assertTrue(inner.deviceOwner)
    }

    @Test
    fun grantAlreadyDefaultIsNotResetAndDoesNotBlockRelease() {
        // The platform refuses every reset, but READ_CALL_LOG is already default: only the others block.
        val ops = Ops().apply {
            grantResult = false
            defaultGrants += Restrictions.READ_CALL_LOG
        }
        val outcome = release(ops)
        assertFalse("resetGrant:${Restrictions.READ_CALL_LOG}" in ops.calls)
        assertEquals((permissions - Restrictions.READ_CALL_LOG).map(PolicyIds::permission), outcome.failedIds)
    }

    @Test
    fun allGrantsAlreadyDefaultReleaseWithoutReset() {
        val ops = Ops().apply {
            grantResult = false
            defaultGrants += permissions
        }
        assertEquals(ReleaseOutcome(true, emptyList()), release(ops))
        assertTrue(ops.calls.none { it.startsWith("resetGrant:") })
        assertFalse(ops.deviceOwner)
    }

    @Test
    fun unreadableGrantStateIsResetAsBefore() {
        val ops = Ops().apply { failGrantRead = true }
        assertTrue(release(ops).released)
        assertEquals(permissions.map { "resetGrant:$it" }, ops.calls.filter { it.startsWith("resetGrant:") })
    }

    @Test
    fun unreadableGrantStateWithRefusedResetBlocksRelease() {
        val ops = Ops().apply {
            failGrantRead = true
            grantResult = false
        }
        val outcome = release(ops)
        assertFalse(outcome.released)
        assertEquals(permissions.map(PolicyIds::permission), outcome.failedIds)
        assertTrue(ops.deviceOwner)
    }
}

class ReleaseOfRemovedEntriesTest {
    private val own = "own.app"
    private val blocked = mutableSetOf<String>()
    private var owner = true
    private val ops = object : ReleaseOps {
        override fun clearRestriction(key: String) = Unit
        override fun activeRestrictions() = emptySet<String>()
        override fun clearHome() = Unit
        override fun isPresent(pkg: String) = true
        override fun isUninstallBlocked(pkg: String) = pkg in blocked
        override fun unblockUninstall(pkg: String) {
            blocked -= pkg
        }
        override fun clearUserControlDisabled() = Unit
        override fun userControlDisabled() = emptyList<String>()
        override fun isGrantDefault(permission: String) = true
        override fun resetGrant(permission: String) = true
        override fun clearLocalState() = true
        override fun clearDeviceOwner() {
            owner = false
        }
        override fun isDeviceOwner() = owner
    }

    /** Like PolicyApplier's release: the plan's targets go into the release. */
    private fun release(sweep: () -> Set<String>): ReleaseOutcome {
        val plan = PolicyPlan.of(dev.eldershell.app.settings.DeviceSettings.DEFAULTS, 35, own)
        val (targets, _) = plan.releaseUninstallTargets(sweep = sweep)
        return releaseDeviceOwner(
            ops,
            Restrictions.USER_RESTRICTIONS,
            targets,
            listOf(own),
            PolicyPlan.allSelfGranted(35),
        )
    }

    @Test
    fun aSweptPackageThatIsInNoListIsUnblockedBeforeDeviceOwnerGoes() {
        val gone = "com.example.gone"
        blocked += setOf(own, gone)
        val outcome = release { blocked.toSet() }
        assertTrue(outcome.released)
        assertEquals(emptySet<String>(), blocked.toSet())
    }

    @Test
    fun aFailedSweepStillReleasesWithTheConfiguredPackages() {
        // A sweep that cannot run must not keep Device Owner for good.
        blocked += setOf(own, dev.eldershell.app.Config.SIGNAL_PACKAGE)
        val outcome = release { throw IllegalStateException("binder") }
        assertTrue(outcome.released)
        assertEquals(emptySet<String>(), blocked.toSet())
        assertFalse(owner)
    }
}
