package dev.eldershell.app.policy

import dev.eldershell.app.Config
import dev.eldershell.app.settings.DeviceSettings

/** What an enforce does with one restriction ([PolicyPlan.restrictionStep]). */
enum class RestrictionStep { SET, CLEAR, LEAVE }

/**
 * What the Device Owner wants right now, from one settings snapshot. Pure and immutable: [PolicyApplier] builds a
 * fresh plan for every enforce, status and release, so a changed setting takes effect on the next call. The crash-loop
 * escape needs no plan (it lifts the static [Restrictions.USER_RESTRICTIONS]).
 *
 * Anything a setting can switch off is undone by comparing with the device, never by remembering what was set:
 * - a restriction that is not managed is cleared whenever it reads as set, and so is every restriction an earlier
 *   version set ([Restrictions.FORMER_USER_RESTRICTIONS]); any other on this admin is cleared best effort only
 *   ([Restrictions.foreignRestrictions]);
 * - an own permission grant that is not wanted any more ([grantsToReset]: the rest of the set the app can grant
 *   itself and every other runtime permission its manifest requests) is reset to DEFAULT whenever it reads as fixed;
 * - an uninstall block that is not wanted ([uninstallUnwanted], plus every blocked package a sweep finds in
 *   [PolicyApplier.sweepUninstallBlocks] and the release) is lifted. Only a Device Owner can block an uninstall, so
 *   every blocked package is one this app blocked. The default blocks follow the home app
 *   ([DeviceSettings.defaultBlocked]): an app that is no longer the home app is lifted by the sweep, Signal (the
 *   default) already by every enforce; user control is set as a whole list, so it follows at once.
 *
 * Without settings ([of] with null: not loaded yet on the main thread) the plan holds only what does not depend on
 * them, and [settingsKnown] is false: restrictions, READ_CALL_LOG, user control and further uninstall blocks are then
 * left as they are rather than set to defaults that may be wrong.
 */
data class PolicyPlan(
    /** Restriction key to "managed"; empty when the settings are not known. */
    val restrictions: Map<String, Boolean>,
    /** Own package first. */
    val uninstallBlocked: List<String>,
    /**
     * Packages the app may have blocked (defaults, the default home app, additions, removals) that must not be blocked
     * now.
     */
    val uninstallUnwanted: List<String>,
    /** Null when the settings are not known: the list is not changed then. */
    val userControlDisabled: List<String>?,
    val permissions: List<String>,
    val permissionsUnwanted: List<String>,
) {
    val settingsKnown: Boolean get() = restrictions.isNotEmpty()

    fun isManaged(restriction: String): Boolean = restrictions[restriction] ?: true

    /**
     * What an enforce does with [restriction]. [lifted]: maintenance mode or the crash-loop escape holds every
     * restriction off. [current]: the restrictions set on this admin; null if they could not be read, then it is set or
     * cleared unconditionally (both are idempotent). Unknown settings (main thread before the preload): lifting is
     * always safe, setting waits.
     */
    fun restrictionStep(restriction: String, lifted: Boolean, current: Set<String>?): RestrictionStep {
        val managed = restrictions[restriction]
        val isSet = current?.contains(restriction)
        return when {
            lifted || managed == false -> if (isSet == false) RestrictionStep.LEAVE else RestrictionStep.CLEAR
            managed == true -> if (isSet == true) RestrictionStep.LEAVE else RestrictionStep.SET
            else -> RestrictionStep.LEAVE
        }
    }

    /**
     * The own grants to set back to DEFAULT when they read as fixed: [permissionsUnwanted] plus every runtime
     * permission the app [requested] in its manifest that this plan does not grant (so also one an earlier version
     * granted itself and this one no longer does). Nothing without the settings, like [permissionsUnwanted]; [requested]
     * (Binder calls) is then not even read.
     */
    fun grantsToReset(requested: () -> Collection<String>): List<String> =
        if (!settingsKnown) emptyList() else (permissionsUnwanted + requested()).distinct() - permissions.toSet()

    /**
     * Whether an enforce of the core policy with this plan sets or checks [id], so its outcome may count as recovered.
     * With the settings known: every core id. Without them only HOME, the own uninstall block and the own grants;
     * restrictions, user control and further uninstall blocks are skipped and keep their earlier state.
     */
    fun coversCore(id: String): Boolean = when {
        settingsKnown -> true
        else -> id == PolicyIds.HOME || id in uninstallBlocked.map(PolicyIds::uninstallBlocked) ||
            id in permissions.map(PolicyIds::permission)
    }

    /**
     * The packages the release unblocks: the plan's (with the chosen home app), the defaults and every blocked one
     * [sweep] finds (so also a package that was removed from a list since, or an earlier home app), and whether the
     * sweep ran. If it fails, only the known ones: a sweep that cannot run must not keep Device Owner for good, so the
     * caller records a warning and goes on.
     */
    fun releaseUninstallTargets(
        defaults: List<String> = Config.UNINSTALL_BLOCKED_PACKAGES,
        sweep: () -> Set<String>,
    ): Pair<List<String>, Boolean> {
        val known = uninstallBlocked + uninstallUnwanted + defaults
        return try {
            (known + sweep()).distinct() to true
        } catch (t: Exception) {
            logWarning("release: uninstall sweep failed: ${t.javaClass.simpleName}")
            known.distinct() to false
        }
    }

    companion object {
        fun of(settings: DeviceSettings?, sdkInt: Int, ownPackage: String): PolicyPlan {
            if (settings == null) {
                return PolicyPlan(
                    restrictions = emptyMap(),
                    uninstallBlocked = listOf(ownPackage),
                    uninstallUnwanted = emptyList(),
                    userControlDisabled = null,
                    permissions = Restrictions.selfGrantedPermissions(sdkInt, missedCalls = false),
                    permissionsUnwanted = emptyList(),
                )
            }
            val defaults = settings.defaultBlocked()
            val configured = settings.uninstallBlocked(defaults)
            val blocked = Restrictions.uninstallBlockedPackages(ownPackage, configured)
            val permissions = Restrictions.selfGrantedPermissions(sdkInt, settings.showMissedCalls)
            return PolicyPlan(
                restrictions = Restrictions.USER_RESTRICTIONS.associateWith(settings::isManaged),
                uninstallBlocked = blocked,
                uninstallUnwanted = (
                    defaults + Config.UNINSTALL_BLOCKED_PACKAGES + settings.uninstallBlockedAdded +
                        settings.uninstallBlockedRemoved
                    )
                    .distinct().filterNot { it in blocked },
                userControlDisabled = Restrictions.userControlDisabledPackages(ownPackage, configured),
                permissions = permissions,
                permissionsUnwanted = allSelfGranted(sdkInt) - permissions.toSet(),
            )
        }

        /**
         * Every permission the current code may grant itself; the release resets these and every other runtime
         * permission the manifest requests (see [PolicyApplier]).
         */
        fun allSelfGranted(sdkInt: Int): List<String> = Restrictions.selfGrantedPermissions(sdkInt, missedCalls = true)
    }
}
