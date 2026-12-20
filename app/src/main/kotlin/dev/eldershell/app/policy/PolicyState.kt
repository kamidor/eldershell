package dev.eldershell.app.policy

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import android.util.Log

/** Small persistent key-value store. Never throws: unreadable entries read as missing and are removed. */
interface KeyValueStore {
    fun getLong(key: String): Long?
    fun putLong(key: String, value: Long): Boolean
    fun getString(key: String): String?
    fun putString(key: String, value: String): Boolean
    fun remove(vararg keys: String): Boolean

    /** Writes all entries in one commit, so related keys are never half-written. Values: Long or String. */
    fun putAll(values: Map<String, Any>): Boolean

    /**
     * Writes [values] and removes [removals] in one commit: all of it or nothing. The default refuses (false, nothing
     * changed): only a store that can do it in one commit overrides it.
     */
    fun putAllAndRemove(values: Map<String, Any>, removals: Set<String>): Boolean = false

    /**
     * Like [getLong], but for decisions that must not guess: throws if the value cannot be read (the store is not
     * available, the entry has another type) instead of reading it as missing, and removes nothing. Null only if
     * nothing is stored. The default suits stores without read errors of their own.
     */
    fun getLongOrThrow(key: String): Long? = getLong(key)

    /** Like [getLongOrThrow], for a String: a read error throws instead of reading as missing. */
    fun getStringOrThrow(key: String): String? = getString(key)

    /** Loads the store from disk if it is not loaded yet; reads only, changes nothing. */
    fun preload() = Unit
}

/**
 * Makes any [KeyValueStore] keep the "never throws" promise: a throwing read counts as missing, a throwing write
 * as failed. The policy and guard state wrap their store in this.
 */
class SafeStore(private val inner: KeyValueStore) : KeyValueStore {
    override fun getLong(key: String) = guard("read $key", null) { inner.getLong(key) }
    override fun getString(key: String) = guard("read $key", null) { inner.getString(key) }
    override fun putLong(key: String, value: Long) = guard("write $key", false) { inner.putLong(key, value) }
    override fun putString(key: String, value: String) = guard("write $key", false) { inner.putString(key, value) }
    override fun remove(vararg keys: String) = guard("remove", false) { inner.remove(*keys) }
    override fun putAll(values: Map<String, Any>) = guard("write ${values.keys}", false) { inner.putAll(values) }
    override fun putAllAndRemove(values: Map<String, Any>, removals: Set<String>) =
        guard("write ${values.keys}, remove", false) { inner.putAllAndRemove(values, removals) }
    override fun preload() = guard("preload", Unit) { inner.preload() }

    /** Not guarded: telling a read error from "missing" is its purpose. */
    override fun getLongOrThrow(key: String): Long? = inner.getLongOrThrow(key)

    /** Not guarded either, for the same reason. */
    override fun getStringOrThrow(key: String): String? = inner.getStringOrThrow(key)

    private inline fun <T> guard(what: String, fallback: T, block: () -> T): T = try {
        block()
    } catch (t: Throwable) {
        logWarning("store: $what failed (${t.javaClass.simpleName})")
        fallback
    }
}

interface BootClock {
    fun elapsedRealtime(): Long

    /** `Settings.Global.BOOT_COUNT`, or null if it cannot be read. */
    fun bootCount(): Int?
}

/**
 * Never-throwing [BootClock]. An unreadable boot count is null, which makes every boot-bound value (maintenance,
 * crash log, guard times) count as stale: fail closed. An unreadable elapsed time reads as 0.
 */
class SafeClock(private val inner: BootClock) : BootClock {
    override fun elapsedRealtime(): Long = try {
        inner.elapsedRealtime()
    } catch (t: Throwable) {
        logWarning("clock: elapsedRealtime failed", t)
        0
    }

    /** Like [elapsedRealtime], but null where that reads 0 because the clock failed. */
    fun elapsedRealtimeOrNull(): Long? = try {
        inner.elapsedRealtime()
    } catch (t: Throwable) {
        logWarning("clock: elapsedRealtime failed", t)
        null
    }

    override fun bootCount(): Int? = try {
        inner.bootCount()
    } catch (t: Throwable) {
        logWarning("clock: bootCount failed", t)
        null
    }
}

/** Log.w that cannot throw, also not in JVM unit tests (where android.util.Log is a stub that throws). */
internal fun logWarning(message: String, t: Throwable? = null) {
    try {
        Log.w("ElderShellPolicy", message, t)
    } catch (ignored: Throwable) {
    }
}

/**
 * Remaining maintenance time. The deadline is in `elapsedRealtime` of the boot it was set in, so clock changes do
 * not matter and a reboot (other boot count, or none readable) ends maintenance. Anything implausible (negative,
 * longer than [maxMillis]) counts as expired: fail closed means the restrictions come back.
 */
fun maintenanceRemaining(deadline: Long?, boot: Long?, now: Long, currentBoot: Int?, maxMillis: Long): Long {
    if (deadline == null || boot == null || currentBoot == null) return 0
    if (deadline <= 0 || boot < 0 || boot != currentBoot.toLong()) return 0
    val remaining = deadline - now
    return if (remaining in 1..maxMillis) remaining else 0
}

/** Persistent policy bookkeeping: maintenance window, HOME-applied flag, crash-loop escape flag. Never throws. */
class PolicyState(store: KeyValueStore, clock: BootClock, private val maxDurationMillis: Long) {
    private val raw = store
    private val store = SafeStore(store)
    private val clock = SafeClock(clock)

    /**
     * Returns false if the window could not be stored (e.g. boot count unreadable): then there is no new window. A
     * write that fails on disk is undone in memory (SharedPreferences keeps it there), so this process acts on what
     * the next start reads: the window as it was before.
     */
    fun startMaintenance(durationMillis: Long = maxDurationMillis): Boolean {
        val duration = durationMillis.coerceIn(0, maxDurationMillis)
        val boot = clock.bootCount()
        if (boot == null || duration == 0L) {
            endMaintenance()
            return false
        }
        val before = listOf(DEADLINE, BOOT).mapNotNull { key -> store.getLong(key)?.let { key to it } }.toMap()
        if (store.putAll(mapOf(DEADLINE to clock.elapsedRealtime() + duration, BOOT to boot.toLong()))) return true
        val absent = listOf(DEADLINE, BOOT).filter { it !in before }
        if (absent.isNotEmpty()) store.remove(*absent.toTypedArray())
        if (before.isNotEmpty()) store.putAll(before)
        logWarning("store: maintenance window not stored, the previous one kept")
        return false
    }

    /** Ends the window in one write; if that write fails, the window stays as before (see [removeOrKeep]). */
    fun endMaintenance(): Boolean = removeOrKeep(DEADLINE, BOOT)

    fun maintenanceRemainingMillis(): Long = maintenanceRemaining(
        store.getLong(DEADLINE),
        store.getLong(BOOT),
        clock.elapsedRealtime(),
        clock.bootCount(),
        maxDurationMillis,
    )

    fun isMaintenanceActive(): Boolean = maintenanceRemainingMillis() > 0

    /**
     * Whether maintenance mode is on, or null if that cannot be told (the store or the window unreadable, or the boot
     * count). Unlike [isMaintenanceActive], which reads "unreadable" as "off", for decisions that must not guess. A
     * file that Android could not parse at all loads as empty and reads as "off": that case cannot be told apart.
     */
    fun maintenanceActiveOrUnknown(): Boolean? = try {
        val deadline = raw.getLongOrThrow(DEADLINE)
        val boot = raw.getLongOrThrow(BOOT)
        if (deadline == null && boot == null) {
            false
        } else {
            val bootNow = clock.bootCount()
            if (bootNow == null) {
                null
            } else {
                maintenanceRemaining(deadline, boot, clock.elapsedRealtime(), bootNow, maxDurationMillis) > 0
            }
        }
    } catch (t: Throwable) {
        logWarning("store: maintenance window unreadable", t)
        null
    }

    /** A window is stored, active or not (an expired one stays until [clearIfExpired]). */
    fun hasStoredWindow(): Boolean = store.getLong(DEADLINE) != null || store.getLong(BOOT) != null

    /** Forgets an expired or implausible window. Returns true if one was stored and is now forgotten. */
    fun clearIfExpired(): Boolean {
        if (!hasStoredWindow()) return false
        if (isMaintenanceActive()) return false
        return endMaintenance()
    }

    fun isHomeApplied(): Boolean = store.getLong(HOME_APPLIED) == 1L

    /** Writes only on a change. */
    fun setHomeApplied(applied: Boolean): Boolean = when {
        applied == isHomeApplied() -> true
        applied -> store.putLong(HOME_APPLIED, 1)
        else -> store.remove(HOME_APPLIED)
    }

    fun isEscaped(): Boolean = store.getLong(ESCAPED) == 1L

    /**
     * Whether the crash-loop escape is active, or null if that cannot be told (the store unavailable, the value of
     * another type). Unlike [isEscaped], which reads "unreadable" as "not escaped", for decisions that must not
     * guess; removes nothing. A file that Android could not parse at all loads as empty and reads as false.
     */
    fun escapedOrUnknown(): Boolean? = try {
        raw.getLongOrThrow(ESCAPED) == 1L
    } catch (t: Throwable) {
        logWarning("store: escape state unreadable (${t.javaClass.simpleName})")
        null
    }

    /**
     * Marks or ends the escape. On every escape (also one while already escaped) [versionCode], the version that
     * crashed, is stored in the same write; if that write fails, the escape is still marked, without a version (then
     * it never ends automatically). Ending removes both in one write.
     */
    fun setEscaped(escaped: Boolean, versionCode: Long? = null): Boolean {
        if (!escaped) return store.remove(ESCAPED, ESCAPE_VERSION)
        if (versionCode != null && store.putAll(mapOf(ESCAPED to 1L, ESCAPE_VERSION to versionCode))) return true
        store.remove(ESCAPE_VERSION)
        return store.putLong(ESCAPED, 1)
    }

    /**
     * Puts back an escape mark that a failed [setEscaped] (false) took away in memory, with its version. Unlike
     * [setEscaped] it never drops the version when the write fails: a failed commit still leaves this process (and
     * the next successful commit of the file) with what was written here.
     */
    fun restoreEscaped(versionCode: Long): Boolean = store.putAll(mapOf(ESCAPED to 1L, ESCAPE_VERSION to versionCode))

    /** The version that crashed when the escape last fired; null if none is recorded or no escape is active. */
    fun escapeVersion(): Long? = if (isEscaped()) store.getLong(ESCAPE_VERSION) else null

    /**
     * Ends the escape and maintenance mode by hand ("Turn restrictions back on") in one write. Ending an escape also
     * hides the note about an earlier automatic end ([autoEnd]), which belongs to an escape that is over;
     * [lastAutoEndTo] stays. If the write fails, everything stays as before (see [removeOrKeep]) and false is returned.
     */
    fun endMaintenanceAndEscape(): Boolean {
        val keys =
            listOf(DEADLINE, BOOT, ESCAPED, ESCAPE_VERSION) + if (isEscaped()) listOf(AUTO_END_AT) else emptyList()
        return removeOrKeep(*keys.toTypedArray())
    }

    /** Something only a Device Owner stores is kept: a maintenance window, the HOME flag, the escape or its note. */
    fun hasOwnerState(): Boolean = OWNER_KEYS.any { store.getLong(it) != null }

    /**
     * Forgets everything only a Device Owner stores ([hasOwnerState]; [lastAutoEndTo] included) in one write: after
     * the release, or when the app is found to be no Device Owner. If the write fails, everything stays as before.
     */
    fun clearOwnerState(): Boolean = removeOrKeep(*OWNER_KEYS.toTypedArray())

    /**
     * Removes [keys] in one write. Android's SharedPreferences drops the keys from what this process reads even when
     * the write to disk fails, so a failed write puts the values back (in memory; on disk they are still there): the
     * process then acts on what the next start reads, never on a change that was not stored. All keys hold Longs.
     */
    private fun removeOrKeep(vararg keys: String): Boolean {
        val before = keys.mapNotNull { key -> store.getLong(key)?.let { key to it } }.toMap()
        if (store.remove(*keys)) return true
        if (before.isNotEmpty()) store.putAll(before)
        logWarning("store: removing ${keys.toList()} failed, kept")
        return false
    }

    /** The last automatic end of the escape for the admin area: when, from which version, to which; null if none. */
    fun autoEnd(): EscapeAutoEndRecord? {
        val at = store.getLong(AUTO_END_AT) ?: return null
        val from = store.getLong(AUTO_END_FROM) ?: return null
        val to = store.getLong(AUTO_END_TO) ?: return null
        return EscapeAutoEndRecord(at, from, to)
    }

    /** The version the escape last ended automatically for (one leg of the loop bound); null if never. */
    fun lastAutoEndTo(): Long? = store.getLong(AUTO_END_TO)

    fun setAutoEnd(record: EscapeAutoEndRecord): Boolean = store.putAll(
        mapOf(AUTO_END_AT to record.atMillis, AUTO_END_FROM to record.fromVersion, AUTO_END_TO to record.toVersion),
    )

    fun clearAutoEnd(): Boolean = store.remove(AUTO_END_AT, AUTO_END_FROM, AUTO_END_TO)

    private companion object {
        const val DEADLINE = "maintenance_deadline_elapsed"
        const val BOOT = "maintenance_boot_count"
        const val HOME_APPLIED = "home_applied"
        const val ESCAPED = "crash_escaped"
        const val ESCAPE_VERSION = "crash_escape_version"
        const val AUTO_END_AT = "crash_escape_auto_end_at"
        const val AUTO_END_FROM = "crash_escape_auto_end_from"
        const val AUTO_END_TO = "crash_escape_auto_end_to"
        val OWNER_KEYS =
            listOf(DEADLINE, BOOT, HOME_APPLIED, ESCAPED, ESCAPE_VERSION, AUTO_END_AT, AUTO_END_FROM, AUTO_END_TO)
    }
}

/**
 * Device-protected storage, so the state is readable before the first unlock after boot. An unreadable value reads
 * as missing and is dropped. A corrupt file loads as empty (Android's SharedPreferencesImpl): nothing stored here may
 * be such that "missing" is the unsafe reading.
 */
class DeviceProtectedStore(private val context: Context, private val name: String = "policy") : KeyValueStore {
    @Volatile private var opened: SharedPreferences? = null

    /** False if the file cannot be opened now; then every read is "missing" and every write fails. */
    fun isAvailable(): Boolean = prefs != null

    /** Opened on first use; a failed open is tried again next time rather than remembered. */
    private val prefs: SharedPreferences?
        get() = opened ?: try {
            context.createDeviceProtectedStorageContext().getSharedPreferences(name, Context.MODE_PRIVATE).also {
                opened =
                    it
            }
        } catch (e: Exception) {
            Log.w(TAG, "device-protected prefs unavailable (${e.javaClass.simpleName})")
            null
        }

    override fun getLong(key: String): Long? = read(key) { it.getLong(key, 0) }

    override fun getLongOrThrow(key: String): Long? {
        val p = prefs ?: throw IllegalStateException("prefs unavailable")
        return if (p.contains(key)) p.getLong(key, 0) else null
    }
    override fun getString(key: String): String? = read(key) { it.getString(key, null) }

    /** Reads directly: a read error throws and the entry stays (unlike [getString], which drops it). */
    override fun getStringOrThrow(key: String): String? {
        val p = prefs ?: throw IllegalStateException("prefs unavailable")
        return p.getString(key, null)
    }
    override fun putLong(key: String, value: Long) = write { it.putLong(key, value) }
    override fun putString(key: String, value: String) = write { it.putString(key, value) }
    override fun remove(vararg keys: String) = write { editor -> keys.forEach { editor.remove(it) } }
    override fun putAll(values: Map<String, Any>) = write { editor ->
        for ((key, value) in values) {
            when (value) {
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
                else -> throw IllegalArgumentException("unsupported type for $key")
            }
        }
    }

    // contains() waits for the file to be loaded and reads nothing that could be of the wrong type.
    override fun preload() {
        try {
            prefs?.contains(PRELOAD_KEY)
        } catch (e: Exception) {
            Log.w(TAG, "device-protected prefs not loaded", e)
        }
    }

    private fun <T> read(key: String, get: (SharedPreferences) -> T): T? {
        val p = prefs ?: return null
        return try {
            if (p.contains(key)) get(p) else null
        } catch (e: Exception) {
            // Wrong type or otherwise unreadable: treat as missing and drop it.
            Log.w(TAG, "unreadable pref $key, removing (${e.javaClass.simpleName})")
            remove(key)
            null
        }
    }

    private fun write(change: (SharedPreferences.Editor) -> Unit): Boolean {
        val p = prefs ?: return false
        return try {
            val editor = p.edit()
            change(editor)
            editor.commit()
        } catch (e: Exception) {
            Log.w(TAG, "pref write failed (${e.javaClass.simpleName})")
            false
        }
    }

    private companion object {
        const val TAG = "ElderShellPolicy"
        const val PRELOAD_KEY = "preload"
    }
}

/**
 * The system clock. The boot count cannot change while the process lives (a reboot ends it), so the first successful
 * read is kept for the process: the crash handler gets it without a call to the settings provider once
 * `installCrashRecorder` has read it at process start.
 */
class SystemBootClock(private val context: Context) : BootClock {
    override fun elapsedRealtime(): Long = SystemClock.elapsedRealtime()

    override fun bootCount(): Int? = cachedBootCount ?: try {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT).also { cachedBootCount = it }
    } catch (e: Exception) {
        null
    }

    private companion object {
        @Volatile var cachedBootCount: Int? = null
    }
}

/** The crash-loop escape ended automatically at [atMillis] (wall clock): [fromVersion] crashed, [toVersion] replaced it. */
data class EscapeAutoEndRecord(val atMillis: Long, val fromVersion: Long, val toVersion: Long)

/** What the automatic end of the escape needs besides the policy state. Implementations may throw. */
interface AutoEndOps {
    /** True only if this app is Device Owner for sure (a failed lookup is false). */
    fun isDeviceOwner(): Boolean

    /** The per-device settings can be read: without them the restrictions would come back incomplete. */
    fun settingsReadable(): Boolean

    /** Re-applies the core policy (restrictions, pinned HOME). */
    fun enforce()
}

/**
 * The automatic end of the crash-loop escape (`EscapeAutoEnd` decided it), under the policy lock. Re-checks what
 * may have changed (still escaped for [fromVersion], maintenance known to be off, Device Owner, readable settings),
 * then ends the escape and re-applies the policy only if that end is stored: SharedPreferences keeps a write that
 * failed on disk in memory, so after a failed end the escape is marked again and nothing is re-applied. Records the
 * end for the admin area. True only if the escape ended.
 */
fun autoEndEscape(state: PolicyState, ops: AutoEndOps, fromVersion: Long, toVersion: Long, nowMillis: Long): Boolean {
    if (!state.isEscaped() || state.escapeVersion() != fromVersion) return false
    if (state.maintenanceActiveOrUnknown() != false) return false
    if (!ops.isDeviceOwner() || !ops.settingsReadable()) return false
    if (!state.setEscaped(false)) {
        state.restoreEscaped(fromVersion)
        logWarning("automatic end of the escape not stored; the escape stays")
        return false
    }
    ops.enforce()
    if (!state.setAutoEnd(EscapeAutoEndRecord(nowMillis, fromVersion, toVersion))) {
        logWarning("automatic end of the escape not recorded")
    }
    return true
}

/**
 * The "Maintenance mode" switch turned off: ends maintenance mode only, never the crash-loop escape, and re-applies
 * the policy ([enforce]) only if the end is stored. False if it is not: then maintenance mode stays as it was.
 */
fun endMaintenanceByHand(state: PolicyState, enforce: () -> Unit): Boolean {
    if (!state.endMaintenance()) return false
    enforce()
    return true
}

/**
 * "Turn restrictions back on": ends the crash-loop escape and maintenance mode, then re-applies the policy
 * ([enforce]), only if the end is stored. False if it is not: then both stay as they were and nothing is re-applied.
 */
fun endEscapeByHand(state: PolicyState, enforce: () -> Unit): Boolean {
    if (!state.endMaintenanceAndEscape()) return false
    enforce()
    return true
}

/**
 * Enforce found the app to be no Device Owner ([owner] false, not merely unreadable): what only a Device Owner stores
 * is left from an earlier one (a release whose last step failed, or an owner removed with `dpm remove-active-admin`)
 * and is forgotten, so neither an escape nor a maintenance window comes back when the app becomes Device Owner again,
 * and the escape's own job ends. Writes only if something is stored. True if something was forgotten.
 */
fun forgetOwnerStateWithoutOwner(owner: Boolean?, state: PolicyState): Boolean {
    if (owner != false || !state.hasOwnerState()) return false
    return state.clearOwnerState()
}

/**
 * Whether this process has already started the current owner period: set by the first gain of Device Owner
 * ([startOwnerPeriod]), reset whenever the app is seen without Device Owner (enforce, the release, `onDisabled`). Kept
 * in memory only: a write to disk can fail exactly when an earlier owner's state could not be forgotten (full storage),
 * and a mark that survives with that state could not tell it apart from a live one. A new process starts without it.
 */
class OwnerPeriod {
    private var started = false

    /** A gain of Device Owner: true if it is the first of its owner period in this process. */
    @Synchronized
    fun gained(): Boolean = (!started).also { started = true }

    /** The app was seen without Device Owner: the next gain starts a new owner period. */
    @Synchronized
    fun ended() {
        started = false
    }
}

/**
 * Whether the home screen saw a gain of Device Owner: only a change from "not Device Owner" ([known] false, checked)
 * to Device Owner ([now] true). An unknown state on either side (null: the check failed) is never a gain, so a failed
 * check followed by a successful one does not start an owner period (which would forget a live escape or window).
 */
fun ownerGained(known: Boolean?, now: Boolean?): Boolean = known == false && now == true

/**
 * Device Owner was gained (`AdminReceiver.onEnabled`, or the home screen saw the app change from no Device Owner to
 * Device Owner): the first gain of an owner period forgets everything an earlier owner left ([PolicyState.clearOwnerState]:
 * an escape mark, a maintenance window) that no enforce without Device Owner forgot in between, e.g. after
 * `adb install -r` and `dpm set-device-owner`, or a release whose last step failed. A later gain of the same period
 * (the home screen noticing the same gain, a repeated broadcast in this process) keeps the state: it belongs to the
 * current owner. Writes only if something is stored. True if something was forgotten.
 */
fun startOwnerPeriod(state: PolicyState, period: OwnerPeriod): Boolean {
    if (!period.gained() || !state.hasOwnerState()) return false
    return state.clearOwnerState()
}

/**
 * Forgets an expired maintenance window only when the settings are known ([settingsKnown]): only then does the
 * enforce that ends it put the restrictions back. Until then the stored window is what makes the home screen's
 * resume try again (`hasStoredWindow`). True if a window was forgotten.
 */
fun endExpiredMaintenance(state: PolicyState, settingsKnown: Boolean): Boolean = settingsKnown && state.clearIfExpired()
