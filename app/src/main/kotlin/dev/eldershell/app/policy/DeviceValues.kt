package dev.eldershell.app.policy

import dev.eldershell.app.settings.DeviceSettings
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.abs

/** The table of `android.provider.Settings` a key lives in. */
enum class SettingsTable { SECURE, SYSTEM }

/**
 * What a write needs. Neither can be granted by a Device Owner: `scripts/provision.sh` gives both once with adb
 * (`pm grant ... WRITE_SECURE_SETTINGS`, `appops set ... WRITE_SETTINGS allow`).
 */
enum class DeviceValueGrant { WRITE_SECURE_SETTINGS, WRITE_SETTINGS }

/**
 * The system settings the app keeps (docs/administration.md, "Device values"). [effectVisible] false: the key is a
 * hidden one that a vendor ROM may ignore, and the app cannot see whether the phone acts on it; the admin area says
 * "set", never "works".
 */
enum class DeviceValue(val id: String, val grant: DeviceValueGrant, val effectVisible: Boolean) {
    EMERGENCY_GESTURE("emergency_gesture", DeviceValueGrant.WRITE_SECURE_SETTINGS, effectVisible = false),
    POWER_BUTTON_ENDS_CALL("power_button_ends_call", DeviceValueGrant.WRITE_SECURE_SETTINGS, effectVisible = false),
    AUTO_ROTATE("auto_rotate", DeviceValueGrant.WRITE_SETTINGS, effectVisible = true),
    FONT_SCALE("font_scale", DeviceValueGrant.WRITE_SETTINGS, effectVisible = true),
}

/**
 * The setting keys, in one place. The two secure ones are hidden (`@hide`) in the SDK, so they are used by name; both
 * from AOSP `frameworks/base/core/java/android/provider/Settings.java` (class `Secure`, Android 15). The system ones
 * are public (`Settings.System.ACCELEROMETER_ROTATION`, `USER_ROTATION`, `FONT_SCALE`), written here as text so that
 * this file stays free of Android classes.
 */
object DeviceValueKeys {
    /**
     * `Settings.Secure.EMERGENCY_GESTURE_ENABLED`: the emergency SOS gesture (five presses of the power button) of
     * AOSP / Google; 0 off, 1 on. Not `@Readable`: an app that is neither a system app nor testOnly gets a
     * SecurityException when it reads it (Android 12 and later), so a release build can only write it.
     */
    const val EMERGENCY_GESTURE_ENABLED = "emergency_gesture_enabled"

    /**
     * `Settings.Secure.INCALL_POWER_BUTTON_BEHAVIOR` (`@Readable`): what the power button does in a call while the
     * screen is on; 1 (`INCALL_POWER_BUTTON_BEHAVIOR_SCREEN_OFF`, the default) or 2 (`..._HANGUP`).
     */
    const val INCALL_POWER_BUTTON_BEHAVIOR = "incall_power_button_behavior"
    const val INCALL_POWER_BUTTON_BEHAVIOR_HANGUP = "2"

    /**
     * `Settings.System.ACCELEROMETER_ROTATION` (0 / 1) and `USER_ROTATION` (0: `Surface.ROTATION_0`, the device's
     * natural orientation: portrait on a phone, landscape on many tablets; not set reads as 0).
     */
    const val ACCELEROMETER_ROTATION = "accelerometer_rotation"
    const val USER_ROTATION = "user_rotation"

    /** `Settings.System.FONT_SCALE`, a float; the platform accepts 0.25 to 5.0. */
    const val FONT_SCALE = "font_scale"
}

/** One setting key and the text it should hold. */
data class SettingTarget(val table: SettingsTable, val key: String, val value: String)

/** What the settings want for [value]: [targets] in write order, or null when the value is not managed. */
data class DeviceValueWant(val value: DeviceValue, val targets: List<SettingTarget>?) {
    val managed: Boolean get() = targets != null
}

/** The wanted device values of [settings], one per [DeviceValue], in display order. Pure. */
fun deviceValueWants(settings: DeviceSettings): List<DeviceValueWant> {
    fun secure(key: String, value: String) = SettingTarget(SettingsTable.SECURE, key, value)
    fun system(key: String, value: String) = SettingTarget(SettingsTable.SYSTEM, key, value)
    val hangUp =
        listOf(
            secure(DeviceValueKeys.INCALL_POWER_BUTTON_BEHAVIOR, DeviceValueKeys.INCALL_POWER_BUTTON_BEHAVIOR_HANGUP),
        )
    return listOf(
        DeviceValueWant(
            DeviceValue.EMERGENCY_GESTURE,
            listOf(secure(DeviceValueKeys.EMERGENCY_GESTURE_ENABLED, "0")).takeIf { settings.keepEmergencyGestureOff },
        ),
        DeviceValueWant(
            DeviceValue.POWER_BUTTON_ENDS_CALL,
            hangUp.takeIf { settings.keepPowerButtonEndsCall },
        ),
        // The orientation first: with rotation off the screen stays in USER_ROTATION.
        DeviceValueWant(
            DeviceValue.AUTO_ROTATE,
            listOf(
                system(DeviceValueKeys.USER_ROTATION, "0"),
                system(DeviceValueKeys.ACCELEROMETER_ROTATION, "0"),
            ).takeIf { settings.keepAutoRotateOff },
        ),
        DeviceValueWant(
            DeviceValue.FONT_SCALE,
            settings.fontScalePercent.takeIf { it in DeviceSettings.FONT_SCALE_CHOICES }?.let {
                listOf(system(DeviceValueKeys.FONT_SCALE, fontScaleText(it)))
            },
        ),
    )
}

/** 115 -> "1.15". */
fun fontScaleText(percent: Int): String = (percent / 100.0).toString()

/** "1.15" -> 115; null if it is no finite number. */
fun fontScalePercentOf(text: String?): Int? =
    text?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() }?.let { Math.round(it * 100) }

/**
 * Whether [actual] holds [target]: the same text, the font scale as a number (the platform may store "1.15" as
 * "1.1500001"). A missing key (null) does not hold, so it is written; except `user_rotation`, which the platform reads
 * as 0 while it is not set.
 */
fun holds(target: SettingTarget, actual: String?): Boolean {
    if (actual == null) return target.key == DeviceValueKeys.USER_ROTATION && target.value == "0"
    if (target.key == DeviceValueKeys.FONT_SCALE) {
        val a = actual.trim().toFloatOrNull() ?: return false
        val t = target.value.toFloatOrNull() ?: return false
        return abs(a - t) < FONT_SCALE_TOLERANCE
    }
    return actual.trim() == target.value
}

private const val FONT_SCALE_TOLERANCE = 0.005f

/** Access to the system settings; [SystemDeviceValueAccess] on the phone, a fake in tests. */
interface DeviceValueAccess {
    fun granted(grant: DeviceValueGrant): Boolean

    /** The stored text or null if the key is not set. Throws a SecurityException for a key this app may not read. */
    fun read(table: SettingsTable, key: String): String?

    /** False (or an exception) if the platform refused it. */
    fun write(table: SettingsTable, key: String, value: String): Boolean
}

/** What the app knows of a device value right now. */
enum class DeviceValueState {
    /** The setting leaves it alone: nothing is read or written. */
    NOT_MANAGED,

    /** The grant the write needs is missing (see [DeviceValueGrant]); nothing is written. */
    PERMISSION_MISSING,

    /** Every key holds its wanted text. */
    SET,

    /** A key differs (corrected by the next enforce unless a [DeviceValueProblem] holds it back). */
    DIFFERS,

    /**
     * The key cannot be read by this build (see [DeviceValueKeys.EMERGENCY_GESTURE_ENABLED]): written blind, once per
     * process and again after maintenance mode, the escape or a missing grant.
     */
    UNREADABLE,
}

/** Why a value that differs is not being corrected right now. */
enum class DeviceValueProblem {
    /** The write threw or the platform refused it. */
    WRITE_FAILED,

    /** The write went through, but reading it back showed another value. */
    NOT_KEPT,

    /** Restored too often within the hour: something keeps changing it. */
    KEEPS_CHANGING,
}

/**
 * One row of the admin area. [actual]: the text per target (null: not set, or not read); [problem] the last one of
 * this process, while the value still differs (for [DeviceValueState.UNREADABLE]: while the blind write has not
 * succeeded). [written]: for [DeviceValueState.UNREADABLE], whether a blind write succeeded since the last pause.
 */
data class DeviceValueStatus(
    val value: DeviceValue,
    val state: DeviceValueState,
    val wanted: List<SettingTarget>?,
    val actual: List<String?> = emptyList(),
    val problem: DeviceValueProblem? = null,
    val written: Boolean = false,
)

/**
 * Keeps the managed device values at their wanted text (docs/administration.md, "Device values"). Hold one instance per
 * process: it remembers what failed. The caller decides when it may write ([DeviceValueRunner]: as Device Owner,
 * outside maintenance and the crash-loop escape, with known settings; [pause] otherwise); this class decides what:
 *
 * - a value that is not managed is neither read nor written;
 * - without its grant nothing is written (the status says "permission missing"; no event);
 * - only a key that differs is written, then read back;
 * - a write that throws or does not hold is not tried again for [retryMillis];
 * - [maxRestores] writes of one value within [retryMillis] that undo changes from outside mean that something keeps
 *   changing it: it is left alone until the oldest of them is older than [retryMillis];
 * - a deliberate change of the wanted value (the settings, also to or from "not managed") clears that value's wait,
 *   problem and count and is applied at once, without counting towards the limit;
 * - a key that cannot be read is not read again in this process; it is written blind once, and again after a failed
 *   write (after the wait), after [pause] and after its grant was missing;
 * - each value that fails gets one [warn] per process (the event log), never one per pass;
 * - from [stopWrites] ("Remove Device Owner" begins) nothing is written at all: until [releaseEnded] if the release did
 *   not go through, else until [resumeWrites] (the app is Device Owner again); a resume while a release still runs is
 *   ignored.
 *
 * [enforce] runs one pass at a time on the caller's thread (never the main thread); [status] takes no lock that
 * [enforce] holds, so a slow Binder call of a pass never delays it. What [status] shows beyond the reading (problem,
 * written) is one [Outcome] per value, replaced whole and made for the wanted targets of its pass: a reader never sees
 * half of an update, nor a problem of targets that are no longer the wanted ones. Never throws.
 */
class DeviceValueKeeper(
    private val nowMillis: () -> Long,
    private val retryMillis: Long,
    private val maxRestores: Int,
    private val warn: (DeviceValue, String) -> Unit,
) {
    /** The problem and the blind write of one value, for [targets]; never changed, only replaced. */
    private data class Outcome(
        val targets: List<SettingTarget>,
        val problem: DeviceValueProblem? = null,
        val written: Boolean = false,
    )

    // Also read by status() on other threads.
    private val outcomes = ConcurrentHashMap<DeviceValue, Outcome>()
    private val unreadable = ConcurrentHashMap.newKeySet<DeviceValue>()
    private val failedAt = ConcurrentHashMap<DeviceValue, Long>()
    private val warned = ConcurrentHashMap.newKeySet<DeviceValue>()

    // Only under passLock.
    private val passLock = Any()
    private val restoredAt = mutableMapOf<DeviceValue, MutableList<Long>>()
    private val lastTargets = mutableMapOf<DeviceValue, List<SettingTarget>?>()
    private val deliberate = mutableSetOf<DeviceValue>()

    /** Held around each single write together with the check of [stopped], so [stopWrites] can wait for one. */
    private val writeGate = ReentrantLock()

    @Volatile private var stopped = false

    // Releases between stopWrites and releaseEnded; [stopped] changes only under this monitor.
    private val stopLock = Any()
    private var releases = 0

    /** One pass over [wants]. [mayWrite] is asked right before each write: false leaves the value for later. */
    fun enforce(wants: List<DeviceValueWant>, access: DeviceValueAccess, mayWrite: () -> Boolean = { true }) {
        synchronized(passLock) {
            val grants = GrantLookup(access)
            for (want in wants) {
                try {
                    enforceOne(want, access, grants, mayWrite)
                } catch (t: Throwable) {
                    val detail = "enforce: ${t.javaClass.simpleName}"
                    fail(want.value, want.targets, DeviceValueProblem.WRITE_FAILED, detail)
                }
            }
        }
    }

    /**
     * Writing is not allowed (maintenance mode, the escape): forgets the blind writes, so that a key that cannot be
     * read is written again at the first pass afterwards (it may have been changed by hand in between).
     */
    fun pause() {
        synchronized(passLock) { outcomes.replaceAll { _, o -> o.copy(written = false) } }
    }

    /**
     * "Remove Device Owner" begins: from now on no write starts (checked right before each key), and what the passes
     * found (blind writes, problems, waits) is forgotten. Waits at most [waitMillis] for a write already under way, never
     * for a whole pass, and takes no lock of the policy. True if no write was under way any more at the end.
     */
    fun stopWrites(waitMillis: Long): Boolean {
        synchronized(stopLock) {
            releases++
            stopped = true
        }
        val idle = try {
            writeGate.tryLock(waitMillis, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (idle) writeGate.unlock()
        forget()
        return idle
    }

    /**
     * The release that called [stopWrites] is over: writing is allowed again if it did not go through ([released]
     * false) and no other release runs; after a release that went through, only [resumeWrites] allows it again.
     */
    fun releaseEnded(released: Boolean) {
        synchronized(stopLock) {
            releases = (releases - 1).coerceAtLeast(0)
            if (!released) resumeLocked()
        }
    }

    /**
     * The app is Device Owner (again): writing is allowed again, unless a release runs (between [stopWrites] and
     * [releaseEnded]): then this is ignored. Called on every enforce as Device Owner; acts only when writes are stopped.
     * True if writing was stopped and is allowed again.
     */
    fun resumeWrites(): Boolean = synchronized(stopLock) { resumeLocked() }

    /** What was found before is forgotten once more (a pass under way at [stopWrites] may have recorded something since). */
    private fun resumeLocked(): Boolean {
        if (releases > 0 || !stopped) return false
        forget()
        stopped = false
        return true
    }

    private fun forget() {
        outcomes.clear()
        failedAt.clear()
    }

    /** Replaces the outcome of [value] by [change] of it; one of other targets counts as none. */
    private fun record(value: DeviceValue, targets: List<SettingTarget>, change: (Outcome) -> Outcome) {
        outcomes.compute(value) { _, old -> change(old?.takeIf { it.targets == targets } ?: Outcome(targets)) }
    }

    /** The outcome of [value] if it was made for [targets]. */
    private fun outcome(value: DeviceValue, targets: List<SettingTarget>) =
        outcomes[value]?.takeIf { it.targets == targets }

    private fun enforceOne(
        want: DeviceValueWant,
        access: DeviceValueAccess,
        grants: GrantLookup,
        mayWrite: () -> Boolean,
    ) {
        val value = want.value
        val targets = want.targets
        if (!lastTargets.containsKey(value) || lastTargets[value] != targets) {
            // A deliberate change (or the first pass): nothing of the old wish holds it back.
            lastTargets[value] = targets
            failedAt -= value
            restoredAt -= value
            outcomes -= value
            deliberate += value
        }
        if (targets == null) return
        if (!grants.granted(value.grant)) {
            record(value, targets) { it.copy(written = false) }
            return
        }
        val now = nowMillis()
        if (value in unreadable) {
            writeBlind(value, targets, access, now, mayWrite)
            return
        }
        val actual = try {
            targets.map { access.read(it.table, it.key) }
        } catch (e: SecurityException) {
            unreadable += value
            writeBlind(value, targets, access, now, mayWrite)
            return
        }
        val differing = targets.filterIndexed { i, t -> !holds(t, actual[i]) }
        if (differing.isEmpty()) {
            record(value, targets) { it.copy(problem = null) }
            failedAt -= value
            deliberate -= value
            return
        }
        failedAt[value]?.let { if (now - it < retryMillis) return }
        val counted = value !in deliberate
        val recent = restoredAt.getOrPut(value) { mutableListOf() }.apply { removeAll { now - it >= retryMillis } }
        if (counted && recent.size >= maxRestores) {
            fail(value, targets, DeviceValueProblem.KEEPS_CHANGING, "set ${recent.size} times within the hour")
            return
        }
        if (!writeAll(differing, targets, access, value, mayWrite)) return
        val after = try {
            targets.map { access.read(it.table, it.key) }
        } catch (e: Exception) {
            null
        }
        if (after == null || targets.withIndex().any { (i, t) -> !holds(t, after[i]) }) {
            failedAt[value] = now
            fail(value, targets, DeviceValueProblem.NOT_KEPT, "not kept after the write")
        } else {
            failedAt -= value
            record(value, targets) { it.copy(problem = null) }
            deliberate -= value
            if (counted) recent += now
        }
    }

    /** Unknown before and after: written once; a failed write is a problem and is tried again after the wait. */
    private fun writeBlind(
        value: DeviceValue,
        targets: List<SettingTarget>,
        access: DeviceValueAccess,
        now: Long,
        mayWrite: () -> Boolean,
    ) {
        if (outcome(value, targets)?.written == true) return
        failedAt[value]?.let { if (now - it < retryMillis) return }
        if (!writeAll(targets, targets, access, value, mayWrite)) return
        // Written and no problem in one step.
        record(value, targets) { Outcome(targets, problem = null, written = true) }
        failedAt -= value
        deliberate -= value
    }

    /**
     * Writes [keys] (all or some of [wanted]); [mayWrite] and [stopWrites] are asked right before each key. False if
     * one of them said no (nothing recorded) or a write threw or was refused (recorded for [wanted] as
     * [DeviceValueProblem.WRITE_FAILED]).
     */
    private fun writeAll(
        keys: List<SettingTarget>,
        wanted: List<SettingTarget>,
        access: DeviceValueAccess,
        value: DeviceValue,
        mayWrite: () -> Boolean,
    ): Boolean {
        for (t in keys) {
            if (!mayWrite()) return false
            // Only the check and the write itself under the gate: the event of a failure is recorded after it.
            var error: Exception? = null
            writeGate.lock()
            val ok = try {
                if (stopped) return false
                access.write(t.table, t.key, t.value)
            } catch (e: Exception) {
                error = e
                false
            } finally {
                writeGate.unlock()
            }
            if (error != null) {
                failedAt[value] = nowMillis()
                fail(value, wanted, DeviceValueProblem.WRITE_FAILED, "${t.key}: ${error.javaClass.simpleName}")
                return false
            }
            if (!ok) {
                failedAt[value] = nowMillis()
                fail(value, wanted, DeviceValueProblem.WRITE_FAILED, "${t.key}: refused")
                return false
            }
        }
        return true
    }

    /** Records [problem] for [targets] (none if the value is not managed) and warns once per process. */
    private fun fail(value: DeviceValue, targets: List<SettingTarget>?, problem: DeviceValueProblem, detail: String) {
        if (targets != null) record(value, targets) { it.copy(problem = problem) }
        if (warned.add(value)) {
            try {
                warn(value, detail)
            } catch (t: Throwable) {
                // The event log must not stop the others.
            }
        }
    }

    /**
     * The state of every value of [wants], read now. Reads only, without waiting for a pass of [enforce]; a key known
     * to be unreadable is not read again. Each grant is looked up once. Never throws.
     */
    fun status(wants: List<DeviceValueWant>, access: DeviceValueAccess): List<DeviceValueStatus> {
        val grants = GrantLookup(access)
        return wants.map { want ->
            val value = want.value
            val targets = want.targets ?: return@map DeviceValueStatus(value, DeviceValueState.NOT_MANAGED, null)
            // Read once: problem and written belong together.
            val outcome = outcome(value, targets)
            val actual = if (value in unreadable) {
                null
            } else {
                try {
                    targets.map { access.read(it.table, it.key) }
                } catch (e: Exception) {
                    null
                }
            }
            when {
                !grants.granted(value.grant) ->
                    DeviceValueStatus(value, DeviceValueState.PERMISSION_MISSING, targets, actual.orEmpty())
                actual == null -> DeviceValueStatus(
                    value,
                    DeviceValueState.UNREADABLE,
                    targets,
                    problem = outcome?.problem,
                    written = outcome?.written == true,
                )
                targets.withIndex().all { (i, t) -> holds(t, actual[i]) } ->
                    DeviceValueStatus(value, DeviceValueState.SET, targets, actual)
                else -> DeviceValueStatus(value, DeviceValueState.DIFFERS, targets, actual, outcome?.problem)
            }
        }
    }
}

/** Each grant looked up once per pass; a lookup that throws counts as missing. */
private class GrantLookup(private val access: DeviceValueAccess) {
    private val known = mutableMapOf<DeviceValueGrant, Boolean>()

    fun granted(grant: DeviceValueGrant): Boolean = known.getOrPut(grant) {
        try {
            access.granted(grant)
        } catch (e: Exception) {
            false
        }
    }
}

/** What [DeviceValueRunner] asks before and during a pass: Binder calls, on the runner's thread only. */
interface DeviceValueConditions {
    fun isDeviceOwner(): Boolean

    /** The settings, or null while they are unknown (nothing is written then). */
    fun settings(): DeviceSettings?

    /** Maintenance mode or the crash-loop escape: nothing is written. */
    fun paused(): Boolean

    fun access(): DeviceValueAccess
}

/**
 * Runs the passes of [keeper] on [executor] (one background thread of its own): [request] only queues a pass and
 * returns at once, so the guard tick and `HomeActivity.onCreate` never wait for a Binder call of a device value, and
 * requests that meet a queued pass join it. Each pass decides anew from [conditions]: only [DeviceValueKeeper.pause]
 * without Device Owner (a blind write for an earlier owner must not count for a later one), in maintenance mode and in
 * the escape (also while the settings are unknown); nothing without
 * settings; otherwise [DeviceValueKeeper.enforce], which asks again right before each write, the settings included.
 * Never throws.
 */
class DeviceValueRunner(
    executor: Executor,
    private val keeper: DeviceValueKeeper,
    private val conditions: DeviceValueConditions,
) {
    private val passes = Coalescer<Unit>("device values", executor, { _, _ -> }) { pass() }

    fun request() {
        try {
            passes.submit(Unit)
        } catch (t: Throwable) {
            logWarning("device values: not queued: ${t.javaClass.simpleName}")
        }
    }

    /** One pass on the calling thread ([request]'s thread; tests). Never throws. */
    fun pass() {
        try {
            if (!conditions.isDeviceOwner() || conditions.paused()) {
                keeper.pause()
                return
            }
            val settings = conditions.settings() ?: return
            // Asked again before each write: also whether the settings are still these, so that a pass never writes
            // a wanted value the admin has changed meanwhile (the pass queued by that change applies the new one).
            keeper.enforce(deviceValueWants(settings), conditions.access()) {
                !conditions.paused() && conditions.isDeviceOwner() && conditions.settings() == settings
            }
        } catch (t: Throwable) {
            logWarning("device values: pass failed: ${t.javaClass.simpleName}")
        }
    }
}
