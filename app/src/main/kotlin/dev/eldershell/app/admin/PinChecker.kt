package dev.eldershell.app.admin

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Checks an entered PIN against [credentials]. After [maxAttempts] wrong entries in a row the checker refuses
 * every entry (even the right one) for [pauseMillis]. State lives in memory only; [clock] must be monotonic
 * (`SystemClock.elapsedRealtime`).
 *
 * [check] and [change] may block (hashing, storage); the UI runs them in [offload]. The lock is never held while
 * hashing, so [lockedRemainingMillis] stays cheap for the main thread.
 */
class PinChecker(
    private val credentials: PinCredentials,
    private val clock: () -> Long,
    /** Where the UI runs [check] and [change]: a background dispatcher for real hashing, empty for fast fakes. */
    val offload: CoroutineContext = EmptyCoroutineContext,
    private val maxAttempts: Int = 3,
    private val pauseMillis: Long = 30_000,
) {
    /** A checker for a PIN held in memory (tests); runs synchronously. */
    constructor(expected: String, clock: () -> Long, maxAttempts: Int = 3, pauseMillis: Long = 30_000) :
        this(InMemoryPinCredentials(expected), clock, EmptyCoroutineContext, maxAttempts, pauseMillis)

    sealed interface Result {
        data object Correct : Result
        data class Wrong(val attemptsLeft: Int) : Result
        data class Locked(val remainingMillis: Long) : Result
    }

    sealed interface ChangeResult {
        data object Changed : ChangeResult
        data class Refused(val problem: NewPinProblem) : ChangeResult
        data object NotStored : ChangeResult
    }

    private var failures = 0
    private var lockedUntil: Long? = null

    fun check(input: String): Result {
        synchronized(this) {
            val locked = lockedRemainingMillis()
            if (locked > 0) return Result.Locked(locked)
        }
        val correct = credentials.matches(input)
        synchronized(this) {
            // A pause that began while this entry was hashed (a parallel wrong entry) wins.
            val locked = lockedRemainingMillis()
            if (locked > 0) return Result.Locked(locked)
            if (correct) {
                failures = 0
                return Result.Correct
            }
            failures++
            if (failures >= maxAttempts) {
                failures = 0
                lockedUntil = clock() + pauseMillis
                return Result.Locked(pauseMillis)
            }
            return Result.Wrong(maxAttempts - failures)
        }
    }

    /**
     * Sets a new PIN. The caller has checked the current one with [check] first. Rule violations do not count as
     * wrong attempts.
     */
    fun change(newPin: String, repeated: String): ChangeResult {
        newPinProblem(newPin, repeated)?.let { return ChangeResult.Refused(it) }
        if (!credentials.change(newPin)) return ChangeResult.NotStored
        dev.eldershell.app.diag.Events.pinChanged()
        return ChangeResult.Changed
    }

    /** Whether the admin area asks for the PIN (true when unknown). Cheap: callable on the main thread. */
    fun pinAsked(): Boolean = credentials.pinAsked()

    /** Switches the PIN prompt; false if not stored (nothing changed). Blocks on storage: call it in [offload]. */
    fun setPinAsked(asked: Boolean): Boolean {
        if (!credentials.setPinAsked(asked)) return false
        dev.eldershell.app.diag.Events.pinPromptChanged(asked)
        return true
    }

    /** 0 when entries are accepted. */
    @Synchronized
    fun lockedRemainingMillis(): Long {
        val until = lockedUntil ?: return 0
        val left = until - clock()
        if (left <= 0) {
            lockedUntil = null
            return 0
        }
        return left
    }
}
