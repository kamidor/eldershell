package dev.eldershell.app.policy

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.eldershell.app.BuildConfig
import dev.eldershell.app.Config
import dev.eldershell.app.HomeActivity
import dev.eldershell.app.R
import dev.eldershell.app.settings.DeviceSettings
import dev.eldershell.app.settings.settingsForCaller
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * [managed] false: the item is not managed on this device (a restriction set to "not managed"); it is kept lifted.
 * [labelArg]: the app name for a label that takes one (the home app's blocks), else null.
 */
data class PolicyResult(
    val id: String,
    val labelRes: Int,
    val state: State,
    val managed: Boolean = true,
    val labelArg: String? = null,
) {
    enum class State { ACTIVE, INACTIVE, FAILED, NOT_DEVICE_OWNER }
}

/** [failedSteps] carry the label of each step that failed (state FAILED); empty when everything went through. */
data class ReleaseResult(val released: Boolean, val failedSteps: List<PolicyResult>)

fun policyState(context: Context) = PolicyState(
    store = DeviceProtectedStore(context),
    clock = SystemBootClock(context),
    maxDurationMillis = Config.MAINTENANCE_MINUTES * 60_000L,
)

/**
 * Applies and reports the Device Owner policy. Without Device Owner no policy is touched (only what an earlier owner
 * left in the app's own storage is forgotten, see [forgetOwnerStateWithoutOwner]) and every item reports
 * [PolicyResult.State.NOT_DEVICE_OWNER]; if the owner check itself fails, every item reports
 * [PolicyResult.State.FAILED]. Each item is set and read back on its own, so one failure does not hide the others.
 * Managed packages that are not installed are skipped and report INACTIVE. No public method throws.
 *
 * All mutating operations on the core policy (restrictions, HOME, uninstall and user-control blocks, own grants,
 * maintenance, escape) hold one short process-wide lock, so a guard tick cannot re-apply a policy in the middle of a
 * release that then gives up Device Owner. [status] is read-only and takes no lock. Everything but [enforceCore]
 * (`HomeActivity.onCreate`) belongs off the main thread. Other apps' visibility and notifications are never touched (see
 * [OldAppPolicyCleanup] for what an earlier version left).
 */
class PolicyApplier(context: Context) {
    private val context: Context = context.applicationContext ?: context
    private val dpm: DevicePolicyManager? = try {
        this.context.getSystemService(DevicePolicyManager::class.java)
    } catch (e: Exception) {
        null
    }
    private val admin = ComponentName(this.context, AdminReceiver::class.java)
    private val home = ComponentName(this.context, HomeActivity::class.java)
    private val ownPackage: String = this.context.packageName
    private val state = policyState(this.context)
    private val alarm: MaintenanceAlarmOps = SystemMaintenanceAlarm(this.context)

    /**
     * A fresh plan from the settings: on the main thread only if they are loaded already (else a plan without the
     * setting-dependent parts), elsewhere loaded when needed. Never throws.
     */
    private fun currentPlan(): PolicyPlan = PolicyPlan.of(settingsForCaller(context), Build.VERSION.SDK_INT, ownPackage)

    /** The status items that do not depend on the app lists, in display order. */
    private fun coreIds(plan: PolicyPlan): List<String> = Restrictions.USER_RESTRICTIONS.map(PolicyIds::restriction) +
        PolicyIds.HOME +
        plan.uninstallBlocked.map(PolicyIds::uninstallBlocked) +
        plan.userControlDisabled.orEmpty().map(PolicyIds::userControlDisabled) +
        plan.permissions.map(PolicyIds::permission)

    /** All status items in display order. */
    private fun items(plan: PolicyPlan): List<String> = coreIds(plan) + PolicyIds.CRASH_ESCAPE

    private fun result(id: String, state: PolicyResult.State, plan: PolicyPlan): PolicyResult {
        val managed = !id.startsWith(PolicyIds.restriction("")) || plan.isManaged(id.substringAfter(':'))
        val arg = labelArgFor(id)
        return PolicyResult(id, labelFor(id, arg != null), state, managed, arg)
    }

    fun isDeviceOwner(): Boolean = ownerState() == true

    /** True or false as Device Owner; null if the check failed. */
    fun ownerState(): Boolean? = try {
        checkNotNull(dpm) { "no DevicePolicyManager" }.isDeviceOwnerApp(ownPackage)
    } catch (e: Exception) {
        Log.w(TAG, "isDeviceOwnerApp failed", e)
        null
    }

    /** [enforce] plus the full read-back. For the admin screen and the debug hook; off the main thread. */
    fun apply(): List<PolicyResult> {
        val failed = enforce()
        return status().map { if (it.id in failed) it.copy(state = PolicyResult.State.FAILED) else it }
    }

    /**
     * [enforceCore] unless another operation holds the lock; then null. For the guard's tick and start (on the
     * receivers' thread), which must not wait behind a release or another pass.
     */
    fun tryEnforce(): Set<String>? {
        if (!lock.tryLock()) return null
        return try {
            enforceCoreLocked()
        } finally {
            lock.unlock()
        }
    }

    /**
     * [enforceCore], then the uninstall sweep. Returns the ids whose change failed. Off the main thread: for the admin
     * screen and the debug hook.
     */
    fun enforce(): Set<String> = enforceCore() + sweepUninstallBlocks()

    /**
     * The policy without the uninstall sweep: restrictions, HOME, uninstall blocks, user control and the own grants,
     * changing only what differs. Cheap (about 12 ms as Device Owner on the emulator), so `HomeActivity.onCreate`
     * runs it on the main thread before it reads its permissions. The sweep is requested from [UninstallSweepWork].
     * Returns the ids whose change failed.
     */
    fun enforceCore(): Set<String> = lock.withLock { enforceCoreLocked() }

    private fun enforceCoreLocked(): Set<String> {
        val failed = mutableSetOf<String>()
        val plan = currentPlan()
        // Without settings the skipped items keep their state (an unreadable settings file is reported by the store and
        // in the admin status).
        val checked: (String) -> Boolean = plan::coversCore
        try {
            when (val owner = ownerState()) {
                true -> {
                    // Every path that finds the app Device Owner lets the device values be written again (ignored
                    // while a release runs), so they never stay stopped after the app became Device Owner again.
                    DeviceValueWork.keeper.resumeWrites()
                    enforceAsOwner(dpm!!, failed, plan)
                }
                // Unknown is no "not Device Owner": nothing could be checked, which is a failure of every item.
                null -> failed += coreIds(plan)
                false -> {
                    ownerPeriod.ended()
                    if (forgetOwnerStateWithoutOwner(owner, state)) Log.i(TAG, "state of an earlier owner forgotten")
                    return failed
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "enforce failed", e)
            failed += coreIds(plan)
        }
        dev.eldershell.app.diag.Events.enforced(failed, checked)
        return failed
    }

    private fun enforceAsOwner(dpm: DevicePolicyManager, failed: MutableSet<String>, plan: PolicyPlan) {
        fun attempt(vararg ids: String, block: () -> Unit) {
            try {
                block()
            } catch (e: Exception) {
                Log.w(TAG, "apply ${ids.joinToString()} failed", e)
                failed += ids
            }
        }

        if (endExpiredMaintenance(state, plan.settingsKnown)) dev.eldershell.app.diag.Events.maintenanceExpired()
        syncMaintenanceAlarm()
        val escaped = state.isEscaped()
        val restrictionsOff = escaped || state.isMaintenanceActive()
        // Unknown current state (read failed): add/clear unconditionally, both are idempotent.
        val current = try {
            readRestrictions()
        } catch (e: Exception) {
            Log.w(TAG, "getUserRestrictions failed", e)
            null
        }
        for (key in Restrictions.USER_RESTRICTIONS) {
            attempt(PolicyIds.restriction(key)) {
                val isSet = current?.contains(key)
                // Unknown settings (main thread before the preload): lifting is always safe, adding waits.
                val managed = plan.restrictions[key]
                val wanted = !restrictionsOff && managed == true
                when {
                    !wanted && (restrictionsOff || managed == false) && isSet != false -> dpm.clearUserRestriction(
                        admin,
                        key,
                    )
                    wanted && isSet != true -> dpm.addUserRestriction(admin, key)
                }
            }
        }
        // Set by an earlier version and no longer managed by this one: never wanted.
        for (key in Restrictions.FORMER_USER_RESTRICTIONS) {
            attempt(PolicyIds.restriction(key)) {
                if (current?.contains(key) != false) dpm.clearUserRestriction(admin, key)
            }
        }
        // Not ours (a vendor ROM's or a later OS version's): best effort, never a failure. Only known from the read.
        foreignRestrictions.step(current) { dpm.clearUserRestriction(admin, it) }

        if (escaped) {
            // The escape could not clear the pinned HOME (or not record it): keep trying.
            if (state.isHomeApplied() && !clearPinnedHome(escapeOps(dpm), state)) failed += PolicyIds.HOME
        } else {
            attempt(PolicyIds.HOME) {
                if (!state.isHomeApplied() || resolvedHome() != home) {
                    Log.i(TAG, "pinning HOME (applied=${state.isHomeApplied()} resolved=${resolvedHome()})")
                    dpm.clearPackagePersistentPreferredActivities(admin, ownPackage)
                    dpm.addPersistentPreferredActivity(admin, homeFilter(), home)
                    state.setHomeApplied(true)
                }
            }
        }

        for (pkg in plan.uninstallBlocked) {
            attempt(PolicyIds.uninstallBlocked(pkg)) {
                if (isInstalled(pkg) && !dpm.isUninstallBlocked(admin, pkg)) {
                    // Before the call: a release that swept before taking the lock sweeps again (releaseWithSweepFirst).
                    uninstallBlocksSet++
                    dpm.setUninstallBlocked(admin, pkg, true)
                }
            }
        }
        // Switched off by a setting: lifted (the sweep in [sweepUninstallBlocks] finds the rest).
        for (pkg in plan.uninstallUnwanted) {
            attempt(PolicyIds.uninstallBlocked(pkg)) {
                if (isPresent(pkg) && dpm.isUninstallBlocked(admin, pkg)) dpm.setUninstallBlocked(admin, pkg, false)
            }
        }

        // Only installed packages; a package that appears later is added on the next run.
        plan.userControlDisabled?.let { configured ->
            val wanted = configured.filter(::isInstalled)
            attempt(*configured.map(PolicyIds::userControlDisabled).toTypedArray()) {
                if (dpm.getUserControlDisabledPackages(admin).toSet() != wanted.toSet()) {
                    dpm.setUserControlDisabledPackages(admin, wanted)
                }
            }
        }

        for (permission in plan.permissions) {
            attempt(PolicyIds.permission(permission)) {
                if (!isGrantedByPolicy(dpm, permission)) {
                    val ok = dpm.setPermissionGrantState(
                        admin,
                        ownPackage,
                        permission,
                        DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED,
                    )
                    check(ok) { "setPermissionGrantState returned false" }
                }
            }
        }
        // Switched off by a setting (READ_CALL_LOG with the missed-call markers off), or requested but no longer granted
        // by this version: back to DEFAULT. The permission stays granted, but the user decides again; read from the
        // device, so a process death in between is no matter. Without settings nothing, and the manifest is not read (on
        // the main thread before the preload).
        for (permission in plan.grantsToReset(::requestedRuntimePermissions)) {
            attempt(PolicyIds.permission(permission)) {
                val state = dpm.getPermissionGrantState(admin, ownPackage, permission)
                if (state != DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT) {
                    val ok = dpm.setPermissionGrantState(
                        admin,
                        ownPackage,
                        permission,
                        DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT,
                    )
                    check(ok) { "setPermissionGrantState(DEFAULT) returned false" }
                }
            }
        }

        // Last, only queued: the pass runs on a thread of its own and decides there (Device Owner, settings known, not
        // in maintenance mode or the escape); never a failure of enforce (see DeviceValueRunner, DeviceValueKeeper).
        DeviceValueWork.request(context)
    }

    /**
     * Lifts every uninstall block the plan does not want, found by a sweep over all installed packages (hidden ones
     * included): only a Device Owner can block an uninstall, so each blocked package is one this app blocked, now
     * or in an earlier version or with a setting since changed. Binder calls for every package: off the main thread
     * only ([enforce] and [UninstallSweepWork]). The sweep reads without the core lock, which it takes only to lift
     * something (see [sweepUninstallBlocksWith]). Returns the failed ids; nothing is done without settings.
     */
    fun sweepUninstallBlocks(): Set<String> {
        val start = SystemClock.elapsedRealtime()
        val failed = sweepUninstallBlocksWith(
            isOwner = ::isDeviceOwner,
            wanted = {
                settingsForCaller(context)?.let {
                    PolicyPlan.of(it, Build.VERSION.SDK_INT, ownPackage).uninstallBlocked.toSet()
                }
            },
            blocked = { blockedPackages(checkNotNull(dpm) { "no DevicePolicyManager" }) },
            isBlocked = { dpm!!.isUninstallBlocked(admin, it) },
            unblock = {
                dpm!!.setUninstallBlocked(admin, it, false)
                Log.i(TAG, "uninstall block lifted: $it")
            },
            locked = { body -> lock.withLock(body) },
        )
        Log.i(TAG, "uninstall sweep took ${SystemClock.elapsedRealtime() - start} ms, failed: $failed")
        return failed
    }

    /**
     * Every installed package (hidden ones included) whose uninstall is blocked. Throws if the list of packages cannot
     * be read; a single package that cannot be read is skipped with a warning ([blockedAmong]).
     */
    private fun blockedPackages(dpm: DevicePolicyManager): Set<String> = blockedAmong(
        context.packageManager
            .getInstalledApplications(
                PackageManager.ApplicationInfoFlags.of(PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong()),
            )
            .filter { it.flags and android.content.pm.ApplicationInfo.FLAG_INSTALLED != 0 }
            .map { it.packageName },
    ) { dpm.isUninstallBlocked(admin, it) }

    /** Maintenance mode or the crash-loop escape: the device values are not written. */
    internal fun deviceValuesPaused(): Boolean = state.isEscaped() || state.isMaintenanceActive()

    /**
     * The device values as the admin area shows them (see [DeviceValueKeeper.status]); with unreadable settings the
     * defaults' wishes. Read-only, never waits for a pass, never throws; off the main thread.
     */
    fun deviceValues(): List<DeviceValueStatus> = try {
        val wants = deviceValueWants(settingsForCaller(context) ?: DeviceSettings.DEFAULTS)
        DeviceValueWork.keeper.status(wants, SystemDeviceValueAccess(context))
    } catch (t: Throwable) {
        Log.w(TAG, "device values status failed", t)
        emptyList()
    }

    /**
     * Read-only; off the main thread (it loads the settings when needed). [owner] is the owner check to report against
     * ([ownerState], read now unless given): unknown makes every item FAILED, not "no Device Owner".
     */
    fun status(owner: Boolean? = ownerState()): List<PolicyResult> {
        val plan =
            PolicyPlan.of(settingsForCaller(context) ?: DeviceSettings.DEFAULTS, Build.VERSION.SDK_INT, ownPackage)
        return try {
            val items = items(plan)
            when (val without = stateWithoutOwner(owner)) {
                null -> statusAsOwner(dpm!!, items, plan)
                else -> items.map { result(it, without, plan) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "status failed", e)
            (coreIds(plan) + PolicyIds.CRASH_ESCAPE).map { result(it, PolicyResult.State.FAILED, plan) }
        }
    }

    private fun statusAsOwner(dpm: DevicePolicyManager, items: List<String>, plan: PolicyPlan): List<PolicyResult> {
        val restrictions = try {
            readRestrictions()
        } catch (e: Exception) {
            Log.w(TAG, "getUserRestrictions failed", e)
            null
        }
        val ucd = try {
            dpm.getUserControlDisabledPackages(admin).toSet()
        } catch (e: Exception) {
            Log.w(TAG, "getUserControlDisabledPackages failed", e)
            null
        }
        val homeApplied = state.isHomeApplied()
        val escaped = state.isEscaped()

        fun isActive(id: String): Boolean = when {
            id == PolicyIds.HOME -> homeApplied && resolvedHome() == home
            id == PolicyIds.CRASH_ESCAPE -> escaped
            id.startsWith("restriction:") -> restrictions!!.contains(id.substringAfter(':'))
            id.startsWith("uninstall_blocked:") -> id.substringAfter(':').let {
                isInstalled(it) && dpm.isUninstallBlocked(admin, it)
            }
            id.startsWith("user_control_disabled:") -> id.substringAfter(':').let {
                isInstalled(it) && ucd!!.contains(it)
            }
            id.startsWith("permission:") -> isGrantedByPolicy(dpm, id.substringAfter(':'))
            else -> false
        }

        return items.map { id ->
            val itemState = try {
                if (isActive(id)) PolicyResult.State.ACTIVE else PolicyResult.State.INACTIVE
            } catch (e: Exception) {
                Log.w(TAG, "status $id failed", e)
                PolicyResult.State.FAILED
            }
            result(id, itemState, plan)
        }
    }

    /**
     * Lifts the user restrictions only; HOME, uninstall blocks, user control and grants stay. [durationMillis] null is
     * the configured duration (shorter ones are for the debug hook). An alarm at the end re-applies the policy. False
     * if no window started (not Device Owner for sure, boot count unreadable, the window not stored): then nothing is
     * lifted and nothing re-applied.
     */
    fun startMaintenance(durationMillis: Long? = null): Boolean = lock.withLock {
        try {
            if (!isDeviceOwner()) return false
            val stored = if (durationMillis == null) {
                state.startMaintenance()
            } else {
                state.startMaintenance(durationMillis)
            }
            if (!stored) {
                Log.w(TAG, "maintenance window could not be stored")
                return false
            }
            enforceCoreLocked()
            true
        } catch (e: Exception) {
            Log.w(TAG, "startMaintenance failed", e)
            false
        }
    }

    /**
     * Device Owner was gained ([reason]: `AdminReceiver.onEnabled`, or the home screen saw the app change from no
     * Device Owner to Device Owner): forgets an earlier owner's state on the first gain of the owner period (see
     * [startOwnerPeriod]), then enforces the core policy, both under one hold of the lock. Returns the ids whose change
     * failed. Off the main thread.
     */
    fun startOwnerPeriod(reason: String): Set<String> = lock.withLock {
        try {
            if (ownerState() == true && startOwnerPeriod(state, ownerPeriod)) {
                Log.i(TAG, "owner gained ($reason): state of an earlier owner forgotten")
            }
        } catch (e: Exception) {
            Log.w(TAG, "owner gained: forgetting an earlier owner's state failed", e)
        }
        enforceCoreLocked()
    }

    /**
     * The "Maintenance mode" switch turned off: ends maintenance mode only, never a crash-loop escape, and re-applies
     * the core policy. False if the end could not be stored (then maintenance mode stays as it was).
     */
    fun endMaintenance(): Boolean = lock.withLock { endMaintenanceByHand(state) { enforceCoreLocked() } }

    /**
     * "Turn restrictions back on": ends the crash-loop escape and maintenance mode and re-applies the core policy.
     * False if the end could not be stored (then both stay as they were and nothing is re-applied).
     */
    fun endEscape(): Boolean = lock.withLock { endEscapeByHand(state) { enforceCoreLocked() } }

    /**
     * The automatic end of the crash-loop escape ([dev.eldershell.app.update.EscapeAutoEnd] decided it); see
     * [autoEndEscape], under the lock. Not while "Remove Device Owner" is under way ([DeviceOwnerRelease], set before
     * the release takes the lock). True only if the escape ended.
     */
    fun endEscapeAutomatically(fromVersion: Long, toVersion: Long, nowMillis: Long): Boolean {
        val ops = object : AutoEndOps {
            override fun isDeviceOwner() = DeviceOwnerRelease.ownerUnlessReleasing { ownerState() }
            override fun settingsReadable() = settingsForCaller(context) != null
            override fun enforce() {
                enforceCoreLocked()
            }
        }
        return lock.withLock { autoEndEscape(state, ops, fromVersion, toVersion, nowMillis) }
    }

    /** The note about the last automatic end, while it belongs to the escape that is over; null otherwise. */
    fun escapeAutoEnd(): EscapeAutoEndRecord? = state.autoEnd()

    fun lastEscapeAutoEndTo(): Long? = state.lastAutoEndTo()

    fun escapeVersion(): Long? = state.escapeVersion()

    fun maintenanceActiveOrUnknown(): Boolean? = state.maintenanceActiveOrUnknown()

    fun maintenanceRemainingMillis(): Long = state.maintenanceRemainingMillis()

    /** A maintenance window is stored, running or expired but not yet ended by [enforce]. Reads storage only. */
    fun hasStoredMaintenanceWindow(): Boolean = state.hasStoredWindow()

    /**
     * The maintenance alarm for [firedAt] went off: updates what is known about pending alarms and re-applies the
     * core policy, both under one hold of the lock, so no window can start or end in between.
     */
    fun onMaintenanceAlarmFired(firedAt: Long?): Unit = lock.withLock {
        alarmState = alarmStateAfterFired(alarmState, firedAt)
        enforceCoreLocked()
    }

    /** Runs under the lock, from [enforce] as Device Owner: one alarm while a window is active, none otherwise. */
    private fun syncMaintenanceAlarm() {
        val action =
            maintenanceAlarmAction(state.maintenanceRemainingMillis(), SystemClock.elapsedRealtime(), alarmState)
        try {
            when (action) {
                is AlarmAction.Schedule -> {
                    alarm.schedule(action.elapsed)
                    alarmState = AlarmState.At(action.elapsed)
                    Log.i(TAG, "maintenance alarm set for elapsed=${action.elapsed}")
                }
                AlarmAction.Cancel -> {
                    alarm.cancel()
                    alarmState = AlarmState.None
                }
                AlarmAction.Keep -> Unit
            }
        } catch (e: Exception) {
            // Retried by the next enforce; the guard tick and the home screen's resume still end the window.
            Log.w(TAG, "maintenance alarm $action failed", e)
            alarmState = AlarmState.Unknown
        }
    }

    fun isEscaped(): Boolean = state.isEscaped()

    /** [PolicyState.escapedOrUnknown]: null when the stored escape state could not really be read. Takes no lock. */
    fun escapedOrUnknown(): Boolean? = state.escapedOrUnknown()

    /**
     * Called by the crash handler on the crash that completes a loop, and at process start as the fallback. Makes
     * Settings and another launcher reachable: clears the user restrictions and the persistent HOME under the core
     * lock (waiting at most [lockTimeoutMillis] for it when given). The escape event is written after the lock is
     * released, so a guard tick or an enforce never waits for the event log. Device Owner, uninstall blocks and user
     * control stay. Until [endEscape] (or the automatic end), [enforce] leaves restrictions and HOME off. Returns true
     * if restrictions and HOME are lifted and the escape is recorded (or there is nothing to escape from: not Device
     * Owner); only then may the crash history be cleared.
     */
    fun escapeCrashLoop(lockTimeoutMillis: Long? = null): Boolean {
        // With a timeout (from the crash handler): give up rather than hang a crashing process; the next start retries.
        val locked = if (lockTimeoutMillis == null) {
            lock.lock()
            true
        } else {
            lockForEscape(lock, lockTimeoutMillis)
        }
        if (!locked) {
            Log.w(TAG, "escapeCrashLoop: policy lock busy, left to the next start")
            dev.eldershell.app.diag.Events.escapeStarted(false)
            return false
        }
        // Set only as Device Owner: without it there is nothing to escape from and nothing to record.
        var escapeComplete: Boolean? = null
        val ok = try {
            // Not isDeviceOwner(): it reads a failed lookup as "not Device Owner", which would clear the crash history.
            val manager = dpm
            escapeIfDeviceOwner(
                isDeviceOwner = { checkNotNull(manager) { "no DevicePolicyManager" }.isDeviceOwnerApp(ownPackage) },
                escape = {
                    val ok = escapeCrashLoop(escapeOps(manager!!), state, BuildConfig.VERSION_CODE.toLong())
                    Log.w(TAG, "crash loop: restrictions and HOME lifted, complete=$ok")
                    escapeComplete = ok
                    ok
                },
            )
        } finally {
            lock.unlock()
        }
        escapeComplete?.let { dev.eldershell.app.diag.Events.escapeStarted(it) }
        return ok
    }

    private fun escapeOps(dpm: DevicePolicyManager) = object : EscapeOps {
        override fun clearRestriction(key: String) = dpm.clearUserRestriction(admin, key)
        override fun clearHome() = dpm.clearPackagePersistentPreferredActivities(admin, ownPackage)
        override fun activeRestrictions() = readRestrictions()
    }

    /**
     * The runtime (dangerous) permissions the manifest requests: fixed for the life of the process, so read once.
     * A permission this platform does not define is skipped. Empty if the list cannot be read (then only the code's
     * own list is reset; tried again next time).
     */
    private fun requestedRuntimePermissions(): List<String> = requestedRuntime ?: try {
        val pm = context.packageManager
        val requested = pm.getPackageInfo(ownPackage, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        requested.filter {
            try {
                pm.getPermissionInfo(it, 0).protection == android.content.pm.PermissionInfo.PROTECTION_DANGEROUS
            } catch (e: PackageManager.NameNotFoundException) {
                false
            }
        }.also { requestedRuntime = it }
    } catch (e: Exception) {
        Log.w(TAG, "requested permissions unreadable: ${e.javaClass.simpleName}")
        emptyList()
    }

    /**
     * Removes every policy this app set and only then gives up Device Owner. If any cleanup step fails, Device
     * Owner is kept so the user can retry; see [releaseDeviceOwner]. Before that, one more run of the clean-up of what
     * an earlier version left on other apps ([OldAppPolicyCleanup.runForRelease], waited for a few seconds at most):
     * afterwards nothing could undo it. Its outcome is logged and never keeps Device Owner. Off the main thread.
     * [DeviceOwnerRelease] is set for the whole call, so no update install is committed meanwhile.
     */
    fun releaseDeviceOwner(): ReleaseResult = DeviceOwnerRelease.during { releaseDeviceOwnerNow() }

    private fun releaseDeviceOwnerNow(): ReleaseResult {
        when (ownerState()) {
            true -> Unit
            false -> return ReleaseResult(released = false, failedSteps = emptyList())
            null -> return ReleaseResult(released = false, failedSteps = listOf(failedStep(PolicyIds.DEVICE_OWNER)))
        }
        // From here on the device values thread writes nothing (also no font size, which would recreate the home
        // screen in the middle of the release); it writes again only if the release does not go through.
        if (!DeviceValueWork.keeper.stopWrites(DEVICE_VALUE_WRITE_WAIT_MILLIS)) {
            Log.w(TAG, "release: a device value write was still under way")
        }
        var released = false
        try {
            if (!OldAppPolicyCleanup.runForRelease(context)) {
                Log.w(TAG, "release: old app policies not completely cleaned up")
            }
            val manager = dpm
            val outcome = releaseWithSweepFirst(
                blocksSet = { uninstallBlocksSet },
                sweep = { blockedPackages(checkNotNull(manager) { "no DevicePolicyManager" }) },
                lock = lock,
            ) { sweep -> releaseCoreLocked(sweep) }
            released = outcome.released
            if (outcome.failedIds.isNotEmpty()) Log.w(TAG, "release: failed steps ${outcome.failedIds}")
            return ReleaseResult(released = outcome.released, failedSteps = outcome.failedIds.map(::failedStep))
        } finally {
            if (released) ownerPeriod.ended()
            DeviceValueWork.keeper.releaseEnded(released)
        }
    }

    private fun failedStep(id: String): PolicyResult {
        val arg = labelArgFor(id)
        return PolicyResult(id, labelFor(id, arg != null), PolicyResult.State.FAILED, labelArg = arg)
    }

    /**
     * Everything the release must lift besides the plan: the default list and every blocked package a sweep finds.
     * A sweep that cannot run falls back to the configured packages and is recorded as a warning event: a block it
     * would have found stays behind, but a release that could never go through would be worse.
     */
    private fun uninstallBlockedForRelease(plan: PolicyPlan, sweep: () -> Set<String>): List<String> {
        val (targets, complete) = plan.releaseUninstallTargets(sweep = sweep)
        if (!complete) {
            dev.eldershell.app.diag.Events.record(
                dev.eldershell.app.diag.EventKind.ENFORCE_FAILED,
                "release: uninstall sweep failed, configured packages only",
            )
        }
        return targets
    }

    private fun releaseCoreLocked(sweep: () -> Set<String>): ReleaseOutcome {
        when (ownerState()) {
            true -> Unit
            false -> return ReleaseOutcome(released = false, failedIds = emptyList())
            null -> return ReleaseOutcome(released = false, failedIds = listOf(PolicyIds.DEVICE_OWNER))
        }
        val outcome = try {
            // The settings only add to what is lifted; without them the defaults and the sweep still cover it.
            val plan =
                PolicyPlan.of(settingsForCaller(context) ?: DeviceSettings.DEFAULTS, Build.VERSION.SDK_INT, ownPackage)
            val uninstallBlocked = uninstallBlockedForRelease(plan, sweep)
            releaseDeviceOwner(
                ops = DpmReleaseOps(dpm!!),
                restrictions = Restrictions.OWN_RESTRICTIONS,
                uninstallBlocked = uninstallBlocked,
                userControlDisabled = plan.userControlDisabled.orEmpty(),
                permissions = (PolicyPlan.allSelfGranted(Build.VERSION.SDK_INT) + requestedRuntimePermissions())
                    .distinct(),
            )
        } catch (e: Exception) {
            Log.w(TAG, "release failed", e)
            ReleaseOutcome(released = false, failedIds = listOf(PolicyIds.DEVICE_OWNER))
        }
        // enforce() does nothing without Device Owner, so it would never cancel a pending maintenance alarm.
        if (outcome.released) {
            try {
                alarm.cancel()
                alarmState = AlarmState.None
            } catch (e: Exception) {
                Log.w(TAG, "release: cancelling the maintenance alarm failed", e)
            }
        }
        return outcome
    }

    // Read-back ids can name packages that are not configured (user control) or the generic user-control id.
    // [named]: the id's package has a name ([labelArgFor]), so the label that takes it.
    private fun labelFor(id: String, named: Boolean): Int = when {
        id == PolicyIds.HOME -> R.string.policy_home
        id == PolicyIds.CRASH_ESCAPE -> R.string.policy_crash_escape
        id == PolicyIds.LOCAL_STATE -> R.string.policy_release_local_state
        id == PolicyIds.DEVICE_OWNER -> R.string.policy_release_device_owner
        id == PolicyIds.UNINSTALL_SWEEP -> R.string.policy_uninstall_other
        id.startsWith(PolicyIds.USER_CONTROL_DISABLED + ":") -> userControlLabel(id.substringAfter(':'), named)
        id.startsWith(PolicyIds.USER_CONTROL_DISABLED) -> R.string.policy_user_control_other
        id.startsWith("uninstall_blocked:") -> uninstallLabel(id.substringAfter(':'), named)
        id.startsWith("restriction:") -> restrictionLabel(id.substringAfter(':'))
        id.startsWith("permission:") -> permissionLabel(id.substringAfter(':'))
        else -> R.string.policy_release_device_owner
    }

    private inner class DpmReleaseOps(private val dpm: DevicePolicyManager) : ReleaseOps {
        override fun clearRestriction(key: String) = dpm.clearUserRestriction(admin, key)
        override fun activeRestrictions() = readRestrictions()
        override fun clearHome() {
            dpm.clearPackagePersistentPreferredActivities(admin, ownPackage)
        }

        // Also a hidden package: getPackageInfo reports one as not installed, and its block would stay.
        override fun isPresent(pkg: String) = isPackagePresent(context.packageManager, pkg)
        override fun isUninstallBlocked(pkg: String) = dpm.isUninstallBlocked(admin, pkg)
        override fun unblockUninstall(pkg: String) = dpm.setUninstallBlocked(admin, pkg, false)
        override fun clearUserControlDisabled() = dpm.setUserControlDisabledPackages(admin, emptyList())
        override fun userControlDisabled(): List<String> = dpm.getUserControlDisabledPackages(admin)

        override fun isGrantDefault(permission: String) = dpm.getPermissionGrantState(admin, ownPackage, permission) ==
            DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT

        // DEFAULT keeps the permission granted but lets the user change it again.
        override fun resetGrant(permission: String) = dpm.setPermissionGrantState(
            admin,
            ownPackage,
            permission,
            DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT,
        )

        // One write; if it fails, the next enforce without Device Owner forgets it (forgetOwnerStateWithoutOwner).
        override fun clearLocalState(): Boolean = state.clearOwnerState()

        // Deprecated without a replacement for a Device Owner releasing itself; it worked on Android 15 (spike F1/F4).
        @Suppress("DEPRECATION")
        override fun clearDeviceOwner() = dpm.clearDeviceOwnerApp(ownPackage)

        override fun isDeviceOwner() = ownerState()
    }

    private fun isGrantedByPolicy(dpm: DevicePolicyManager, permission: String) =
        dpm.getPermissionGrantState(admin, ownPackage, permission) ==
            DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED &&
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun readRestrictions(): Set<String> {
        val bundle = dpm!!.getUserRestrictions(admin)
        return bundle.keySet().filter { bundle.getBoolean(it) }.toSet()
    }

    private fun homeFilter() = IntentFilter(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_HOME)
        addCategory(Intent.CATEGORY_DEFAULT)
    }

    private fun resolvedHome(): ComponentName? {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        // Before the first unlock HomeActivity (not direct-boot aware) is filtered out by default, which made every
        // enforce() re-pin HOME while the phone sat locked.
        val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_DIRECT_BOOT_AWARE or
            PackageManager.MATCH_DIRECT_BOOT_UNAWARE
        val info = context.packageManager.resolveActivity(intent, flags)?.activityInfo
        return info?.let { ComponentName(it.packageName, it.name) }
    }

    /** Installed for this user, hidden or not; false if unknown. */
    private fun isPresent(pkg: String) = try {
        isPackagePresent(context.packageManager, pkg)
    } catch (e: Exception) {
        false
    }

    private fun isInstalled(pkg: String) = try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    private fun uninstallLabel(pkg: String, named: Boolean) = when {
        pkg == ownPackage -> R.string.policy_uninstall_self
        named -> R.string.policy_uninstall_app
        else -> R.string.policy_uninstall_other
    }

    private fun userControlLabel(pkg: String, named: Boolean) = when {
        pkg == ownPackage -> R.string.policy_user_control_self
        named -> R.string.policy_user_control_app
        else -> R.string.policy_user_control_other
    }

    /** The app name for the label of [id] (see [PolicyResult.labelArg]). */
    private fun labelArgFor(id: String): String? = when {
        id.startsWith(PolicyIds.USER_CONTROL_DISABLED + ":") || id.startsWith("uninstall_blocked:") ->
            id.substringAfter(':').takeIf { it != ownPackage }?.let(::appName)
        else -> null
    }

    /**
     * The name of [pkg] if it is the default or the chosen home app: Signal's own, else the one stored when it was
     * chosen (the package name if there is none). Null for any other package. Never throws.
     */
    private fun appName(pkg: String): String? = try {
        val settings = settingsForCaller(context)
        when {
            pkg == Config.SIGNAL_PACKAGE -> context.getString(R.string.app_signal)
            settings != null && pkg == settings.homeApp -> settings.homeAppName.ifEmpty { pkg }
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val TAG = "ElderShellPolicy"

        /** Process-wide, so a restriction that is not ours is tried and reported once per process. */
        private val foreignRestrictions = ForeignRestrictionCleaner { keys ->
            Log.w(TAG, "restrictions not set by this app stay: $keys")
            dev.eldershell.app.diag.Events.record(
                dev.eldershell.app.diag.EventKind.ENFORCE_FAILED,
                "restrictions not set by this app could not be cleared (ignored): ${keys.joinToString()}",
            )
        }

        /** The core policy lock. Process-wide: every PolicyApplier instance shares it. */
        private val lock = ReentrantLock()

        /** Process-wide: see [OwnerPeriod]. */
        private val ownerPeriod = OwnerPeriod()

        /** `AdminReceiver.onDisabled`: the app is no Device Owner any more, the next gain starts a new owner period. */
        fun ownerPeriodEnded() = ownerPeriod.ended()

        /** See [requestedRuntimePermissions]; null until read. */
        @Volatile private var requestedRuntime: List<String>? = null

        /** How long the release waits for a device value write that is already under way. */
        private const val DEVICE_VALUE_WRITE_WAIT_MILLIS = 5_000L

        /**
         * Raised under [lock] right before enforce blocks an uninstall; the release compares it around its sweep
         * (see [releaseWithSweepFirst]).
         */
        @Volatile private var uninstallBlocksSet = 0L

        /** Guarded by [lock]. Process-wide, so a new process schedules the alarm again if a window is active. */
        private var alarmState: AlarmState = AlarmState.Unknown

        /** The label of a user restriction's policy row, e.g. "Airplane mode blocked". */
        fun restrictionLabel(key: String) = when (key) {
            Restrictions.AIRPLANE_MODE -> R.string.policy_airplane_mode
            Restrictions.CONFIG_MOBILE_NETWORKS -> R.string.policy_mobile_networks
            Restrictions.CONFIG_WIFI -> R.string.policy_wifi
            Restrictions.CHANGE_WIFI_STATE -> R.string.policy_wifi_state
            Restrictions.FACTORY_RESET -> R.string.policy_factory_reset
            Restrictions.SAFE_BOOT -> R.string.policy_safe_boot
            Restrictions.ADD_USER -> R.string.policy_add_user
            Restrictions.CONFIG_LOCALE -> R.string.policy_locale
            else -> R.string.policy_restriction_other
        }

        private fun permissionLabel(permission: String) = when (permission) {
            Restrictions.READ_CONTACTS -> R.string.policy_permission_contacts
            Restrictions.CALL_PHONE -> R.string.policy_permission_call
            Restrictions.POST_NOTIFICATIONS -> R.string.policy_permission_notifications
            Restrictions.READ_PHONE_STATE -> R.string.policy_permission_phone_state
            Restrictions.READ_CALL_LOG -> R.string.policy_permission_call_log
            else -> R.string.policy_permission_other
        }
    }
}

/**
 * The uninstall sweep of [PolicyApplier.sweepUninstallBlocks]. Reads the [blocked] packages and the [wanted] ones
 * without the core lock, so the usual case (nothing to lift) never makes `HomeActivity.onCreate` or the crash escape
 * wait for a sweep of every package. Only to lift something it takes the lock ([locked]) and checks again inside:
 * still Device Owner, still unwanted with fresh settings, still blocked. [wanted] is null without settings: then
 * nothing is lifted and the sweep counts as failed. Returns the failed ids; never throws.
 */
internal fun sweepUninstallBlocksWith(
    isOwner: () -> Boolean,
    wanted: () -> Set<String>?,
    blocked: () -> Set<String>,
    isBlocked: (String) -> Boolean,
    unblock: (String) -> Unit,
    locked: (() -> Set<String>) -> Set<String>,
): Set<String> = try {
    if (!isOwner()) {
        emptySet()
    } else {
        val wantedBefore = wanted()
        if (wantedBefore == null) {
            setOf(PolicyIds.UNINSTALL_SWEEP)
        } else {
            val unwanted = blocked() - wantedBefore
            if (unwanted.isEmpty()) {
                emptySet()
            } else {
                locked {
                    val wantedNow = if (isOwner()) wanted() else return@locked emptySet()
                    if (wantedNow == null) return@locked setOf(PolicyIds.UNINSTALL_SWEEP)
                    val failed = linkedSetOf<String>()
                    for (pkg in unwanted - wantedNow) {
                        try {
                            if (isBlocked(pkg)) unblock(pkg)
                        } catch (e: Exception) {
                            logWarning("lifting the uninstall block of $pkg failed", e)
                            failed += PolicyIds.uninstallBlocked(pkg)
                        }
                    }
                    failed
                }
            }
        }
    }
} catch (e: Exception) {
    logWarning("uninstall sweep failed", e)
    setOf(PolicyIds.UNINSTALL_SWEEP)
}

/**
 * The packages of [installed] whose uninstall [isBlocked]. One that cannot be read is skipped and logged as a
 * warning: a single broken package must not stop the sweep or the release.
 */
internal fun blockedAmong(installed: List<String>, isBlocked: (String) -> Boolean): Set<String> {
    val unreadable = mutableListOf<String>()
    val blocked = installed.filterTo(LinkedHashSet()) { pkg ->
        try {
            isBlocked(pkg)
        } catch (e: Exception) {
            unreadable += "$pkg (${e.javaClass.simpleName})"
            false
        }
    }
    if (unreadable.isNotEmpty()) logWarning("uninstall sweep: unreadable packages skipped: $unreadable")
    return blocked
}

/**
 * Installed for this user, hidden or not. `getPackageInfo(pkg, 0)` treats a hidden app as not installed; an app
 * uninstalled for this user with `pm uninstall -k --user 0` is still known with MATCH_UNINSTALLED_PACKAGES but lacks
 * FLAG_INSTALLED. Throws on other errors.
 */
fun isPackagePresent(pm: PackageManager, pkg: String): Boolean = try {
    val info = pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
    info.flags and android.content.pm.ApplicationInfo.FLAG_INSTALLED != 0
} catch (e: PackageManager.NameNotFoundException) {
    false
}

/**
 * What every policy item reports without a usable owner check: [PolicyResult.State.NOT_DEVICE_OWNER] when the app is
 * definitely no Device Owner, [PolicyResult.State.FAILED] when the check failed (nothing is known, so nothing may read
 * as "no Device Owner"); null as Device Owner, when each item is read on its own.
 */
fun stateWithoutOwner(owner: Boolean?): PolicyResult.State? = when (owner) {
    true -> null
    false -> PolicyResult.State.NOT_DEVICE_OWNER
    null -> PolicyResult.State.FAILED
}

/**
 * Whether "Remove Device Owner" ([PolicyApplier.releaseDeviceOwner]) is under way in this process: the updater commits
 * no install meanwhile (`update.UpdateGate`), which would end the process in the middle of the release. Readable from
 * any thread without [PolicyApplier]'s lock; a count, so overlapping releases keep it set until the last one ends.
 */
object DeviceOwnerRelease {
    private val running = java.util.concurrent.atomic.AtomicInteger()

    fun inProgress(): Boolean = running.get() > 0

    /**
     * Device Owner for sure ([ownerState] true) and no release under way: what the automatic end of the crash-loop
     * escape needs before it re-applies the restrictions.
     */
    fun ownerUnlessReleasing(ownerState: () -> Boolean?): Boolean = !inProgress() && ownerState() == true

    fun <T> during(block: () -> T): T {
        running.incrementAndGet()
        try {
            return block()
        } finally {
            running.decrementAndGet()
        }
    }
}
