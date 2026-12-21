package dev.eldershell.app.settings

import dev.eldershell.app.Config
import dev.eldershell.app.policy.Restrictions
import dev.eldershell.app.update.NightWindow
import dev.eldershell.app.update.UpdateChannel

/**
 * The values that can differ per device, already sanitised ([SettingsCodec.sanitize]). Immutable; one instance is
 * one consistent snapshot. Defaults come from [Config] ([DEFAULTS]), so an app update with a new default reaches every
 * phone on which the value was not changed. No field has a constructor default: a new field does not compile until
 * [DEFAULTS], [SettingsCodec.decode] and `SettingsCodecTest.everyFieldRoundTripsUnderAKnownKey` handle it.
 *
 * @property uninstallBlockedAdded packages blocked from uninstall, force stop and clear data in addition to the
 *   default one, the home app ([homeApp]); [uninstallBlockedRemoved] are default ones that are not blocked here. The
 *   own package is always blocked, whatever these say.
 * @property homeAppPackage the app of the home page's app button; empty for the default, [Config.SIGNAL_PACKAGE].
 * @property homeAppName that app's name when it was chosen, for a button whose app is not installed; empty with the
 *   default.
 * @property unmanagedRestrictions user restrictions (keys of [Restrictions.USER_RESTRICTIONS]) that the app does not
 *   manage on this device: it lifts them and leaves them lifted.
 */
data class DeviceSettings(
    val minRingPercent: Int,
    val minNotificationPercent: Int,
    val confirmBeforeCall: Boolean,
    val showMissedCalls: Boolean,
    val showSignalMarker: Boolean,
    val uninstallBlockedAdded: Set<String>,
    val uninstallBlockedRemoved: Set<String>,
    val unmanagedRestrictions: Set<String>,
    /** Call volume guard on; [callVolumeTargetPercent] at the start of a call, never below [callVolumeFloorPercent]. */
    val protectCallVolume: Boolean,
    val callVolumeTargetPercent: Int,
    val callVolumeFloorPercent: Int,
    /** Below this battery level (not charging) the home screen shows the charge hint. */
    val lowBatteryPercent: Int,
    val showContactPhotos: Boolean,
    /** Contacts stored on the SIM card are not listed: carriers preload service and premium-rate numbers there. */
    val hideSimContacts: Boolean,
    /** After a phone call has ended, the home screen is brought to the front. */
    val returnHomeAfterCall: Boolean,
    /** Self-update: which releases ([UpdateChannel.OFF]: none), the stable delay and the night window (local hours). */
    val updateChannel: UpdateChannel,
    val updateDelayDays: Int,
    val updateWindowStartHour: Int,
    val updateWindowEndHour: Int,
    /** The app's own network traffic (the self-update) waits for an unmetered network; see `net.NetworkUse`. */
    val onlyUnmeteredNetwork: Boolean,
    /**
     * Device values (see `policy.DeviceValues`): true keeps the emergency SOS gesture off, the power button ending a
     * call and auto-rotate off; false leaves the phone's value alone.
     */
    val keepEmergencyGestureOff: Boolean,
    val keepPowerButtonEndsCall: Boolean,
    val keepAutoRotateOff: Boolean,
    /** System font size the app keeps, in percent ([FONT_SCALE_CHOICES]); [FONT_SCALE_NOT_MANAGED]: left alone. */
    val fontScalePercent: Int,
    /** Automatic reports to the Telegram chat (daily and after important events); the credentials stay on the phone. */
    val telegramReportsEnabled: Boolean,
    val homeAppPackage: String,
    val homeAppName: String,
) {
    /** The package of the home page's app button: the chosen one or the default. */
    val homeApp: String get() = homeAppPackage.ifEmpty { Config.SIGNAL_PACKAGE }

    /** Whether the home page's app button opens the default app. */
    val homeAppIsDefault: Boolean get() = homeAppPackage.isEmpty()

    fun isManaged(restriction: String): Boolean = restriction !in unmanagedRestrictions

    val updateWindow: NightWindow get() = NightWindow(updateWindowStartHour, updateWindowEndHour)

    /**
     * The configured packages (without the own package): defaults plus additions, minus removals, defaults first. The
     * default is the home app: [Config.UNINSTALL_BLOCKED_PACKAGES] unless another app was chosen.
     */
    fun uninstallBlocked(defaults: List<String> = defaultBlocked()): List<String> =
        (defaults + uninstallBlockedAdded.sorted()).distinct().filterNot { it in uninstallBlockedRemoved }

    /** The packages blocked unless removed: the home app (the build's list for the default one). */
    fun defaultBlocked(): List<String> = if (homeAppIsDefault) Config.UNINSTALL_BLOCKED_PACKAGES else listOf(homeApp)

    companion object {
        /** Lowest minimum ring and notification volume that can be set: the phone must stay audible. */
        const val VOLUME_FLOOR_LOWEST_PERCENT = 30

        /** Below this minimum the admin area asks for a confirmation (also for the minimum call volume). */
        const val VOLUME_FLOOR_CONFIRM_BELOW_PERCENT = 50

        /** Range of the charge hint threshold: below 10 % the hint comes too late, above 50 % too often. */
        const val LOW_BATTERY_LOWEST_PERCENT = 10
        const val LOW_BATTERY_HIGHEST_PERCENT = 50

        /** Range of the stable delay in days. */
        const val UPDATE_DELAY_LOWEST_DAYS = 1
        const val UPDATE_DELAY_HIGHEST_DAYS = 30

        /** The night window lies within 20:00 to 08:00 and is 1 to 8 hours long. */
        const val UPDATE_WINDOW_LONGEST_HOURS = 8

        /** Longest stored name of the home app; a longer one is cut (it is only shown when the app is missing). */
        const val HOME_APP_NAME_MAX = 50

        /** [fontScalePercent] for "the app leaves the font size alone". */
        const val FONT_SCALE_NOT_MANAGED = 0

        /**
         * The font sizes the admin area offers (percent of the normal size). All are steps of the stock Android
         * slider and well inside the platform's range (0.25 to 5.0); larger ones are not offered until the home
         * screen has been checked at them on the real phone.
         */
        val FONT_SCALE_CHOICES = listOf(100, 115, 130)

        /** Position of [hour] on the night from 20:00 (0) to 08:00 (12). */
        private fun nightIndex(hour: Int) = (hour + 4) % 24

        fun isValidUpdateWindow(start: Int, end: Int): Boolean {
            if (start !in 0..23 || end !in 0..23) return false
            val s = nightIndex(start)
            val e = nightIndex(end)
            return s in 0..11 && e in 1..12 && e > s && e - s <= UPDATE_WINDOW_LONGEST_HOURS
        }

        val DEFAULTS = DeviceSettings(
            minRingPercent = Config.MIN_RING_VOLUME_PERCENT,
            minNotificationPercent = Config.MIN_NOTIFICATION_VOLUME_PERCENT,
            confirmBeforeCall = Config.CONFIRM_BEFORE_CALL,
            showMissedCalls = Config.SHOW_MISSED_CALLS,
            showSignalMarker = Config.SHOW_SIGNAL_MARKER,
            uninstallBlockedAdded = emptySet(),
            uninstallBlockedRemoved = emptySet(),
            unmanagedRestrictions = emptySet(),
            protectCallVolume = Config.GUARD_CALL_VOLUME,
            callVolumeTargetPercent = Config.CALL_VOLUME_TARGET_PERCENT,
            callVolumeFloorPercent = Config.CALL_VOLUME_FLOOR_PERCENT,
            lowBatteryPercent = Config.LOW_BATTERY_PERCENT,
            showContactPhotos = Config.SHOW_CONTACT_PHOTOS,
            hideSimContacts = Config.HIDE_SIM_CONTACTS,
            returnHomeAfterCall = Config.RETURN_HOME_AFTER_CALL,
            updateChannel = Config.UPDATE_CHANNEL,
            updateDelayDays = Config.UPDATE_DELAY_DAYS,
            updateWindowStartHour = Config.UPDATE_WINDOW_START_HOUR,
            updateWindowEndHour = Config.UPDATE_WINDOW_END_HOUR,
            onlyUnmeteredNetwork = Config.ONLY_UNMETERED_NETWORK,
            keepEmergencyGestureOff = Config.KEEP_EMERGENCY_GESTURE_OFF,
            keepPowerButtonEndsCall = Config.KEEP_POWER_BUTTON_ENDS_CALL,
            keepAutoRotateOff = Config.KEEP_AUTO_ROTATE_OFF,
            fontScalePercent = Config.FONT_SCALE_PERCENT,
            telegramReportsEnabled = Config.TELEGRAM_REPORTS_ENABLED,
            homeAppPackage = "",
            homeAppName = "",
        )

        /**
         * What the home screen uses until the settings are loaded (never read from disk on the main thread): the
         * defaults with the optional markers and the charge hint off, so nothing switched off on this phone flashes up
         * and no hint is shown (or held) against a threshold that is not this phone's. Not sanitised on purpose: the
         * charge hint threshold 0 means off.
         */
        val NOT_LOADED = DEFAULTS.copy(showMissedCalls = false, showSignalMarker = false, lowBatteryPercent = 0)
    }
}
