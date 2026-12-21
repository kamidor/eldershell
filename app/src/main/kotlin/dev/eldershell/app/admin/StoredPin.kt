package dev.eldershell.app.admin

import android.content.Context
import dev.eldershell.app.BuildConfig
import dev.eldershell.app.policy.DeviceProtectedStore
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.policy.SafeStore
import dev.eldershell.app.policy.logWarning
import java.security.SecureRandom

/**
 * The real admin PIN. Two PINs are accepted:
 * - the PIN from the build ([buildHash], `BuildConfig.ADMIN_PIN_HASH`). It stays valid after a change, as the
 *   caregiver's master PIN: a forgotten changed PIN must not lock anyone out of a Device Owner phone for good.
 * - a PIN changed on the device, stored as salted hash in [store]. A missing or malformed entry counts as "not
 *   changed", so the build PIN alone applies.
 *
 * Never throws and never logs a PIN or a hash. Hashing takes a noticeable time: call off the main thread.
 */
class StoredPinCredentials(
    private val buildHash: String,
    store: KeyValueStore,
    private val random: SecureRandom = SecureRandom(),
    private val iterations: Int = PinHash.ITERATIONS,
) : PinCredentials {
    private val store = SafeStore(store)

    override fun matches(pin: String): Boolean = safely("verify", false) {
        // Only what the pad can produce; this also keeps absurd input away from the hash function.
        if (pin.isEmpty() || pin.length > MAX_NEW_PIN_DIGITS || !pin.all { it in '0'..'9' }) return@safely false
        val changed = PinHash.decode(store.getString(KEY))
        if (changed != null && changed.matches(pin)) return@safely true
        PinHash.decode(buildHash)?.matches(pin) ?: false
    }

    /**
     * Android's SharedPreferences changes what this process reads before the write to disk and keeps that change when
     * the write fails. So a failed write is undone: the previous hash (or none) is put back, and memory holds the PIN
     * that is on disk again, also for a later commit of any other key in the same file.
     */
    override fun change(pin: String): Boolean = safely("change", false) {
        if (newPinProblem(pin) != null) return@safely false
        val previous = store.getString(KEY)
        if (store.putString(KEY, PinHash.create(pin, random, iterations).encode())) return@safely true
        val undone = if (previous == null) store.remove(KEY) else store.putString(KEY, previous)
        // Even if the undo's own commit fails, memory now holds the previous value again, like the disk.
        logWarning("admin pin: change not stored, undone${if (undone) "" else " (undo not committed)"}")
        false
    }

    /**
     * Only the exact "off" marker switches the PIN prompt off: a missing, other or unreadable entry asks. The
     * "policy" file is read on the main thread at process start (the crash guard in `Application.onCreate`, the core
     * policy in `HomeActivity.onCreate`), so this read is a lookup in memory. It never writes: an entry of the wrong
     * type throws into the fallback instead of being removed.
     */
    override fun pinAsked(): Boolean = safely("read prompt", true) { store.getStringOrThrow(ASK_KEY) != ASK_OFF }

    /** Stores the prompt switch; a failed write is undone as in [change], so the prompt stays as it was. */
    override fun setPinAsked(asked: Boolean): Boolean = safely("store prompt", false) {
        val previous = store.getString(ASK_KEY)
        val written = if (asked) store.remove(ASK_KEY) else store.putString(ASK_KEY, ASK_OFF)
        if (written) return@safely true
        val undone = if (previous == null) store.remove(ASK_KEY) else store.putString(ASK_KEY, previous)
        logWarning("admin pin: prompt not stored, undone${if (undone) "" else " (undo not committed)"}")
        false
    }

    // The exception's message cannot hold the PIN: it is never part of what the store or the hash function report.
    private inline fun <T> safely(what: String, fallback: T, block: () -> T): T = try {
        block()
    } catch (t: Throwable) {
        logWarning("admin pin: $what failed (${t.javaClass.simpleName})")
        fallback
    }

    companion object {
        /** Lives in the device-protected "policy" store next to the policy state, so it is readable before unlock. */
        const val KEY = "admin_pin_hash"

        /** Whether the PIN prompt is off; per phone, not part of the exported settings. */
        const val ASK_KEY = "admin_pin_prompt"
        const val ASK_OFF = "off"
    }
}

private var sharedChecker: PinChecker? = null

/**
 * The process-wide checker of the real admin PIN. One instance, so that recreating the activity does not reset the
 * attempt throttle.
 */
@Synchronized
fun adminPinChecker(context: Context): PinChecker = sharedChecker ?: PinChecker(
    credentials = StoredPinCredentials(
        BuildConfig.ADMIN_PIN_HASH,
        DeviceProtectedStore(context.applicationContext ?: context),
    ),
    clock = { android.os.SystemClock.elapsedRealtime() },
    offload = kotlinx.coroutines.Dispatchers.Default,
).also { sharedChecker = it }
