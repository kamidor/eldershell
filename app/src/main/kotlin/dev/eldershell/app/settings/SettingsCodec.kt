package dev.eldershell.app.settings

import dev.eldershell.app.BuildConfig
import dev.eldershell.app.Config
import dev.eldershell.app.policy.Restrictions
import dev.eldershell.app.update.UpdateChannel

/**
 * Pure conversion between [DeviceSettings] and the stored form: string values per key, only where a value differs
 * from its default, plus [KEY_VERSION]. The same key/value pairs are the text form ([toText] / [fromText]): sorted
 * `key=value` lines, stable so that a later export/import can use them unchanged.
 *
 * Reading never throws and never trusts the input: every key is read on its own, a value of the wrong type or that
 * cannot be parsed is its default (and listed in [Decoded.problems]), numbers are clamped into their range, package
 * names must look like package names. Keys this version does not know are ignored on reading and never written or
 * removed, so a newer version's settings survive a downgrade.
 */
object SettingsCodec {
    /**
     * The schema of the stored file and of an export. Raise it with every new exportable key (and with every change
     * of a key's meaning): an older app version then refuses such a file as "from a newer app version" instead of
     * importing it without the settings it does not know. `SettingsCodecTest.keySetPerSchemaVersion` pins the key
     * set of every schema version, so a new key without a new version fails the build.
     */
    const val SCHEMA_VERSION = 7L

    const val KEY_VERSION = "schema_version"
    const val KEY_MIN_RING = "min_ring_volume_percent"
    const val KEY_MIN_NOTIFICATION = "min_notification_volume_percent"
    const val KEY_CONFIRM_CALL = "confirm_before_call"
    const val KEY_MISSED_CALLS = "show_missed_calls"
    const val KEY_SIGNAL_MARKER = "show_signal_marker"
    const val KEY_UNINSTALL_ADD = "uninstall_blocked.add"
    const val KEY_UNINSTALL_REMOVE = "uninstall_blocked.remove"
    const val KEY_PROTECT_CALL_VOLUME = "protect_call_volume"
    const val KEY_CALL_TARGET = "call_volume_target_percent"
    const val KEY_CALL_FLOOR = "call_volume_floor_percent"
    const val KEY_LOW_BATTERY = "low_battery_percent"
    const val KEY_CONTACT_PHOTOS = "show_contact_photos"
    const val KEY_HIDE_SIM = "hide_sim_contacts"

    /** Since schema 2. */
    const val KEY_RETURN_HOME = "return_home_after_call"

    /** Since schema 3: the self-update (channel `stable`, `beta` or `off`, stable delay, night window). */
    const val KEY_UPDATE_CHANNEL = "update_channel"
    const val KEY_UPDATE_DELAY = "update_delay_days"
    const val KEY_UPDATE_WINDOW_START = "update_window_start_hour"
    const val KEY_UPDATE_WINDOW_END = "update_window_end_hour"

    /** Since schema 4: the app's own network traffic waits for an unmetered network (Wi-Fi). */
    const val KEY_ONLY_UNMETERED = "only_unmetered_network"

    /**
     * Since schema 5: the device values (`policy.DeviceValues`). `true` keeps the value, `false` leaves it alone; the
     * font size in percent, `0` for not managed.
     */
    const val KEY_KEEP_SOS_OFF = "keep_emergency_gesture_off"
    const val KEY_KEEP_POWER_ENDS_CALL = "keep_power_button_ends_call"
    const val KEY_KEEP_ROTATE_OFF = "keep_auto_rotate_off"
    const val KEY_FONT_SCALE = "font_scale_percent"

    /** Since schema 6: automatic reports to the Telegram chat (the credentials are never exported). */
    const val KEY_TELEGRAM_REPORTS = "telegram_auto_send"

    /**
     * Since schema 7: the app of the home page's app button (a package name; absent for the default, Signal) and its
     * name when it was chosen (one line, at most [DeviceSettings.HOME_APP_NAME_MAX] characters).
     */
    const val KEY_HOME_APP_PACKAGE = "home_app_package"
    const val KEY_HOME_APP_NAME = "home_app_name"

    /** This app's own package: never the home app (the button would open the home screen itself). */
    private const val OWN_PACKAGE = BuildConfig.APPLICATION_ID

    /** `managed.<restriction key>` = `false` for a restriction the app does not manage; absent means managed. */
    const val MANAGED_PREFIX = "managed."

    private val PACKAGE_SEGMENT = Regex("[A-Za-z][A-Za-z0-9_]*")

    /** [settings] as read; [version] the stored schema version (0 if none); [problems] the keys that were unusable. */
    data class Decoded(val settings: DeviceSettings, val version: Long, val problems: List<String>)

    fun managedKey(restriction: String) = MANAGED_PREFIX + restriction

    private val FIXED_KEYS = setOf(
        KEY_VERSION, KEY_MIN_RING, KEY_MIN_NOTIFICATION, KEY_CONFIRM_CALL, KEY_MISSED_CALLS, KEY_SIGNAL_MARKER,
        KEY_UNINSTALL_ADD, KEY_UNINSTALL_REMOVE, KEY_PROTECT_CALL_VOLUME, KEY_CALL_TARGET, KEY_CALL_FLOOR,
        KEY_LOW_BATTERY, KEY_CONTACT_PHOTOS, KEY_HIDE_SIM, KEY_RETURN_HOME,
        KEY_UPDATE_CHANNEL, KEY_UPDATE_DELAY, KEY_UPDATE_WINDOW_START, KEY_UPDATE_WINDOW_END, KEY_ONLY_UNMETERED,
        KEY_KEEP_SOS_OFF, KEY_KEEP_POWER_ENDS_CALL, KEY_KEEP_ROTATE_OFF, KEY_FONT_SCALE, KEY_TELEGRAM_REPORTS,
        KEY_HOME_APP_PACKAGE, KEY_HOME_APP_NAME,
    )

    /** Every key this version reads and writes, [KEY_VERSION] included. */
    val KNOWN_KEYS: Set<String> = FIXED_KEYS + Restrictions.USER_RESTRICTIONS.map(::managedKey)

    /** Keys this version reads and writes. Everything else in the file is left as it is (an import removes it). */
    fun isKnownKey(key: String): Boolean = key in KNOWN_KEYS

    /**
     * Two or more segments of letters, digits and underscores, each starting with a letter, joined by dots. Checked
     * segment by segment: one pattern with a repeated group overflows the stack on a name of some thousand segments.
     */
    fun isPackageName(value: String): Boolean =
        value.split('.').let { segments -> segments.size >= 2 && segments.all(PACKAGE_SEGMENT::matches) }

    /**
     * Brings a map stored by schema [from] to [SCHEMA_VERSION]. Version 0 (no version key: nothing was stored before
     * version 1) has the same keys as version 1. Version 2 only added [KEY_RETURN_HOME], version 3 only the update keys,
     * version 4 only [KEY_ONLY_UNMETERED], version 5 only the device values ([KEY_KEEP_SOS_OFF],
     * [KEY_KEEP_POWER_ENDS_CALL], [KEY_KEEP_ROTATE_OFF], [KEY_FONT_SCALE]), version 6 only [KEY_TELEGRAM_REPORTS],
     * version 7 only [KEY_HOME_APP_PACKAGE] and [KEY_HOME_APP_NAME]: an older map does not have them and reads them as
     * their defaults (on for [KEY_ONLY_UNMETERED], the three device values kept, the font size not managed, Telegram
     * reports off, Signal on the home page), so nothing needs converting. Pure; a higher [from] is returned unchanged
     * (known keys are read as they are).
     */
    fun migrate(raw: Map<String, Any?>, from: Long): Map<String, Any?> = when {
        from < 5 -> raw
        else -> raw
    }

    fun decode(raw: Map<String, Any?>): Decoded {
        val problems = mutableListOf<String>()
        val version = try {
            when (val v = raw[KEY_VERSION]) {
                null -> 0L
                is Long -> v
                is Int -> v.toLong()
                is String -> v.trim().toLongOrNull() ?: run {
                    problems += KEY_VERSION
                    0L
                }
                else -> {
                    problems += KEY_VERSION
                    0L
                }
            }.coerceAtLeast(0)
        } catch (t: Throwable) {
            problems += KEY_VERSION
            0L
        }
        val values = try {
            migrate(raw, version)
        } catch (t: Throwable) {
            problems += "migrate"
            raw
        }
        val d = DeviceSettings.DEFAULTS
        val settings = DeviceSettings(
            minRingPercent = percent(values, KEY_MIN_RING, d.minRingPercent, problems),
            minNotificationPercent = percent(values, KEY_MIN_NOTIFICATION, d.minNotificationPercent, problems),
            confirmBeforeCall = bool(values, KEY_CONFIRM_CALL, d.confirmBeforeCall, problems),
            showMissedCalls = bool(values, KEY_MISSED_CALLS, d.showMissedCalls, problems),
            showSignalMarker = bool(values, KEY_SIGNAL_MARKER, d.showSignalMarker, problems),
            uninstallBlockedAdded = packages(values, KEY_UNINSTALL_ADD, problems),
            uninstallBlockedRemoved = packages(values, KEY_UNINSTALL_REMOVE, problems),
            unmanagedRestrictions = Restrictions.USER_RESTRICTIONS.filterTo(LinkedHashSet()) {
                !bool(values, managedKey(it), true, problems)
            },
            protectCallVolume = bool(values, KEY_PROTECT_CALL_VOLUME, d.protectCallVolume, problems),
            callVolumeTargetPercent = percent(values, KEY_CALL_TARGET, d.callVolumeTargetPercent, problems),
            callVolumeFloorPercent = percent(values, KEY_CALL_FLOOR, d.callVolumeFloorPercent, problems),
            lowBatteryPercent = percent(
                values,
                KEY_LOW_BATTERY,
                d.lowBatteryPercent,
                problems,
                DeviceSettings.LOW_BATTERY_LOWEST_PERCENT..DeviceSettings.LOW_BATTERY_HIGHEST_PERCENT,
            ),
            showContactPhotos = bool(values, KEY_CONTACT_PHOTOS, d.showContactPhotos, problems),
            hideSimContacts = bool(values, KEY_HIDE_SIM, d.hideSimContacts, problems),
            returnHomeAfterCall = bool(values, KEY_RETURN_HOME, d.returnHomeAfterCall, problems),
            updateChannel = channel(values, problems),
            updateDelayDays = percent(
                values,
                KEY_UPDATE_DELAY,
                d.updateDelayDays,
                problems,
                DeviceSettings.UPDATE_DELAY_LOWEST_DAYS..DeviceSettings.UPDATE_DELAY_HIGHEST_DAYS,
            ),
            updateWindowStartHour = percent(values, KEY_UPDATE_WINDOW_START, d.updateWindowStartHour, problems, 0..23),
            updateWindowEndHour = percent(values, KEY_UPDATE_WINDOW_END, d.updateWindowEndHour, problems, 0..23),
            onlyUnmeteredNetwork = bool(values, KEY_ONLY_UNMETERED, d.onlyUnmeteredNetwork, problems),
            keepEmergencyGestureOff = bool(values, KEY_KEEP_SOS_OFF, d.keepEmergencyGestureOff, problems),
            keepPowerButtonEndsCall = bool(values, KEY_KEEP_POWER_ENDS_CALL, d.keepPowerButtonEndsCall, problems),
            keepAutoRotateOff = bool(values, KEY_KEEP_ROTATE_OFF, d.keepAutoRotateOff, problems),
            fontScalePercent = fontScale(values, problems),
            telegramReportsEnabled = bool(values, KEY_TELEGRAM_REPORTS, d.telegramReportsEnabled, problems),
            homeAppPackage = homeAppPackage(values, problems),
            homeAppName = homeAppName(values, problems),
        )
        if (!DeviceSettings.isValidUpdateWindow(settings.updateWindowStartHour, settings.updateWindowEndHour)) {
            problems += KEY_UPDATE_WINDOW_START
        }
        return Decoded(sanitize(settings), version, problems)
    }

    /**
     * Clamps every value into its safe range: the minimum volumes never below
     * [DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT] (the phone cannot be made silent), the call volume target never
     * below its floor (a target under the floor is raised, the floor is never lowered), the charge hint threshold
     * within its range, package lists only with valid names and without overlap (removing wins), only known
     * restrictions as unmanaged, a font size only from [DeviceSettings.FONT_SCALE_CHOICES] (any other is not managed,
     * so the phone's own value stays), a home app only as a valid package name other than this app's and the default
     * as empty (its name too), the home app's name as one trimmed line of at most [DeviceSettings.HOME_APP_NAME_MAX]
     * characters.
     */
    fun sanitize(s: DeviceSettings): DeviceSettings {
        val removed = s.uninstallBlockedRemoved.filterTo(sortedSetOf(), ::isPackageName)
        val homePackage = s.homeAppPackage.takeIf(::isHomeAppPackage).orEmpty()
        val callFloor = s.callVolumeFloorPercent.coerceIn(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, 100)
        // The window as a pair: one outside the night or too long falls back to the default window as a whole.
        val windowValid = DeviceSettings.isValidUpdateWindow(s.updateWindowStartHour, s.updateWindowEndHour)
        return s.copy(
            callVolumeFloorPercent = callFloor,
            updateDelayDays = s.updateDelayDays.coerceIn(
                DeviceSettings.UPDATE_DELAY_LOWEST_DAYS,
                DeviceSettings.UPDATE_DELAY_HIGHEST_DAYS,
            ),
            updateWindowStartHour = if (windowValid) s.updateWindowStartHour else Config.UPDATE_WINDOW_START_HOUR,
            updateWindowEndHour = if (windowValid) s.updateWindowEndHour else Config.UPDATE_WINDOW_END_HOUR,
            callVolumeTargetPercent = s.callVolumeTargetPercent.coerceIn(callFloor, 100),
            lowBatteryPercent = s.lowBatteryPercent.coerceIn(
                DeviceSettings.LOW_BATTERY_LOWEST_PERCENT,
                DeviceSettings.LOW_BATTERY_HIGHEST_PERCENT,
            ),
            minRingPercent = s.minRingPercent.coerceIn(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, 100),
            minNotificationPercent = s.minNotificationPercent.coerceIn(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, 100),
            uninstallBlockedAdded = s.uninstallBlockedAdded.filterTo(sortedSetOf()) {
                isPackageName(it) && it !in removed
            },
            uninstallBlockedRemoved = removed,
            fontScalePercent = s.fontScalePercent.takeIf(::isFontScaleChoice) ?: DeviceSettings.FONT_SCALE_NOT_MANAGED,
            unmanagedRestrictions = s.unmanagedRestrictions.filterTo(sortedSetOf()) {
                it in
                    Restrictions.USER_RESTRICTIONS
            },
            homeAppPackage = homePackage,
            homeAppName = if (homePackage.isEmpty()) "" else cleanName(s.homeAppName),
        )
    }

    /**
     * A package name that may be stored as the home app: a valid one other than this app's and the default's (the
     * default is stored as empty).
     */
    fun isHomeAppPackage(value: String): Boolean =
        isPackageName(value) && value != OWN_PACKAGE && value != Config.SIGNAL_PACKAGE

    /**
     * [name] as one line: control characters and runs of white space become one space, trimmed, cut to
     * [DeviceSettings.HOME_APP_NAME_MAX] characters (not inside a surrogate pair).
     */
    fun cleanName(name: String): String {
        val line = name.map { if (Character.isISOControl(it) || it.isWhitespace()) ' ' else it }.joinToString("")
            .replace(Regex(" +"), " ").trim()
        if (line.length <= DeviceSettings.HOME_APP_NAME_MAX) return line
        val end = if (Character.isHighSurrogate(line[DeviceSettings.HOME_APP_NAME_MAX - 1])) {
            DeviceSettings.HOME_APP_NAME_MAX - 1
        } else {
            DeviceSettings.HOME_APP_NAME_MAX
        }
        return line.substring(0, end).trim()
    }

    /** The deviations of [settings] (sanitised first) from the defaults, as text values; no [KEY_VERSION]. */
    fun encode(settings: DeviceSettings): Map<String, String> {
        val s = sanitize(settings)
        val d = DeviceSettings.DEFAULTS
        return buildMap {
            if (s.minRingPercent != d.minRingPercent) put(KEY_MIN_RING, s.minRingPercent.toString())
            if (s.minNotificationPercent !=
                d.minNotificationPercent
            ) {
                put(KEY_MIN_NOTIFICATION, s.minNotificationPercent.toString())
            }
            if (s.confirmBeforeCall != d.confirmBeforeCall) put(KEY_CONFIRM_CALL, s.confirmBeforeCall.toString())
            if (s.showMissedCalls != d.showMissedCalls) put(KEY_MISSED_CALLS, s.showMissedCalls.toString())
            if (s.showSignalMarker != d.showSignalMarker) put(KEY_SIGNAL_MARKER, s.showSignalMarker.toString())
            if (s.uninstallBlockedAdded.isNotEmpty()) {
                put(
                    KEY_UNINSTALL_ADD,
                    s.uninstallBlockedAdded.sorted().joinToString(","),
                )
            }
            if (s.uninstallBlockedRemoved.isNotEmpty()) {
                put(
                    KEY_UNINSTALL_REMOVE,
                    s.uninstallBlockedRemoved.sorted().joinToString(","),
                )
            }
            for (key in s.unmanagedRestrictions) put(managedKey(key), "false")
            if (s.protectCallVolume != d.protectCallVolume) put(KEY_PROTECT_CALL_VOLUME, s.protectCallVolume.toString())
            if (s.callVolumeTargetPercent !=
                d.callVolumeTargetPercent
            ) {
                put(KEY_CALL_TARGET, s.callVolumeTargetPercent.toString())
            }
            if (s.callVolumeFloorPercent !=
                d.callVolumeFloorPercent
            ) {
                put(KEY_CALL_FLOOR, s.callVolumeFloorPercent.toString())
            }
            if (s.lowBatteryPercent != d.lowBatteryPercent) put(KEY_LOW_BATTERY, s.lowBatteryPercent.toString())
            if (s.showContactPhotos != d.showContactPhotos) put(KEY_CONTACT_PHOTOS, s.showContactPhotos.toString())
            if (s.hideSimContacts != d.hideSimContacts) put(KEY_HIDE_SIM, s.hideSimContacts.toString())
            if (s.returnHomeAfterCall != d.returnHomeAfterCall) put(KEY_RETURN_HOME, s.returnHomeAfterCall.toString())
            if (s.updateChannel != d.updateChannel) put(KEY_UPDATE_CHANNEL, s.updateChannel.id)
            if (s.updateDelayDays != d.updateDelayDays) put(KEY_UPDATE_DELAY, s.updateDelayDays.toString())
            if (s.updateWindowStartHour != d.updateWindowStartHour || s.updateWindowEndHour != d.updateWindowEndHour) {
                put(KEY_UPDATE_WINDOW_START, s.updateWindowStartHour.toString())
                put(KEY_UPDATE_WINDOW_END, s.updateWindowEndHour.toString())
            }
            if (s.onlyUnmeteredNetwork != d.onlyUnmeteredNetwork) {
                put(KEY_ONLY_UNMETERED, s.onlyUnmeteredNetwork.toString())
            }
            if (s.keepEmergencyGestureOff != d.keepEmergencyGestureOff) {
                put(KEY_KEEP_SOS_OFF, s.keepEmergencyGestureOff.toString())
            }
            if (s.keepPowerButtonEndsCall != d.keepPowerButtonEndsCall) {
                put(KEY_KEEP_POWER_ENDS_CALL, s.keepPowerButtonEndsCall.toString())
            }
            if (s.keepAutoRotateOff != d.keepAutoRotateOff) put(KEY_KEEP_ROTATE_OFF, s.keepAutoRotateOff.toString())
            if (s.fontScalePercent != d.fontScalePercent) put(KEY_FONT_SCALE, s.fontScalePercent.toString())
            if (s.telegramReportsEnabled != d.telegramReportsEnabled) {
                put(KEY_TELEGRAM_REPORTS, s.telegramReportsEnabled.toString())
            }
            if (s.homeAppPackage != d.homeAppPackage) put(KEY_HOME_APP_PACKAGE, s.homeAppPackage)
            if (s.homeAppName != d.homeAppName) put(KEY_HOME_APP_NAME, s.homeAppName)
        }
    }

    /**
     * Every known setting of [settings] (sanitised first) as text, defaults included, sorted by key: the values that
     * [diff] compares. Restrictions as `managed.<key>` = true/false, package lists comma-separated (empty: none).
     */
    fun allValues(settings: DeviceSettings): Map<String, String> {
        val s = sanitize(settings)
        return sortedMapOf(
            KEY_MIN_RING to s.minRingPercent.toString(),
            KEY_MIN_NOTIFICATION to s.minNotificationPercent.toString(),
            KEY_CONFIRM_CALL to s.confirmBeforeCall.toString(),
            KEY_MISSED_CALLS to s.showMissedCalls.toString(),
            KEY_SIGNAL_MARKER to s.showSignalMarker.toString(),
            KEY_UNINSTALL_ADD to s.uninstallBlockedAdded.sorted().joinToString(","),
            KEY_UNINSTALL_REMOVE to s.uninstallBlockedRemoved.sorted().joinToString(","),
            KEY_PROTECT_CALL_VOLUME to s.protectCallVolume.toString(),
            KEY_CALL_TARGET to s.callVolumeTargetPercent.toString(),
            KEY_CALL_FLOOR to s.callVolumeFloorPercent.toString(),
            KEY_LOW_BATTERY to s.lowBatteryPercent.toString(),
            KEY_CONTACT_PHOTOS to s.showContactPhotos.toString(),
            KEY_HIDE_SIM to s.hideSimContacts.toString(),
            KEY_RETURN_HOME to s.returnHomeAfterCall.toString(),
            KEY_UPDATE_CHANNEL to s.updateChannel.id,
            KEY_UPDATE_DELAY to s.updateDelayDays.toString(),
            KEY_UPDATE_WINDOW_START to s.updateWindowStartHour.toString(),
            KEY_UPDATE_WINDOW_END to s.updateWindowEndHour.toString(),
            KEY_ONLY_UNMETERED to s.onlyUnmeteredNetwork.toString(),
            KEY_KEEP_SOS_OFF to s.keepEmergencyGestureOff.toString(),
            KEY_KEEP_POWER_ENDS_CALL to s.keepPowerButtonEndsCall.toString(),
            KEY_KEEP_ROTATE_OFF to s.keepAutoRotateOff.toString(),
            KEY_FONT_SCALE to s.fontScalePercent.toString(),
            KEY_TELEGRAM_REPORTS to s.telegramReportsEnabled.toString(),
            KEY_HOME_APP_PACKAGE to s.homeAppPackage,
            KEY_HOME_APP_NAME to s.homeAppName,
        ).also { map ->
            for (key in Restrictions.USER_RESTRICTIONS) map[managedKey(key)] = s.isManaged(key).toString()
        }
    }

    /** One changed setting: its key and the text of the old and new value (see [allValues]). */
    data class Change(val key: String, val old: String, val new: String)

    /** The settings that differ between [before] and [after], sorted by key. */
    fun diff(before: DeviceSettings, after: DeviceSettings): List<Change> {
        val a = allValues(before)
        val b = allValues(after)
        return b.mapNotNull { (key, value) -> a[key]?.takeIf { it != value }?.let { Change(key, it, value) } }
    }

    /** `key: old -> new` per change, `; `-separated, empty values as `-`. For the event log; holds no PIN. */
    fun describe(changes: List<Change>): String =
        changes.joinToString("; ") { "${it.key}: ${it.old.ifEmpty { "-" }} -> ${it.new.ifEmpty { "-" }}" }

    /**
     * Known settings that no change makes less protective. Every other known key has a rule in [lowersProtection];
     * `SettingsCodecTest.everyKnownKeyIsClassifiedForProtection` fails for a key that has neither.
     */
    internal val NEVER_LOWERS: Set<String> = setOf(
        KEY_MISSED_CALLS,
        KEY_SIGNAL_MARKER,
        KEY_CALL_TARGET,
        KEY_LOW_BATTERY,
        KEY_CONTACT_PHOTOS,
        KEY_RETURN_HOME,
        KEY_UPDATE_WINDOW_START,
        KEY_UPDATE_WINDOW_END,
        // Comfort, not protection: a rotating screen or another font size confuses, but endangers nothing.
        KEY_KEEP_ROTATE_OFF,
        KEY_FONT_SCALE,
        // Reports to the caretaker watch the phone; they protect nothing on it, and nothing on it depends on them.
        KEY_TELEGRAM_REPORTS,
        // The blocks move with the home app: the chosen app is always protected. Only the name shown changes.
        KEY_HOME_APP_PACKAGE,
        KEY_HOME_APP_NAME,
    )

    /** [lowersProtection] of the changes from [before] to [after]: the one rule for the admin area and the import. */
    fun lowersProtection(before: DeviceSettings, after: DeviceSettings): List<Change> =
        lowersProtection(diff(before, after))

    /**
     * The changes in [changes] that make the phone less protected, for a confirmation: a restriction no longer
     * managed, call volume protection off, a minimum volume (ring, notification, call) lowered below
     * [DeviceSettings.VOLUME_FLOOR_CONFIRM_BELOW_PERCENT], confirmation before calls off, SIM contacts shown, a
     * default package whose uninstall is no longer blocked, an added package that is no longer protected, early
     * (beta) versions, a shorter stable delay, network traffic allowed over metered networks (it can cost money), and
     * the emergency SOS gesture or the power button ending a call no longer kept.
     */
    fun lowersProtection(changes: List<Change>): List<Change> = changes.filter { c ->
        when {
            c.key.startsWith(MANAGED_PREFIX) -> c.new == "false"
            c.key == KEY_PROTECT_CALL_VOLUME || c.key == KEY_CONFIRM_CALL || c.key == KEY_HIDE_SIM -> c.new == "false"
            // Downloads over mobile data can cost money on a phone without a data flat rate.
            c.key == KEY_ONLY_UNMETERED -> c.new == "false"
            // Five presses of the power button may call emergency services by accident; the power button may no
            // longer end a call.
            c.key == KEY_KEEP_SOS_OFF || c.key == KEY_KEEP_POWER_ENDS_CALL -> c.new == "false"
            c.key == KEY_MIN_RING || c.key == KEY_MIN_NOTIFICATION || c.key == KEY_CALL_FLOOR -> {
                val old = c.old.toIntOrNull() ?: 100
                val new = c.new.toIntOrNull() ?: 0
                new < old && new < DeviceSettings.VOLUME_FLOOR_CONFIRM_BELOW_PERCENT
            }
            c.key == KEY_UNINSTALL_REMOVE -> (c.new.split(',') - c.old.split(',').toSet()).any { it.isNotEmpty() }
            c.key == KEY_UNINSTALL_ADD -> (c.old.split(',') - c.new.split(',').toSet()).any { it.isNotEmpty() }
            // Early (beta) versions reach the phone without the stable delay; a shorter delay tests less.
            c.key == KEY_UPDATE_CHANNEL -> c.new == UpdateChannel.BETA.id && c.old != c.new
            c.key == KEY_UPDATE_DELAY -> (c.new.toIntOrNull() ?: 0) < (c.old.toIntOrNull() ?: 0)
            // NEVER_LOWERS.
            else -> false
        }
    }

    /**
     * What to write so that the stored [raw] says [settings]: known keys whose text differs are put, known keys
     * that are at their default now are removed, unknown keys are never touched. The version is raised to
     * [SCHEMA_VERSION] but never lowered (a newer version wrote the file).
     *
     * With [replace] (an import) the file is made to hold exactly [settings]: unknown keys a newer version left are
     * removed as well, and the version is set to [SCHEMA_VERSION].
     */
    fun changes(raw: Map<String, Any?>, settings: DeviceSettings, replace: Boolean = false): Changes {
        val wanted = encode(settings)
        val puts = wanted.filter { (key, value) -> textOf(raw[key]) != value }.toMutableMap()
        val removes = raw.keys.filterTo(sortedSetOf()) {
            it != KEY_VERSION && it !in wanted && (replace || isKnownKey(it))
        }
        val stored = decode(mapOf(KEY_VERSION to raw[KEY_VERSION])).version
        if (replace) {
            if (textOf(raw[KEY_VERSION]) != SCHEMA_VERSION.toString()) puts[KEY_VERSION] = SCHEMA_VERSION.toString()
        } else if (stored < SCHEMA_VERSION || textOf(raw[KEY_VERSION]) == null) {
            puts[KEY_VERSION] = maxOf(stored, SCHEMA_VERSION).toString()
        }
        return Changes(puts, removes)
    }

    data class Changes(val puts: Map<String, String>, val removes: Set<String>) {
        /** Only the version would change: nothing worth a write. */
        val isEmpty: Boolean get() = removes.isEmpty() && puts.keys.all { it == KEY_VERSION }
    }

    /**
     * Sorted `key=value` lines. Values never contain a line break (numbers, booleans, comma-separated packages, the
     * home app's name as [cleanName] leaves it).
     */
    fun toText(values: Map<String, Any?>): String =
        values.entries.sortedBy { it.key }.mapNotNull { (k, v) -> textOf(v)?.let { "$k=$it" } }.joinToString("\n")

    /** Reverse of [toText]; blank lines, `#` comments and lines without `=` are skipped. */
    fun fromText(text: String): Map<String, String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

    /** The stored value as text; null for a type that is never written (Float, Set) or null. */
    private fun textOf(value: Any?): String? = when (value) {
        is String -> value
        is Boolean, is Int, is Long -> value.toString()
        else -> null
    }

    private fun bool(values: Map<String, Any?>, key: String, default: Boolean, problems: MutableList<String>): Boolean {
        if (!values.containsKey(key)) return default
        return when (textOf(values[key])?.trim()) {
            "true" -> true
            "false" -> false
            else -> {
                problems += key
                default
            }
        }
    }

    private fun percent(
        values: Map<String, Any?>,
        key: String,
        default: Int,
        problems: MutableList<String>,
        range: IntRange = DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT..100,
    ): Int {
        if (!values.containsKey(key)) return default
        val n = textOf(values[key])?.trim()?.toIntOrNull()
        if (n == null) {
            problems += key
            return default
        }
        if (n !in range) problems += key
        return n.coerceIn(range)
    }

    fun isFontScaleChoice(percent: Int): Boolean =
        percent == DeviceSettings.FONT_SCALE_NOT_MANAGED || percent in DeviceSettings.FONT_SCALE_CHOICES

    /** The font size: one of the choices or not managed; anything else is not managed and a problem. */
    private fun fontScale(values: Map<String, Any?>, problems: MutableList<String>): Int {
        if (!values.containsKey(KEY_FONT_SCALE)) return DeviceSettings.DEFAULTS.fontScalePercent
        val n = textOf(values[KEY_FONT_SCALE])?.trim()?.toIntOrNull()
        if (n == null || !isFontScaleChoice(n)) {
            problems += KEY_FONT_SCALE
            return DeviceSettings.FONT_SCALE_NOT_MANAGED
        }
        return n
    }

    private fun channel(values: Map<String, Any?>, problems: MutableList<String>): UpdateChannel {
        if (!values.containsKey(KEY_UPDATE_CHANNEL)) return DeviceSettings.DEFAULTS.updateChannel
        return UpdateChannel.of(textOf(values[KEY_UPDATE_CHANNEL])?.trim()) ?: run {
            problems += KEY_UPDATE_CHANNEL
            DeviceSettings.DEFAULTS.updateChannel
        }
    }

    /** The home app's package: empty if absent; one that [isHomeAppPackage] refuses is empty and a problem. */
    private fun homeAppPackage(values: Map<String, Any?>, problems: MutableList<String>): String {
        if (!values.containsKey(KEY_HOME_APP_PACKAGE)) return ""
        val text = textOf(values[KEY_HOME_APP_PACKAGE])?.trim()
        if (text == null) {
            problems += KEY_HOME_APP_PACKAGE
            return ""
        }
        // The default written out is no problem; it is stored as empty.
        if (text.isEmpty() || text == Config.SIGNAL_PACKAGE) return ""
        if (!isHomeAppPackage(text)) {
            problems += KEY_HOME_APP_PACKAGE
            return ""
        }
        return text
    }

    /** The home app's name; one that is not a clean line ([cleanName]) is cleaned and a problem. */
    private fun homeAppName(values: Map<String, Any?>, problems: MutableList<String>): String {
        if (!values.containsKey(KEY_HOME_APP_NAME)) return ""
        val text = textOf(values[KEY_HOME_APP_NAME])
        if (text == null) {
            problems += KEY_HOME_APP_NAME
            return ""
        }
        val clean = cleanName(text)
        if (clean != text.trim()) problems += KEY_HOME_APP_NAME
        return clean
    }

    private fun packages(values: Map<String, Any?>, key: String, problems: MutableList<String>): Set<String> {
        if (!values.containsKey(key)) return emptySet()
        val text = textOf(values[key])
        if (text == null) {
            problems += key
            return emptySet()
        }
        val entries = text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        val valid = entries.filter(::isPackageName)
        if (valid.size != entries.size) problems += key
        return valid.toSortedSet()
    }
}
