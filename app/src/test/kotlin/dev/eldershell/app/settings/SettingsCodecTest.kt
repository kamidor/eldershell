package dev.eldershell.app.settings

import dev.eldershell.app.Config
import dev.eldershell.app.guard.VolumeDecision
import dev.eldershell.app.policy.Restrictions
import dev.eldershell.app.update.UpdateChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCodecTest {
    private val defaults = DeviceSettings.DEFAULTS

    @Test
    fun emptyMapIsTheDefaults() {
        val decoded = SettingsCodec.decode(emptyMap())
        assertEquals(defaults, decoded.settings)
        assertEquals(0L, decoded.version)
        assertEquals(emptyList<String>(), decoded.problems)
    }

    @Test
    fun defaultsMatchConfig() {
        assertEquals(Config.MIN_RING_VOLUME_PERCENT, defaults.minRingPercent)
        assertEquals(Config.MIN_NOTIFICATION_VOLUME_PERCENT, defaults.minNotificationPercent)
        assertEquals(Config.CONFIRM_BEFORE_CALL, defaults.confirmBeforeCall)
        assertEquals(Config.SHOW_MISSED_CALLS, defaults.showMissedCalls)
        assertEquals(Config.SHOW_SIGNAL_MARKER, defaults.showSignalMarker)
        assertEquals(Config.UNINSTALL_BLOCKED_PACKAGES, defaults.uninstallBlocked())
        assertTrue(Restrictions.USER_RESTRICTIONS.all(defaults::isManaged))
        assertEquals(Config.GUARD_CALL_VOLUME, defaults.protectCallVolume)
        assertEquals(Config.CALL_VOLUME_TARGET_PERCENT, defaults.callVolumeTargetPercent)
        assertEquals(Config.CALL_VOLUME_FLOOR_PERCENT, defaults.callVolumeFloorPercent)
        assertEquals(Config.LOW_BATTERY_PERCENT, defaults.lowBatteryPercent)
        assertEquals(Config.SHOW_CONTACT_PHOTOS, defaults.showContactPhotos)
        assertEquals(Config.HIDE_SIM_CONTACTS, defaults.hideSimContacts)
        assertEquals(Config.RETURN_HOME_AFTER_CALL, defaults.returnHomeAfterCall)
        assertTrue(defaults.returnHomeAfterCall)
        assertEquals(Config.ONLY_UNMETERED_NETWORK, defaults.onlyUnmeteredNetwork)
        assertTrue(defaults.onlyUnmeteredNetwork)
        assertEquals(Config.KEEP_EMERGENCY_GESTURE_OFF, defaults.keepEmergencyGestureOff)
        assertEquals(Config.KEEP_POWER_BUTTON_ENDS_CALL, defaults.keepPowerButtonEndsCall)
        assertEquals(Config.KEEP_AUTO_ROTATE_OFF, defaults.keepAutoRotateOff)
        assertTrue(defaults.keepEmergencyGestureOff && defaults.keepPowerButtonEndsCall && defaults.keepAutoRotateOff)
        // The font size changes every screen: left alone unless the admin picks one.
        assertEquals(Config.FONT_SCALE_PERCENT, defaults.fontScalePercent)
        assertEquals(DeviceSettings.FONT_SCALE_NOT_MANAGED, defaults.fontScalePercent)
        // The defaults are within their own ranges: sanitising changes nothing.
        assertEquals(defaults, SettingsCodec.sanitize(defaults))
    }

    /**
     * The exact keys of every schema version. A new exportable key needs a new [SettingsCodec.SCHEMA_VERSION] (so an
     * older version refuses a file it cannot fully apply): add the key, raise the version, add its set here.
     */
    @Test
    fun keySetPerSchemaVersion() {
        // Literal on purpose: a new restriction is a new exportable key as well.
        val restrictions = setOf(
            "managed.no_airplane_mode",
            "managed.no_config_mobile_networks",
            "managed.no_config_wifi",
            "managed.no_change_wifi_state",
            "managed.no_factory_reset",
            "managed.no_safe_boot",
            "managed.no_add_user",
            "managed.no_config_locale",
        )
        val schema1 = setOf(
            "schema_version", "min_ring_volume_percent", "min_notification_volume_percent", "confirm_before_call",
            "show_missed_calls", "show_signal_marker", "uninstall_blocked.add", "uninstall_blocked.remove",
            "protect_call_volume", "call_volume_target_percent", "call_volume_floor_percent", "low_battery_percent",
            "show_contact_photos", "hide_sim_contacts",
        ) + restrictions
        val schemas = mapOf(
            1L to schema1,
            2L to schema1 + "return_home_after_call",
            3L to schema1 + "return_home_after_call" + "update_channel" + "update_delay_days" +
                "update_window_start_hour" + "update_window_end_hour",
            4L to schema1 + "return_home_after_call" + "update_channel" + "update_delay_days" +
                "update_window_start_hour" + "update_window_end_hour" + "only_unmetered_network",
            5L to schema1 + "return_home_after_call" + "update_channel" + "update_delay_days" +
                "update_window_start_hour" + "update_window_end_hour" + "only_unmetered_network" +
                "keep_emergency_gesture_off" + "keep_power_button_ends_call" + "keep_auto_rotate_off" +
                "font_scale_percent",
            6L to schema1 + "return_home_after_call" + "update_channel" + "update_delay_days" +
                "update_window_start_hour" + "update_window_end_hour" + "only_unmetered_network" +
                "keep_emergency_gesture_off" + "keep_power_button_ends_call" + "keep_auto_rotate_off" +
                "font_scale_percent" + "telegram_auto_send",
            7L to schema1 + "return_home_after_call" + "update_channel" + "update_delay_days" +
                "update_window_start_hour" + "update_window_end_hour" + "only_unmetered_network" +
                "keep_emergency_gesture_off" + "keep_power_button_ends_call" + "keep_auto_rotate_off" +
                "font_scale_percent" + "telegram_auto_send" + "home_app_package" + "home_app_name",
        )
        assertEquals(
            "the known keys changed: raise SettingsCodec.SCHEMA_VERSION and add the new set here",
            schemas[SettingsCodec.SCHEMA_VERSION],
            SettingsCodec.KNOWN_KEYS,
        )
    }

    @Test
    fun telegramReportsAreOffByDefaultAndInOlderSchemas() {
        assertEquals(false, defaults.telegramReportsEnabled)
        for (version in 0L..5L) {
            val decoded =
                SettingsCodec.decode(mapOf("schema_version" to version.toString(), "show_missed_calls" to "false"))
            assertEquals(false, decoded.settings.telegramReportsEnabled)
            assertEquals(emptyList<String>(), decoded.problems)
        }
        val on = SettingsCodec.decode(mapOf("schema_version" to "6", "telegram_auto_send" to "true"))
        assertEquals(true, on.settings.telegramReportsEnabled)
        assertEquals(mapOf("telegram_auto_send" to "true"), SettingsCodec.encode(on.settings))
    }

    @Test
    fun everyKnownKeyIsCompared() {
        // allValues feeds diff, the import confirmation and the event log: it must hold every known setting.
        assertEquals(
            SettingsCodec.KNOWN_KEYS - SettingsCodec.KEY_VERSION,
            SettingsCodec.allValues(defaults).keys,
        )
        assertEquals(SettingsCodec.KNOWN_KEYS, SettingsCodec.KNOWN_KEYS.filter(SettingsCodec::isKnownKey).toSet())
    }

    @Test
    fun anImportReplacementRemovesUnknownKeysAndSetsTheVersion() {
        val raw = mapOf<String, Any?>(
            "schema_version" to "8",
            "min_ring_volume_percent" to "50",
            "future_setting" to "x",
        )
        val replace = SettingsCodec.changes(raw, defaults.copy(minNotificationPercent = 60), replace = true)
        assertEquals(mapOf("min_notification_volume_percent" to "60", "schema_version" to "7"), replace.puts)
        assertEquals(setOf("min_ring_volume_percent", "future_setting"), replace.removes)
        // An ordinary change keeps unknown keys and the newer version.
        val update = SettingsCodec.changes(raw, defaults.copy(minNotificationPercent = 60))
        assertEquals(mapOf("min_notification_volume_percent" to "60"), update.puts)
        assertEquals(setOf("min_ring_volume_percent"), update.removes)
    }

    @Test
    fun droppingAnAddedProtectionLowersIt() {
        val before = defaults.copy(uninstallBlockedAdded = setOf("com.example.a", "com.example.b"))
        val fewer = before.copy(uninstallBlockedAdded = setOf("com.example.b"))
        assertEquals(
            listOf(SettingsCodec.KEY_UNINSTALL_ADD),
            SettingsCodec.lowersProtection(SettingsCodec.diff(before, fewer)).map { it.key },
        )
        // Adding protection is never flagged.
        assertEquals(
            emptyList<SettingsCodec.Change>(),
            SettingsCodec.lowersProtection(SettingsCodec.diff(fewer, before)),
        )
    }

    @Test
    fun beforeTheSettingsAreLoadedNoChargeHintIsShown() {
        // threshold 0: rememberChargeHint and showChargeHint treat it as off.
        assertEquals(0, DeviceSettings.NOT_LOADED.lowBatteryPercent)
        assertFalse(DeviceSettings.NOT_LOADED.showMissedCalls)
        assertFalse(DeviceSettings.NOT_LOADED.showSignalMarker)
    }

    @Test
    fun aSchema1MapReadsWithReturnHomeOn() {
        // Written by an app version before schema 2: no return_home_after_call key, so its default (on).
        val decoded = SettingsCodec.decode(mapOf("schema_version" to "1", "min_ring_volume_percent" to "50"))
        assertEquals(defaults.copy(minRingPercent = 50), decoded.settings)
        assertTrue(decoded.settings.returnHomeAfterCall)
        assertEquals(1L, decoded.version)
        assertEquals(emptyList<String>(), decoded.problems)
        // The next write raises the version and adds nothing for the default.
        val changes =
            SettingsCodec.changes(mapOf("schema_version" to "1", "min_ring_volume_percent" to "50"), decoded.settings)
        assertEquals(mapOf("schema_version" to "7"), changes.puts)
        assertTrue(changes.isEmpty)
        // Turned off, it is written; an unusable value falls back to on.
        assertEquals(
            "false",
            SettingsCodec.encode(defaults.copy(returnHomeAfterCall = false))[SettingsCodec.KEY_RETURN_HOME],
        )
        val bad = SettingsCodec.decode(mapOf("schema_version" to "2", "return_home_after_call" to "maybe"))
        assertTrue(bad.settings.returnHomeAfterCall)
        assertEquals(listOf("return_home_after_call"), bad.problems)
    }

    @Test
    fun aSchema3MapReadsWithOnlyWifiOn() {
        // Written by an app version before schema 4 (and an export of it): no only_unmetered_network key, so on.
        val raw = mapOf("schema_version" to "3", "update_channel" to "beta", "min_ring_volume_percent" to "50")
        val decoded = SettingsCodec.decode(raw)
        assertTrue(decoded.settings.onlyUnmeteredNetwork)
        assertEquals(defaults.copy(minRingPercent = 50, updateChannel = UpdateChannel.BETA), decoded.settings)
        assertEquals(3L, decoded.version)
        assertEquals(emptyList<String>(), decoded.problems)
        // The next write raises the version and writes nothing for the default.
        assertEquals(mapOf("schema_version" to "7"), SettingsCodec.changes(raw, decoded.settings).puts)
        // Off is written; an unusable value falls back to on.
        assertEquals(
            "false",
            SettingsCodec.encode(defaults.copy(onlyUnmeteredNetwork = false))[SettingsCodec.KEY_ONLY_UNMETERED],
        )
        val bad = SettingsCodec.decode(mapOf("schema_version" to "4", "only_unmetered_network" to "wlan"))
        assertTrue(bad.settings.onlyUnmeteredNetwork)
        assertEquals(listOf("only_unmetered_network"), bad.problems)
    }

    @Test
    fun allowingMeteredNetworksAsksAndOnlyWifiDoesNot() {
        // Downloads over mobile data can cost money: switching "Only over Wi-Fi" off asks, on again never.
        val off = SettingsCodec.diff(defaults, defaults.copy(onlyUnmeteredNetwork = false))
        assertEquals(listOf(SettingsCodec.Change("only_unmetered_network", "true", "false")), off)
        assertEquals(off, SettingsCodec.lowersProtection(off))
        assertEquals(
            emptyList<SettingsCodec.Change>(),
            SettingsCodec.lowersProtection(defaults.copy(onlyUnmeteredNetwork = false), defaults),
        )
    }

    @Test
    fun aSchema4MapReadsWithTheDeviceValuesAtTheirDefaults() {
        // Written by an app version before schema 5 (and an export of it): the three values kept, the font left alone.
        val raw = mapOf("schema_version" to "4", "only_unmetered_network" to "false", "min_ring_volume_percent" to "50")
        val decoded = SettingsCodec.decode(raw)
        assertEquals(defaults.copy(minRingPercent = 50, onlyUnmeteredNetwork = false), decoded.settings)
        assertTrue(decoded.settings.keepEmergencyGestureOff)
        assertTrue(decoded.settings.keepPowerButtonEndsCall)
        assertTrue(decoded.settings.keepAutoRotateOff)
        assertEquals(DeviceSettings.FONT_SCALE_NOT_MANAGED, decoded.settings.fontScalePercent)
        assertEquals(4L, decoded.version)
        assertEquals(emptyList<String>(), decoded.problems)
        // The next write raises the version and writes nothing for the defaults.
        assertEquals(mapOf("schema_version" to "7"), SettingsCodec.changes(raw, decoded.settings).puts)
    }

    @Test
    fun theFontSizeIsOnlyOneOfTheChoices() {
        fun font(value: String) = SettingsCodec.decode(mapOf("schema_version" to "5", "font_scale_percent" to value))
        for (percent in DeviceSettings.FONT_SCALE_CHOICES) {
            assertEquals(percent, font(percent.toString()).settings.fontScalePercent)
            assertEquals(emptyList<String>(), font(percent.toString()).problems)
        }
        assertEquals(0, font("0").settings.fontScalePercent)
        // Anything else (a size not offered, garbage) is left alone: not managed, and reported.
        for (bad in listOf("120", "200", "-5", "big", "1.3")) {
            assertEquals(bad, DeviceSettings.FONT_SCALE_NOT_MANAGED, font(bad).settings.fontScalePercent)
            assertEquals(bad, listOf("font_scale_percent"), font(bad).problems)
        }
        assertEquals(0, SettingsCodec.sanitize(defaults.copy(fontScalePercent = 175)).fontScalePercent)
        assertEquals(130, SettingsCodec.sanitize(defaults.copy(fontScalePercent = 130)).fontScalePercent)
        // Every choice is a step of the stock slider and well inside the platform's 0.25 to 5.0.
        assertTrue(DeviceSettings.FONT_SCALE_CHOICES.all { it in 100..130 })
    }

    @Test
    fun lettingGoOfSosOrThePowerButtonAsksAndTheComfortValuesDoNot() {
        fun lowers(change: (DeviceSettings) -> DeviceSettings) =
            SettingsCodec.lowersProtection(defaults, change(defaults)).map { it.key }
        assertEquals(listOf("keep_emergency_gesture_off"), lowers { it.copy(keepEmergencyGestureOff = false) })
        assertEquals(listOf("keep_power_button_ends_call"), lowers { it.copy(keepPowerButtonEndsCall = false) })
        assertEquals(emptyList<String>(), lowers { it.copy(keepAutoRotateOff = false) })
        assertEquals(emptyList<String>(), lowers { it.copy(fontScalePercent = 130) })
        // Keeping them again never asks.
        val loose =
            defaults.copy(keepEmergencyGestureOff = false, keepPowerButtonEndsCall = false, fontScalePercent = 130)
        assertEquals(emptyList<SettingsCodec.Change>(), SettingsCodec.lowersProtection(loose, defaults))
    }

    @Test
    fun turningReturnHomeOffIsNoLoweredProtection() {
        val changes = SettingsCodec.diff(defaults, defaults.copy(returnHomeAfterCall = false))
        assertEquals(listOf(SettingsCodec.Change("return_home_after_call", "true", "false")), changes)
        assertEquals(emptyList<SettingsCodec.Change>(), SettingsCodec.lowersProtection(changes))
    }

    @Test
    fun defaultsEncodeToNothing() {
        assertEquals(emptyMap<String, String>(), SettingsCodec.encode(defaults))
    }

    @Test
    fun roundTripOfEveryValue() {
        val changed = DeviceSettings(
            minRingPercent = 40,
            minNotificationPercent = 90,
            confirmBeforeCall = !defaults.confirmBeforeCall,
            showMissedCalls = !defaults.showMissedCalls,
            showSignalMarker = !defaults.showSignalMarker,
            uninstallBlockedAdded = setOf("com.example.b", "com.example.a"),
            uninstallBlockedRemoved = setOf(Config.SIGNAL_PACKAGE),
            unmanagedRestrictions = setOf(Restrictions.FACTORY_RESET, Restrictions.AIRPLANE_MODE),
            protectCallVolume = !defaults.protectCallVolume,
            callVolumeTargetPercent = 90,
            callVolumeFloorPercent = 50,
            lowBatteryPercent = 35,
            showContactPhotos = !defaults.showContactPhotos,
            hideSimContacts = !defaults.hideSimContacts,
            returnHomeAfterCall = !defaults.returnHomeAfterCall,
            updateChannel = UpdateChannel.BETA,
            updateDelayDays = 14,
            updateWindowStartHour = 22,
            updateWindowEndHour = 23,
            onlyUnmeteredNetwork = !defaults.onlyUnmeteredNetwork,
            keepEmergencyGestureOff = !defaults.keepEmergencyGestureOff,
            keepPowerButtonEndsCall = !defaults.keepPowerButtonEndsCall,
            keepAutoRotateOff = !defaults.keepAutoRotateOff,
            fontScalePercent = 115,
            telegramReportsEnabled = !defaults.telegramReportsEnabled,
            homeAppPackage = "com.example.messenger",
            homeAppName = "Messenger = chat, talk",
        )
        val encoded = SettingsCodec.encode(changed)
        assertEquals("false", encoded[SettingsCodec.KEY_RETURN_HOME])
        assertEquals(changed.minRingPercent.toString(), encoded[SettingsCodec.KEY_MIN_RING])
        assertEquals("90", encoded[SettingsCodec.KEY_CALL_TARGET])
        assertEquals("50", encoded[SettingsCodec.KEY_CALL_FLOOR])
        assertEquals("35", encoded[SettingsCodec.KEY_LOW_BATTERY])
        assertEquals(defaults.hideSimContacts.not().toString(), encoded[SettingsCodec.KEY_HIDE_SIM])
        assertEquals("com.example.a,com.example.b", encoded[SettingsCodec.KEY_UNINSTALL_ADD])
        assertEquals("false", encoded["managed.no_factory_reset"])
        assertEquals(SettingsCodec.sanitize(changed), SettingsCodec.decode(encoded).settings)
        // And through the text form.
        val text = SettingsCodec.toText(encoded)
        assertEquals(SettingsCodec.sanitize(changed), SettingsCodec.decode(SettingsCodec.fromText(text)).settings)
    }

    // DeviceSettings has no constructor defaults, so a new field does not compile here until it gets a value that
    // differs from its default. Every field must then be written under a known key, read back unchanged and be
    // removable again: a key missing from FIXED_KEYS, encode or decode fails here.
    @Test
    fun everyFieldRoundTripsUnderAKnownKey() {
        val changed = DeviceSettings(
            minRingPercent = 40,
            minNotificationPercent = 90,
            confirmBeforeCall = !defaults.confirmBeforeCall,
            showMissedCalls = !defaults.showMissedCalls,
            showSignalMarker = !defaults.showSignalMarker,
            uninstallBlockedAdded = setOf("com.example.a"),
            uninstallBlockedRemoved = setOf(Config.SIGNAL_PACKAGE),
            unmanagedRestrictions = Restrictions.USER_RESTRICTIONS.toSet(),
            protectCallVolume = !defaults.protectCallVolume,
            callVolumeTargetPercent = 90,
            callVolumeFloorPercent = 40,
            lowBatteryPercent = 35,
            showContactPhotos = !defaults.showContactPhotos,
            hideSimContacts = !defaults.hideSimContacts,
            returnHomeAfterCall = !defaults.returnHomeAfterCall,
            updateChannel = UpdateChannel.BETA,
            updateDelayDays = 14,
            updateWindowStartHour = 22,
            updateWindowEndHour = 23,
            onlyUnmeteredNetwork = !defaults.onlyUnmeteredNetwork,
            keepEmergencyGestureOff = !defaults.keepEmergencyGestureOff,
            keepPowerButtonEndsCall = !defaults.keepPowerButtonEndsCall,
            keepAutoRotateOff = !defaults.keepAutoRotateOff,
            fontScalePercent = 115,
            telegramReportsEnabled = !defaults.telegramReportsEnabled,
            homeAppPackage = "com.example.messenger",
            homeAppName = "Messenger = chat, talk",
        )
        // Already sanitised, and every field away from its default.
        assertEquals(changed, SettingsCodec.sanitize(changed))
        val everyKey = SettingsCodec.KNOWN_KEYS - SettingsCodec.KEY_VERSION
        assertEquals(everyKey, SettingsCodec.allValues(changed).keys)
        assertEquals(everyKey, SettingsCodec.diff(defaults, changed).map { it.key }.toSet())

        val encoded = SettingsCodec.encode(changed)
        assertEquals(everyKey, encoded.keys)
        val stored = encoded + (SettingsCodec.KEY_VERSION to SettingsCodec.SCHEMA_VERSION)
        val decoded = SettingsCodec.decode(stored)
        assertEquals(changed, decoded.settings)
        assertEquals(emptyList<String>(), decoded.problems)

        // Back to the defaults (not an import): every written key is removed again.
        val back = SettingsCodec.changes(stored, defaults)
        assertEquals(encoded.keys, back.removes)
        assertEquals(emptyMap<String, String>(), back.puts)
    }

    @Test
    fun textFormIsSortedAndStable() {
        val text = SettingsCodec.toText(
            mapOf(
                "show_missed_calls" to "false",
                "managed.no_safe_boot" to "false",
                "schema_version" to 1L,
                "min_ring_volume_percent" to 50,
            ),
        )
        assertEquals(
            "managed.no_safe_boot=false\nmin_ring_volume_percent=50\nschema_version=1\nshow_missed_calls=false",
            text,
        )
        assertEquals(
            mapOf("a" to "1", "b" to "x=y"),
            SettingsCodec.fromText("# comment\n\n a = 1 \nno equals sign\nb=x=y\n"),
        )
    }

    @Test
    fun wrongTypePerKeyIsItsDefault() {
        val decoded = SettingsCodec.decode(
            mapOf(
                SettingsCodec.KEY_MIN_RING to 1.5f,
                SettingsCodec.KEY_MIN_NOTIFICATION to "loud",
                SettingsCodec.KEY_CONFIRM_CALL to "yes",
                SettingsCodec.KEY_MISSED_CALLS to setOf("x"),
                SettingsCodec.KEY_SIGNAL_MARKER to null,
                SettingsCodec.KEY_UNINSTALL_ADD to 7.0,
                "managed.no_safe_boot" to "maybe",
                SettingsCodec.KEY_VERSION to "one",
            ),
        )
        assertEquals(defaults, decoded.settings)
        assertEquals(
            setOf(
                SettingsCodec.KEY_MIN_RING,
                SettingsCodec.KEY_MIN_NOTIFICATION,
                SettingsCodec.KEY_CONFIRM_CALL,
                SettingsCodec.KEY_MISSED_CALLS,
                SettingsCodec.KEY_SIGNAL_MARKER,
                SettingsCodec.KEY_UNINSTALL_ADD,
                "managed.no_safe_boot",
                SettingsCodec.KEY_VERSION,
            ),
            decoded.problems.toSet(),
        )
    }

    @Test
    fun otherStoredTypesAreAccepted() {
        val decoded = SettingsCodec.decode(
            mapOf(
                SettingsCodec.KEY_MIN_RING to 50,
                SettingsCodec.KEY_MIN_NOTIFICATION to 60L,
                SettingsCodec.KEY_CONFIRM_CALL to false,
                SettingsCodec.KEY_VERSION to 1,
            ),
        )
        assertEquals(50, decoded.settings.minRingPercent)
        assertEquals(60, decoded.settings.minNotificationPercent)
        assertFalse(decoded.settings.confirmBeforeCall)
        assertEquals(1L, decoded.version)
        assertEquals(emptyList<String>(), decoded.problems)
    }

    @Test
    fun numbersOutOfRangeAreClamped() {
        val low =
            SettingsCodec.decode(mapOf(SettingsCodec.KEY_MIN_RING to "0", SettingsCodec.KEY_MIN_NOTIFICATION to "-5"))
        assertEquals(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, low.settings.minRingPercent)
        assertEquals(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, low.settings.minNotificationPercent)
        assertEquals(2, low.problems.size)
        val high = SettingsCodec.decode(mapOf(SettingsCodec.KEY_MIN_RING to "250"))
        assertEquals(100, high.settings.minRingPercent)
    }

    @Test
    fun sanitizeAtTheBounds() {
        fun ring(p: Int) = SettingsCodec.sanitize(defaults.copy(minRingPercent = p)).minRingPercent
        assertEquals(30, ring(29))
        assertEquals(30, ring(30))
        assertEquals(31, ring(31))
        assertEquals(100, ring(100))
        assertEquals(100, ring(101))
        assertEquals(30, ring(Int.MIN_VALUE))
        fun notification(p: Int) =
            SettingsCodec.sanitize(defaults.copy(minNotificationPercent = p)).minNotificationPercent
        assertEquals(30, notification(0))
        assertEquals(100, notification(Int.MAX_VALUE))
    }

    @Test
    fun theLowestFloorNeverMeansSilent() {
        for (max in 1..30) {
            assertTrue("max=$max", VolumeDecision.minimumIndex(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, max) >= 1)
        }
    }

    @Test
    fun packageListsKeepOnlyValidNamesAndRemovalWins() {
        val decoded = SettingsCodec.decode(
            mapOf(
                SettingsCodec.KEY_UNINSTALL_ADD to "com.example.a, not a package,com.example.b,,../x",
                SettingsCodec.KEY_UNINSTALL_REMOVE to "com.example.b\n${Config.SIGNAL_PACKAGE}",
            ),
        )
        assertEquals(setOf("com.example.a"), decoded.settings.uninstallBlockedAdded)
        assertEquals(setOf("com.example.b", Config.SIGNAL_PACKAGE), decoded.settings.uninstallBlockedRemoved)
        assertEquals(listOf(SettingsCodec.KEY_UNINSTALL_ADD), decoded.problems)
        assertEquals(listOf("com.example.a"), decoded.settings.uninstallBlocked())
    }

    @Test
    fun uninstallBlockedIsDefaultsPlusAdditionsMinusRemovals() {
        val s = defaults.copy(uninstallBlockedAdded = setOf("com.example.z", "com.example.a"))
        assertEquals(Config.UNINSTALL_BLOCKED_PACKAGES + listOf("com.example.a", "com.example.z"), s.uninstallBlocked())
        assertEquals(
            listOf("com.example.a"),
            s.copy(uninstallBlockedRemoved = setOf("com.example.z", Config.SIGNAL_PACKAGE)).uninstallBlocked(),
        )
    }

    @Test
    fun onlyKnownRestrictionsCanBeUnmanaged() {
        val decoded =
            SettingsCodec.decode(mapOf("managed.no_such_restriction" to "false", "managed.no_add_user" to "false"))
        assertEquals(setOf(Restrictions.ADD_USER), decoded.settings.unmanagedRestrictions)
        assertFalse(SettingsCodec.isKnownKey("managed.no_such_restriction"))
        assertEquals(
            setOf(Restrictions.ADD_USER),
            SettingsCodec
                .sanitize(defaults.copy(unmanagedRestrictions = setOf("x", Restrictions.ADD_USER)))
                .unmanagedRestrictions,
        )
        // "true" is the default: decoded as managed.
        assertTrue(
            SettingsCodec.decode(mapOf("managed.no_add_user" to "true")).settings.isManaged(Restrictions.ADD_USER),
        )
    }

    @Test
    fun everyRestrictionCanBeUnmanaged() {
        val all = defaults.copy(unmanagedRestrictions = Restrictions.USER_RESTRICTIONS.toSet())
        assertEquals(
            all.unmanagedRestrictions,
            SettingsCodec.decode(SettingsCodec.encode(all)).settings.unmanagedRestrictions,
        )
    }

    @Test
    fun migrationFromVersionZeroKeepsTheValues() {
        val v0 = mapOf<String, Any?>(SettingsCodec.KEY_MIN_RING to "50")
        assertEquals(v0, SettingsCodec.migrate(v0, 0))
        val decoded = SettingsCodec.decode(v0)
        assertEquals(0L, decoded.version)
        assertEquals(50, decoded.settings.minRingPercent)
        // The first write records the version.
        assertEquals("7", SettingsCodec.changes(v0, decoded.settings).puts[SettingsCodec.KEY_VERSION])
    }

    @Test
    fun aHigherVersionIsReadAndNeverWrittenDown() {
        val raw =
            mapOf<String, Any?>(SettingsCodec.KEY_VERSION to "8", SettingsCodec.KEY_MIN_RING to "40", "new_key" to "x")
        val decoded = SettingsCodec.decode(raw)
        assertEquals(8L, decoded.version)
        assertEquals(40, decoded.settings.minRingPercent)
        val changes = SettingsCodec.changes(raw, decoded.settings.copy(minRingPercent = 60))
        assertEquals(mapOf(SettingsCodec.KEY_MIN_RING to "60"), changes.puts)
        assertEquals(emptySet<String>(), changes.removes)
    }

    @Test
    fun changesTouchOnlyKnownKeys() {
        val raw = mapOf<String, Any?>(
            SettingsCodec.KEY_VERSION to "7",
            SettingsCodec.KEY_MIN_RING to "40",
            SettingsCodec.KEY_CONFIRM_CALL to "false",
            "managed.no_such_restriction" to "false",
            "future.setting" to 3L,
        )
        val changes = SettingsCodec.changes(raw, defaults.copy(minRingPercent = 40))
        assertEquals(emptyMap<String, String>(), changes.puts)
        assertEquals(setOf(SettingsCodec.KEY_CONFIRM_CALL), changes.removes)
        assertFalse(changes.isEmpty)
        assertTrue(SettingsCodec.changes(raw, defaults.copy(minRingPercent = 40, confirmBeforeCall = false)).isEmpty)
    }

    @Test
    fun decodeNeverThrowsOnHostileInput() {
        val hostile = mapOf<String, Any?>(
            SettingsCodec.KEY_VERSION to Long.MIN_VALUE,
            SettingsCodec.KEY_MIN_RING to Long.MAX_VALUE,
            SettingsCodec.KEY_UNINSTALL_ADD to ",".repeat(10_000),
            "managed." to "false",
            "" to null,
        )
        val decoded = SettingsCodec.decode(hostile)
        assertEquals(0L, decoded.version)
        assertEquals(defaults.minRingPercent, decoded.settings.minRingPercent)
        assertEquals(emptySet<String>(), decoded.settings.uninstallBlockedAdded)
    }

    @Test
    fun callVolumeAndBatteryAreKeptInTheirRanges() {
        // The floor is never below the lowest minimum; a target under the floor is raised, the floor never lowered.
        val s =
            SettingsCodec.sanitize(
                defaults.copy(callVolumeFloorPercent = 10, callVolumeTargetPercent = 5, lowBatteryPercent = 0),
            )
        assertEquals(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, s.callVolumeFloorPercent)
        assertEquals(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, s.callVolumeTargetPercent)
        assertEquals(DeviceSettings.LOW_BATTERY_LOWEST_PERCENT, s.lowBatteryPercent)
        val high =
            SettingsCodec.sanitize(
                defaults.copy(callVolumeFloorPercent = 90, callVolumeTargetPercent = 70, lowBatteryPercent = 80),
            )
        assertEquals(90, high.callVolumeFloorPercent)
        assertEquals(90, high.callVolumeTargetPercent)
        assertEquals(DeviceSettings.LOW_BATTERY_HIGHEST_PERCENT, high.lowBatteryPercent)
        // Read from the file: out of range is clamped and listed.
        val decoded = SettingsCodec.decode(
            mapOf(
                SettingsCodec.KEY_CALL_FLOOR to "5",
                SettingsCodec.KEY_LOW_BATTERY to "99",
                SettingsCodec.KEY_CONTACT_PHOTOS to "yes",
            ),
        )
        assertEquals(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, decoded.settings.callVolumeFloorPercent)
        assertEquals(DeviceSettings.LOW_BATTERY_HIGHEST_PERCENT, decoded.settings.lowBatteryPercent)
        assertEquals(defaults.showContactPhotos, decoded.settings.showContactPhotos)
        assertEquals(
            listOf(
                SettingsCodec.KEY_CALL_FLOOR,
                SettingsCodec.KEY_LOW_BATTERY,
                SettingsCodec.KEY_CONTACT_PHOTOS,
            ).sorted(),
            decoded.problems.sorted(),
        )
    }

    @Test
    fun diffListsEveryChangedValueOldToNew() {
        val after = defaults.copy(
            minRingPercent = 40,
            unmanagedRestrictions = setOf(Restrictions.SAFE_BOOT),
            uninstallBlockedAdded = setOf("com.example.a"),
            protectCallVolume = false,
        )
        val diff = SettingsCodec.diff(defaults, after)
        assertEquals(
            listOf(
                SettingsCodec.Change("managed.no_safe_boot", "true", "false"),
                SettingsCodec.Change(SettingsCodec.KEY_MIN_RING, defaults.minRingPercent.toString(), "40"),
                SettingsCodec.Change(SettingsCodec.KEY_PROTECT_CALL_VOLUME, "true", "false"),
                SettingsCodec.Change(SettingsCodec.KEY_UNINSTALL_ADD, "", "com.example.a"),
            ),
            diff,
        )
        assertEquals(
            "managed.no_safe_boot: true -> false; min_ring_volume_percent: 70 -> 40; " +
                "protect_call_volume: true -> false; " +
                "uninstall_blocked.add: - -> com.example.a",
            SettingsCodec.describe(diff),
        )
        assertEquals(emptyList<SettingsCodec.Change>(), SettingsCodec.diff(after, after))
    }

    @Test
    fun lowersProtectionFlagsOnlyWhatMakesThePhoneLessSafe() {
        val lower = defaults.copy(
            unmanagedRestrictions = setOf(Restrictions.FACTORY_RESET),
            protectCallVolume = false,
            confirmBeforeCall = false,
            hideSimContacts = false,
            minRingPercent = 40,
            minNotificationPercent = 60,
            callVolumeFloorPercent = 30,
            callVolumeTargetPercent = 30,
            uninstallBlockedRemoved = setOf(Config.SIGNAL_PACKAGE),
            showSignalMarker = false,
        )
        val flagged = SettingsCodec.lowersProtection(SettingsCodec.diff(defaults, lower)).map { it.key }.toSet()
        assertEquals(
            setOf(
                "managed.no_factory_reset",
                SettingsCodec.KEY_PROTECT_CALL_VOLUME,
                SettingsCodec.KEY_CONFIRM_CALL,
                SettingsCodec.KEY_HIDE_SIM,
                SettingsCodec.KEY_MIN_RING,
                SettingsCodec.KEY_CALL_FLOOR,
                SettingsCodec.KEY_UNINSTALL_REMOVE,
            ),
            flagged,
        )
        // The way back is never flagged.
        assertEquals(
            emptyList<SettingsCodec.Change>(),
            SettingsCodec.lowersProtection(SettingsCodec.diff(lower, defaults)),
        )
    }

    // Every known key either can lower the protection (a rule in lowersProtection) or is listed as never lowering it:
    // a new key with neither fails here instead of being harmless by default, in the import and the admin area alike.
    @Test
    fun everyKnownKeyIsClassifiedForProtection() {
        val pool = listOf("true", "false", "0", "1", "30", "49", "100", "", "com.example.a", "stable", "beta", "off")
        fun canLower(key: String) = pool.any { old ->
            pool.any { new ->
                old != new &&
                    SettingsCodec.lowersProtection(listOf(SettingsCodec.Change(key, old, new))).isNotEmpty()
            }
        }
        val keys = SettingsCodec.KNOWN_KEYS - SettingsCodec.KEY_VERSION
        assertTrue(keys.containsAll(SettingsCodec.NEVER_LOWERS))
        for (key in keys) {
            assertEquals(key, key !in SettingsCodec.NEVER_LOWERS, canLower(key))
        }
    }

    // The admin area asks through the same rule: each control's change, as it asked before the rule was shared.
    @Test
    fun theAdminAreaAsksForExactlyTheseChanges() {
        fun asks(before: DeviceSettings = defaults, change: (DeviceSettings) -> DeviceSettings) =
            SettingsCodec.lowersProtection(before, change(before)).isNotEmpty()
        val restriction = Restrictions.USER_RESTRICTIONS.first()
        // Switches: off asks for the protective ones, on never; the others never ask.
        assertTrue(asks { it.copy(unmanagedRestrictions = setOf(restriction)) })
        assertFalse(
            asks(defaults.copy(unmanagedRestrictions = setOf(restriction))) {
                it.copy(
                    unmanagedRestrictions = emptySet(),
                )
            },
        )
        assertTrue(asks { it.copy(protectCallVolume = false) })
        assertFalse(asks(defaults.copy(protectCallVolume = false)) { it.copy(protectCallVolume = true) })
        assertTrue(asks { it.copy(confirmBeforeCall = false) })
        assertFalse(asks(defaults.copy(confirmBeforeCall = false)) { it.copy(confirmBeforeCall = true) })
        assertTrue(asks { it.copy(hideSimContacts = false) })
        assertFalse(asks(defaults.copy(hideSimContacts = false)) { it.copy(hideSimContacts = true) })
        for (on in listOf(true, false)) {
            assertFalse(asks { it.copy(showMissedCalls = on) })
            assertFalse(asks { it.copy(showSignalMarker = on) })
            assertFalse(asks { it.copy(showContactPhotos = on) })
            assertFalse(asks { it.copy(returnHomeAfterCall = on) })
        }
        // Minimum volumes: only lowered and below 50 %; the call target and the charge hint never.
        assertTrue(asks { it.copy(minRingPercent = 40) })
        assertTrue(asks { it.copy(minNotificationPercent = 30) })
        assertTrue(asks { it.copy(callVolumeFloorPercent = 45) })
        assertFalse(asks { it.copy(minRingPercent = 50) })
        assertTrue(asks(defaults.copy(minRingPercent = 45)) { it.copy(minRingPercent = 40) })
        assertFalse(asks(defaults.copy(minRingPercent = 40)) { it.copy(minRingPercent = 45) })
        assertFalse(asks(defaults.copy(minRingPercent = 40)) { it.copy(minRingPercent = defaults.minRingPercent) })
        assertFalse(asks { it.copy(callVolumeTargetPercent = 30) })
        assertFalse(asks { it.copy(lowBatteryPercent = 10) })
        // Updates: beta and a shorter delay ask; stable, off, a longer delay and the window do not.
        assertTrue(asks { it.copy(updateChannel = UpdateChannel.BETA) })
        assertFalse(asks { it.copy(updateChannel = UpdateChannel.OFF) })
        assertFalse(
            asks(defaults.copy(updateChannel = UpdateChannel.BETA)) { it.copy(updateChannel = UpdateChannel.STABLE) },
        )
        assertTrue(asks { it.copy(updateDelayDays = 3) })
        assertFalse(asks { it.copy(updateDelayDays = 14) })
        assertTrue(asks(defaults.copy(updateDelayDays = 14)) { it.copy(updateDelayDays = defaults.updateDelayDays) })
        assertFalse(asks { it.copy(updateWindowStartHour = 22, updateWindowEndHour = 23) })
        // Only over Wi-Fi: off asks (mobile data can cost money), on never.
        assertTrue(asks { it.copy(onlyUnmeteredNetwork = false) })
        assertFalse(asks(defaults.copy(onlyUnmeteredNetwork = false)) { it.copy(onlyUnmeteredNetwork = true) })
    }
}
