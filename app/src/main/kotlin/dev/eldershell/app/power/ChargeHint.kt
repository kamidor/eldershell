package dev.eldershell.app.power

/** One battery state. [percent] is null when the level is unknown; [charging] means a charger is plugged in. */
data class BatteryReading(val percent: Int?, val charging: Boolean)

/** Once shown, the hint stays until the level is this many points above the threshold (no flicker on jitter). */
const val CHARGE_HINT_HYSTERESIS_PERCENT = 3

/**
 * The reading of an `ACTION_BATTERY_CHANGED` broadcast from its extras: `EXTRA_PRESENT`, `EXTRA_LEVEL`,
 * `EXTRA_SCALE`, `EXTRA_PLUGGED`. Null without a battery. A negative level or a scale of 0 or less is an unknown
 * level. Any plugged-in source counts as charging: the status can say "not charging" while plugged in (full,
 * too warm), and the hint must not ask to plug in then.
 */
fun batteryReading(present: Boolean, level: Int, scale: Int, plugged: Int): BatteryReading? {
    if (!present) return null
    val percent = if (level >= 0 && scale > 0) (level.toLong() * 100 / scale).toInt().coerceIn(0, 100) else null
    return BatteryReading(percent, plugged != 0)
}

/**
 * Whether the home screen asks to charge. Shown below [threshold] percent while not charging; once shown
 * ([wasShown]) it stays until the level reaches [threshold] + [hysteresis]. Hidden at once while charging, with an
 * unknown level or no battery, and always when [threshold] is 0 or less (feature off).
 */
fun showChargeHint(
    reading: BatteryReading?,
    wasShown: Boolean,
    threshold: Int,
    hysteresis: Int = CHARGE_HINT_HYSTERESIS_PERCENT,
): Boolean {
    if (threshold <= 0 || reading == null || reading.charging) return false
    val percent = reading.percent ?: return false
    return if (wasShown) percent < threshold + hysteresis else percent < threshold
}
