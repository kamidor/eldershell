package dev.eldershell.app.call

sealed interface CallPlan {
    /** Place the call directly (ACTION_CALL). [number] is digits with an optional leading `+`. */
    data class Direct(val number: String) : CallPlan

    /**
     * Open the system dialer pre-filled (ACTION_DIAL): for emergency numbers, and for numbers with anything a direct
     * call must not change or drop (pauses `, ` `;`, codes with `*` `#`, letters).
     */
    data class OpenDialer(val number: String) : CallPlan

    data object Invalid : CallPlan
}

/** Spaces, dashes, brackets, slashes, dots and invisible format characters (bidi marks): layout, not number. */
private fun isVisualFormatting(c: Char): Boolean = c.isWhitespace() || c in "-()/.\u00A0" ||
    Character.getType(c) == Character.DASH_PUNCTUATION.toInt() ||
    Character.getType(c) == Character.FORMAT.toInt()

/** Drops only visual formatting; everything else (digits, `+`, `, ` `;` `*` `#`, letters) is kept as it is. */
fun normalizeNumber(raw: String): String = raw.filterNot(::isVisualFormatting)

private val directlyDialable = Regex("^\\+?[0-9]+$")

private val countryPrefixes = listOf("+49", "0049")

/** Matches the number as typed, without a German country prefix, and without one leading trunk `0`. */
fun isEmergencyNumber(normalized: String, emergencyNumbers: Set<String>): Boolean {
    val withoutCountry = countryPrefixes.firstOrNull { normalized.startsWith(it) }
        ?.let { normalized.removePrefix(it) } ?: normalized
    val withoutTrunk = withoutCountry.removePrefix("0")
    return normalized in emergencyNumbers || withoutCountry in emergencyNumbers || withoutTrunk in emergencyNumbers
}

/**
 * The number in every plan is exactly what will be dialled or pre-filled; the confirmation shows that number. Only
 * digits with an optional leading `+` are called directly. Anything else that contains a digit goes to the system
 * dialer unchanged, so nothing is silently dropped.
 */
fun planCall(raw: String, emergencyNumbers: Set<String>): CallPlan {
    val number = normalizeNumber(raw)
    return when {
        number.none { it in '0'..'9' } -> CallPlan.Invalid
        !directlyDialable.matches(number) -> CallPlan.OpenDialer(number)
        isEmergencyNumber(number, emergencyNumbers) -> CallPlan.OpenDialer(number)
        else -> CallPlan.Direct(number)
    }
}

/**
 * Ignores a second direct call right after the first (double tap, tremor): a [CallPlan.Direct] within
 * [windowMillis] of the last direct call that went out. [CallPlan.OpenDialer] (emergency numbers, numbers with pauses
 * or codes) only opens the system dialer, where the person starts the call: it is never held back and does not count
 * as a call. Neither is a direct number that the phone knows as an emergency number ([isEmergency], asked only
 * within the window; `Caller` sends it to the dialer). Times on one monotonic clock. Not thread-safe: main thread.
 */
class DoubleCallGuard(private val windowMillis: Long) {
    private var lastCallAt: Long? = null

    /** True if [plan] may go out now; a direct call that may is remembered. */
    fun allow(plan: CallPlan, now: Long, isEmergency: (String) -> Boolean = { false }): Boolean {
        if (plan !is CallPlan.Direct) return true
        val last = lastCallAt
        if (last != null && now - last in 0 until windowMillis) return emergency(plan.number, isEmergency)
        lastCallAt = now
        return true
    }

    // When in doubt, the dial goes out: an emergency number must never be held back.
    private fun emergency(number: String, isEmergency: (String) -> Boolean): Boolean = try {
        isEmergency(number)
    } catch (e: Exception) {
        true
    }
}
