package dev.eldershell.app.policy

import dev.eldershell.app.Config
import dev.eldershell.app.settings.DeviceSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyPlanTest {
    private val own = "dev.eldershell.app"
    private val defaults = DeviceSettings.DEFAULTS

    private fun plan(settings: DeviceSettings? = defaults, sdk: Int = 35) = PolicyPlan.of(settings, sdk, own)

    @Test
    fun defaultsAreTodaysPolicy() {
        val p = plan()
        assertTrue(p.settingsKnown)
        assertEquals(Restrictions.USER_RESTRICTIONS.toSet(), p.restrictions.filterValues { it }.keys)
        assertEquals(listOf(own) + Config.UNINSTALL_BLOCKED_PACKAGES, p.uninstallBlocked)
        assertEquals(emptyList<String>(), p.uninstallUnwanted)
        assertEquals(listOf(own) + Config.UNINSTALL_BLOCKED_PACKAGES, p.userControlDisabled)
        assertEquals(Restrictions.selfGrantedPermissions(35, Config.SHOW_MISSED_CALLS), p.permissions)
        assertEquals(emptyList<String>(), p.permissionsUnwanted)
    }

    @Test
    fun withoutSettingsOnlyTheIndependentParts() {
        val p = plan(null)
        assertFalse(p.settingsKnown)
        assertEquals(emptyMap<String, Boolean>(), p.restrictions)
        // Unknown counts as managed for the display, but enforce neither adds nor keeps it from being lifted.
        assertTrue(p.isManaged(Restrictions.AIRPLANE_MODE))
        assertEquals(listOf(own), p.uninstallBlocked)
        assertEquals(emptyList<String>(), p.uninstallUnwanted)
        assertNull(p.userControlDisabled)
        assertEquals(
            listOf(
                Restrictions.READ_CONTACTS,
                Restrictions.CALL_PHONE,
                Restrictions.POST_NOTIFICATIONS,
                Restrictions.READ_PHONE_STATE,
            ),
            p.permissions,
        )
        assertEquals(emptyList<String>(), p.permissionsUnwanted)
    }

    /** Every combination of settings (managed, not managed, unknown), lifted and the state read from the device. */
    @Test
    fun restrictionsAreSetClearedOrLeft() {
        val key = Restrictions.AIRPLANE_MODE
        val managed = plan()
        val unmanaged = plan(defaults.copy(unmanagedRestrictions = setOf(key)))
        val unknown = plan(null)
        val set = setOf(key)
        val notSet = setOf(Restrictions.SAFE_BOOT)
        val unread: Set<String>? = null

        fun check(expected: RestrictionStep, p: PolicyPlan, lifted: Boolean, current: Set<String>?) = assertEquals(
            "managed=${p.restrictions[key]} lifted=$lifted current=$current",
            expected,
            p.restrictionStep(key, lifted, current),
        )

        check(RestrictionStep.LEAVE, managed, lifted = false, current = set)
        check(RestrictionStep.SET, managed, lifted = false, current = notSet)
        check(RestrictionStep.SET, managed, lifted = false, current = unread)
        check(RestrictionStep.CLEAR, unmanaged, lifted = false, current = set)
        check(RestrictionStep.LEAVE, unmanaged, lifted = false, current = notSet)
        check(RestrictionStep.CLEAR, unmanaged, lifted = false, current = unread)
        // Settings not loaded yet: neither set nor cleared on a guess.
        for (current in listOf(set, notSet, unread)) check(RestrictionStep.LEAVE, unknown, lifted = false, current)
        // Maintenance mode and the escape lift whatever the settings say, also when they are unknown.
        for (p in listOf(managed, unmanaged, unknown)) {
            check(RestrictionStep.CLEAR, p, lifted = true, current = set)
            check(RestrictionStep.LEAVE, p, lifted = true, current = notSet)
            check(RestrictionStep.CLEAR, p, lifted = true, current = unread)
        }
    }

    @Test
    fun unmanagedRestrictionsAreMarked() {
        val p = plan(defaults.copy(unmanagedRestrictions = setOf(Restrictions.FACTORY_RESET, Restrictions.SAFE_BOOT)))
        assertFalse(p.isManaged(Restrictions.FACTORY_RESET))
        assertFalse(p.isManaged(Restrictions.SAFE_BOOT))
        assertTrue(p.isManaged(Restrictions.AIRPLANE_MODE))
        assertEquals(Restrictions.USER_RESTRICTIONS.toSet(), p.restrictions.keys)
    }

    @Test
    fun grantsToResetCoverRequestedPermissionsThisVersionDoesNotGrant() {
        // RECORD_AUDIO: imagine the manifest requests it and an earlier version granted it itself.
        val requested = Restrictions.selfGrantedPermissions(35, missedCalls = true) + "android.permission.RECORD_AUDIO"
        assertEquals(listOf("android.permission.RECORD_AUDIO"), plan().grantsToReset { requested })
        assertEquals(
            listOf(Restrictions.READ_CALL_LOG, "android.permission.RECORD_AUDIO"),
            plan(defaults.copy(showMissedCalls = false)).grantsToReset { requested },
        )
        // Without settings nothing is reset, as with permissionsUnwanted.
        assertEquals(emptyList<String>(), plan(null).grantsToReset { requested })
        // Nothing the plan grants is ever reset.
        assertTrue(plan().grantsToReset { requested }.none { it in plan().permissions })
    }

    @Test
    fun foreignRestrictionsAreTheActiveOnesInNoList() {
        val active = setOf(Restrictions.FACTORY_RESET, "no_config_brightness")
        assertEquals(setOf("no_config_brightness"), Restrictions.foreignRestrictions(active))
        assertEquals(emptySet<String>(), Restrictions.foreignRestrictions(Restrictions.OWN_RESTRICTIONS.toSet()))
    }

    @Test
    fun missedCallsOffMakesReadCallLogUnwanted() {
        val p = plan(defaults.copy(showMissedCalls = false))
        assertFalse(Restrictions.READ_CALL_LOG in p.permissions)
        assertEquals(listOf(Restrictions.READ_CALL_LOG), p.permissionsUnwanted)
        // The release always resets the whole closed set.
        assertTrue(Restrictions.READ_CALL_LOG in PolicyPlan.allSelfGranted(35))
        assertTrue(Restrictions.CALL_PHONE in PolicyPlan.allSelfGranted(35))
    }

    @Test
    fun phoneStateIsAlwaysGrantedAndReleased() {
        // The home screen after a call reads Telecom's call state; without it the feature does nothing.
        assertTrue(Restrictions.READ_PHONE_STATE in plan().permissions)
        assertTrue(Restrictions.READ_PHONE_STATE in plan(defaults.copy(showMissedCalls = false)).permissions)
        assertTrue(Restrictions.READ_PHONE_STATE in plan(defaults.copy(returnHomeAfterCall = false)).permissions)
        assertTrue(Restrictions.READ_PHONE_STATE in PolicyPlan.of(null, 35, "own").permissions)
        assertTrue(Restrictions.READ_PHONE_STATE in PolicyPlan.allSelfGranted(35))
    }

    @Test
    fun beforeApi33ThereIsNoNotificationPermission() {
        assertFalse(Restrictions.POST_NOTIFICATIONS in plan(sdk = 32).permissions)
        assertFalse(
            Restrictions.POST_NOTIFICATIONS in
                plan(defaults.copy(showMissedCalls = false), sdk = 32).permissionsUnwanted,
        )
    }

    @Test
    fun uninstallAdditionsAndRemovals() {
        val p =
            plan(
                defaults.copy(
                    uninstallBlockedAdded = setOf("com.example.a"),
                    uninstallBlockedRemoved = setOf(Config.SIGNAL_PACKAGE),
                ),
            )
        assertEquals(listOf(own, "com.example.a"), p.uninstallBlocked)
        assertEquals(listOf(own, "com.example.a"), p.userControlDisabled)
        assertEquals(listOf(Config.SIGNAL_PACKAGE), p.uninstallUnwanted)
    }

    @Test
    fun theOwnPackageIsAlwaysBlocked() {
        val p = plan(defaults.copy(uninstallBlockedRemoved = setOf(own)))
        assertEquals(own, p.uninstallBlocked.first())
        assertFalse(own in p.uninstallUnwanted)
        assertEquals(own, p.userControlDisabled!!.first())
    }

    @Test
    fun releaseUnblocksWhatWasRemovedFromTheListToo() {
        // "com.example.gone" was added once and reset to default since: only the sweep knows it.
        val (targets, complete) = plan().releaseUninstallTargets { setOf(own, "com.example.gone") }
        assertEquals(listOf(own) + Config.UNINSTALL_BLOCKED_PACKAGES + "com.example.gone", targets)
        assertTrue(complete)
        // A package removed from the defaults by a setting is still unblocked.
        val removed = plan(defaults.copy(uninstallBlockedRemoved = setOf(Config.SIGNAL_PACKAGE)))
        assertTrue(Config.SIGNAL_PACKAGE in removed.releaseUninstallTargets { emptySet() }.first)
    }

    @Test
    fun aFailedSweepFallsBackToTheKnownPackages() {
        val (targets, complete) = plan().releaseUninstallTargets { throw SecurityException("binder") }
        assertEquals(listOf(own) + Config.UNINSTALL_BLOCKED_PACKAGES, targets)
        assertFalse(complete)
    }

    @Test
    fun withoutSettingsTheRequestedPermissionsAreNotRead() {
        assertEquals(emptyList<String>(), plan(null).grantsToReset { throw AssertionError("read without settings") })
    }

    @Test
    fun withoutSettingsOnlyWhatIsEnforcedCountsAsChecked() {
        val unknown = plan(null)
        assertTrue(unknown.coversCore(PolicyIds.HOME))
        assertTrue(unknown.coversCore(PolicyIds.uninstallBlocked(own)))
        assertTrue(unknown.coversCore(PolicyIds.permission(Restrictions.READ_CONTACTS)))
        // Skipped without settings: never reported as recovered.
        assertFalse(unknown.coversCore(PolicyIds.restriction(Restrictions.FACTORY_RESET)))
        assertFalse(unknown.coversCore(PolicyIds.userControlDisabled(own)))
        assertFalse(unknown.coversCore(PolicyIds.uninstallBlocked(Config.SIGNAL_PACKAGE)))
        assertFalse(unknown.coversCore(PolicyIds.permission(Restrictions.READ_CALL_LOG)))

        val known = plan()
        assertTrue(known.coversCore(PolicyIds.restriction(Restrictions.FACTORY_RESET)))
        assertTrue(known.coversCore(PolicyIds.userControlDisabled(own)))
        assertTrue(known.coversCore(PolicyIds.uninstallBlocked(Config.SIGNAL_PACKAGE)))
    }
}
