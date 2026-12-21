package dev.eldershell.app.admin

import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * A salted PBKDF2-HMAC-SHA256 hash of a PIN, encoded as `pbkdf2-sha256:<iterations>:<salt hex>:<hash hex>`. The build
 * script (`adminPinHash` in app/build.gradle.kts) writes the same format into `BuildConfig.ADMIN_PIN_HASH`.
 *
 * Deliberately not a data class and without toString: salt and hash must not end up in a log.
 */
class PinHash private constructor(
    private val iterations: Int,
    private val salt: ByteArray,
    private val hash: ByteArray,
) {
    /** Recomputes the hash (slow: run off the main thread) and compares in constant time. */
    fun matches(pin: String): Boolean = constantTimeEquals(derive(pin, salt, iterations, hash.size), hash)

    fun encode(): String = "$PREFIX:$iterations:${hex(salt)}:${hex(hash)}"

    override fun toString() = "PinHash"

    companion object {
        /** Keep in step with `adminPinHash` in app/build.gradle.kts. */
        const val ITERATIONS = 10_000
        private const val PREFIX = "pbkdf2-sha256"
        private const val SALT_BYTES = 16
        private const val HASH_BYTES = 32
        private const val MAX_ITERATIONS = 1_000_000
        private val HEX = Regex("^[0-9a-f]+$")

        fun create(pin: String, random: SecureRandom, iterations: Int = ITERATIONS): PinHash {
            val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
            return PinHash(iterations, salt, derive(pin, salt, iterations, HASH_BYTES))
        }

        /** Null for anything that is not a well-formed hash: the caller then treats it as absent. */
        fun decode(encoded: String?): PinHash? {
            val parts = encoded?.split(':') ?: return null
            if (parts.size != 4 || parts[0] != PREFIX) return null
            val iterations = parts[1].toIntOrNull() ?: return null
            if (iterations !in 1..MAX_ITERATIONS) return null
            val salt = unhex(parts[2]) ?: return null
            val hash = unhex(parts[3]) ?: return null
            if (salt.size !in 8..64 || hash.size !in 16..64) return null
            return PinHash(iterations, salt, hash)
        }

        internal fun derive(pin: String, salt: ByteArray, iterations: Int, bytes: Int): ByteArray {
            val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, bytes * 8)
            try {
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }

        /** Does not stop at the first difference, so the time does not tell how much of the hash matched. */
        internal fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
            if (a.size != b.size) return false
            var diff = 0
            for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
            return diff == 0
        }

        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        private fun unhex(s: String): ByteArray? {
            if (s.length % 2 != 0 || !HEX.matches(s)) return null
            return ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
    }
}

/** Why a new PIN is refused. The entry pad offers only digits, so a non-digit counts as [LENGTH]. */
enum class NewPinProblem { LENGTH, TRIVIAL, MISMATCH }

const val MIN_NEW_PIN_DIGITS = 4
const val MAX_NEW_PIN_DIGITS = 8
private val TRIVIAL_PINS = setOf("1234", "0000")

/** Rules for a PIN set on the device: 4 to 8 digits, not 1234 or 0000. Null if it is acceptable. */
fun newPinProblem(pin: String): NewPinProblem? = when {
    pin.length !in MIN_NEW_PIN_DIGITS..MAX_NEW_PIN_DIGITS || !pin.all { it in '0'..'9' } -> NewPinProblem.LENGTH
    pin in TRIVIAL_PINS -> NewPinProblem.TRIVIAL
    else -> null
}

/** As [newPinProblem], plus both entries must be equal. */
fun newPinProblem(pin: String, repeated: String): NewPinProblem? =
    newPinProblem(pin) ?: if (pin != repeated) NewPinProblem.MISMATCH else null

/**
 * Where the admin PIN lives. [matches], [change] and [setPinAsked] may block (hashing, storage): call them off the
 * main thread. Must not throw.
 */
interface PinCredentials {
    fun matches(pin: String): Boolean

    /** Replaces the changeable PIN; [pin] already passed [newPinProblem]. False if it could not be stored. */
    fun change(pin: String): Boolean

    /** Whether the admin area asks for the PIN; true when unknown. Cheap enough for the main thread. */
    fun pinAsked(): Boolean = true

    /** Switches the PIN prompt on or off. False if it could not be stored; then nothing changed. */
    fun setPinAsked(asked: Boolean): Boolean = false
}

/**
 * Test credentials held in memory, with the same rules as [StoredPinCredentials]: [master] always matches, a changed
 * PIN matches as well. An empty PIN never matches. Never used for the real PIN.
 */
class InMemoryPinCredentials(private val master: String) : PinCredentials {
    private var changed: String? = null

    @Synchronized
    override fun matches(pin: String) = pin.isNotEmpty() && (pin == master || pin == changed)

    @Synchronized
    override fun change(pin: String): Boolean {
        changed = pin
        return true
    }

    private var asked = true

    @Synchronized
    override fun pinAsked() = asked

    @Synchronized
    override fun setPinAsked(asked: Boolean): Boolean {
        this.asked = asked
        return true
    }
}
