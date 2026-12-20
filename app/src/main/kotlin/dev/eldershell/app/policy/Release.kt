package dev.eldershell.app.policy

import java.util.concurrent.locks.Lock
import kotlin.concurrent.withLock

/** The Device Owner operations the release needs. Implementations may throw; [releaseDeviceOwner] catches. */
interface ReleaseOps {
    fun clearRestriction(key: String)
    fun activeRestrictions(): Set<String>
    fun clearHome()

    /** Installed for this user, also when hidden (a hidden package can still carry an uninstall block). */
    fun isPresent(pkg: String): Boolean
    fun isUninstallBlocked(pkg: String): Boolean
    fun unblockUninstall(pkg: String)
    fun clearUserControlDisabled()
    fun userControlDisabled(): List<String>

    /** Whether the permission's grant state is already `PERMISSION_GRANT_STATE_DEFAULT`. */
    fun isGrantDefault(permission: String): Boolean

    /** Returns the platform's Boolean result. */
    fun resetGrant(permission: String): Boolean

    /** Maintenance window, HOME flag, escape flag. Returns false on failure. */
    fun clearLocalState(): Boolean
    fun clearDeviceOwner()

    /** True or false as Device Owner; null if that cannot be read. */
    fun isDeviceOwner(): Boolean?
}

data class ReleaseOutcome(val released: Boolean, val failedIds: List<String>)

/**
 * Giving up Device Owner is irreversible: a policy left behind (uninstall block, persistent HOME, restriction,
 * fixed permission) could never be removed afterwards. So every cleanup step is checked and read back, and Device
 * Owner is only given up when all of them are clean. The local bookkeeping is cleared after that and is not critical.
 * Never throws: every step is caught.
 */
fun releaseDeviceOwner(
    ops: ReleaseOps,
    restrictions: List<String>,
    uninstallBlocked: List<String>,
    userControlDisabled: List<String>,
    permissions: List<String>,
): ReleaseOutcome {
    val failed = linkedSetOf<String>()
    fun step(vararg ids: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            failed += ids
        }
    }
    // With nothing configured a failure still needs an id: the list as a whole.
    val ucdIds = userControlDisabled.map(PolicyIds::userControlDisabled)
        .ifEmpty { listOf(PolicyIds.USER_CONTROL_DISABLED) }.toTypedArray()

    for (key in restrictions) step(PolicyIds.restriction(key)) { ops.clearRestriction(key) }
    // Restrictions on this admin that are not ours (a vendor ROM's or a later OS version's): best effort, never a
    // reason to keep Device Owner; removing it drops them anyway.
    val foreign = try {
        Restrictions.foreignRestrictions(ops.activeRestrictions()) - restrictions.toSet()
    } catch (t: Throwable) {
        emptySet()
    }
    clearForeignRestrictions(foreign, ops::clearRestriction)
    step(PolicyIds.HOME) { ops.clearHome() }
    for (pkg in uninstallBlocked) {
        step(PolicyIds.uninstallBlocked(pkg)) {
            // A package that is not installed cannot be blocked and must not stop the release.
            if (ops.isPresent(pkg) && ops.isUninstallBlocked(pkg)) ops.unblockUninstall(pkg)
        }
    }
    step(*ucdIds) { ops.clearUserControlDisabled() }
    for (permission in permissions) {
        step(PolicyIds.permission(permission)) {
            // Already default needs no reset: the platform may refuse one (e.g. for a hard-restricted permission)
            // and that must not keep the Device Owner forever. An unreadable state is reset as before.
            val isDefault = try {
                ops.isGrantDefault(permission)
            } catch (t: Throwable) {
                false
            }
            if (!isDefault) check(ops.resetGrant(permission))
        }
    }

    // Read back what matters: every one of [restrictions] this admin still has.
    step(*restrictions.map(PolicyIds::restriction).toTypedArray()) {
        val active = ops.activeRestrictions()
        failed += restrictions.filter { it in active }.map(PolicyIds::restriction)
        val left = Restrictions.foreignRestrictions(active) - restrictions.toSet()
        if (left.isNotEmpty()) logWarning("release: restrictions not set by this app stay: $left")
    }
    for (pkg in uninstallBlocked) {
        step(PolicyIds.uninstallBlocked(pkg)) {
            if (ops.isPresent(pkg) && ops.isUninstallBlocked(pkg)) failed += PolicyIds.uninstallBlocked(pkg)
        }
    }
    // Name what is really left, also packages that are not (or no longer) configured.
    step(*ucdIds) { failed += ops.userControlDisabled().map(PolicyIds::userControlDisabled) }

    if (failed.isNotEmpty()) return ReleaseOutcome(released = false, failedIds = failed.toList())

    step(PolicyIds.DEVICE_OWNER) {
        ops.clearDeviceOwner()
        // Only "definitely not Device Owner" counts: a read-back that fails proves nothing, so the step fails, the
        // local state stays and the caller says the removal did not go through (the next enforce finds out).
        check(ops.isDeviceOwner() == false)
    }
    if (PolicyIds.DEVICE_OWNER in failed) return ReleaseOutcome(released = false, failedIds = failed.toList())
    // Only now: had Device Owner stayed, a cleared escape or HOME flag would let enforce() re-apply too early.
    step(PolicyIds.LOCAL_STATE) { check(ops.clearLocalState()) }
    return ReleaseOutcome(released = true, failedIds = failed.toList())
}

/**
 * The release's look at every installed package ([sweep], hundreds of Binder calls) runs without the policy [lock],
 * so neither `HomeActivity.onCreate` on the main thread nor the crash-loop escape waits for it. [release] then runs
 * under the lock and gets the sweep's result through the function it is handed: the early result if no uninstall
 * block was set since ([blocksSet], a counter that only the enforce under the lock raises before it blocks a package;
 * read under the lock, so no block is half done), else a fresh sweep under the lock, so a package blocked in between is
 * never missed. A sweep that throws throws again from that function. Never runs [sweep] twice when nothing was
 * blocked in between.
 */
fun <T> releaseWithSweepFirst(
    blocksSet: () -> Long,
    sweep: () -> Set<String>,
    lock: Lock,
    release: (sweep: () -> Set<String>) -> T,
): T {
    val before = lock.withLock { blocksSet() }
    val early: Result<Set<String>> = try {
        Result.success(sweep())
    } catch (e: Exception) {
        Result.failure(e)
    }
    return lock.withLock { release { if (blocksSet() == before) early.getOrThrow() else sweep() } }
}
