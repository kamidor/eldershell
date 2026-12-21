package dev.eldershell.app.settings

import dev.eldershell.app.Config
import dev.eldershell.app.policy.Restrictions
import dev.eldershell.app.settings.SettingsTransfer.Parsed
import dev.eldershell.app.settings.SettingsTransfer.Refusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTransferTest {
    private val defaults = DeviceSettings.DEFAULTS
    private val header = SettingsTransfer.HEADER + ", app 1.0 (1), schema 1"

    private fun parse(text: String) = SettingsTransfer.parse(text.toByteArray(Charsets.UTF_8))

    private fun ok(text: String) = parse(text) as Parsed.Ok

    private fun refused(text: String) = parse(text) as Parsed.Refused

    @Test
    fun exportHasTheHeaderTheVersionAndOnlyChangedKnownValues() {
        val settings =
            defaults.copy(
                minRingPercent = 50,
                unmanagedRestrictions = setOf(Restrictions.ADD_USER),
                lowBatteryPercent = 30,
            )
        val text = SettingsTransfer.exportText(settings, "2.3 (17)")
        assertEquals(
            "# ElderShell settings, app 2.3 (17), schema 7\n" +
                "low_battery_percent=30\nmanaged.no_add_user=false\nmin_ring_volume_percent=50\nschema_version=7\n",
            text,
        )
        // Nothing but known keys and the version: no PIN, salt, event log or contacts can be in it.
        val keys = text.lines().drop(1).filter { it.isNotBlank() }.map { it.substringBefore('=') }
        assertTrue(keys.toString(), keys.all { it == SettingsCodec.KEY_VERSION || SettingsCodec.isKnownKey(it) })
        // Defaults export to the version alone.
        assertEquals(
            "# ElderShell settings, app x, schema 7\nschema_version=7\n",
            SettingsTransfer.exportText(defaults, "x"),
        )
    }

    @Test
    fun roundTripOfEveryValue() {
        val settings = defaults.copy(
            minRingPercent = 40,
            minNotificationPercent = 90,
            confirmBeforeCall = false,
            showMissedCalls = false,
            showSignalMarker = false,
            uninstallBlockedAdded = setOf("com.example.a", "com.example.b"),
            uninstallBlockedRemoved = setOf(Config.SIGNAL_PACKAGE),
            unmanagedRestrictions = setOf(Restrictions.FACTORY_RESET, Restrictions.CONFIG_WIFI),
            protectCallVolume = false,
            callVolumeTargetPercent = 90,
            callVolumeFloorPercent = 70,
            lowBatteryPercent = 15,
            showContactPhotos = true,
            hideSimContacts = false,
            returnHomeAfterCall = false,
            onlyUnmeteredNetwork = false,
            keepEmergencyGestureOff = false,
            keepPowerButtonEndsCall = false,
            keepAutoRotateOff = false,
            fontScalePercent = 130,
            telegramReportsEnabled = true,
        )
        val parsed = ok(SettingsTransfer.exportText(settings, "1"))
        assertEquals(SettingsCodec.sanitize(settings), parsed.settings)
        assertEquals(7L, parsed.fileVersion)
        assertEquals(emptyList<SettingsTransfer.Adjusted>(), parsed.adjusted)
        assertEquals(emptyList<String>(), parsed.unknownKeys)
        assertEquals(defaults, ok(SettingsTransfer.exportText(defaults, "1")).settings)
    }

    @Test
    fun anImportReplacesEverythingAbsentKeysAreDefaults() {
        val parsed = ok("$header\nschema_version=1\nmin_ring_volume_percent=50\n")
        assertEquals(defaults.copy(minRingPercent = 50), parsed.settings)
        // Windows line ends, a byte order mark, comments and blank lines are fine.
        val crlf = ok("﻿\r\n$header\r\n# a comment\r\n\r\nschema_version=1\r\nhide_sim_contacts=false\r\n")
        assertEquals(defaults.copy(hideSimContacts = false), crlf.settings)
    }

    @Test
    fun aSchema4FileGetsTheDeviceValueDefaults() {
        val parsed = ok("$header\nschema_version=4\nmin_ring_volume_percent=50\nonly_unmetered_network=false\n")
        assertEquals(defaults.copy(minRingPercent = 50, onlyUnmeteredNetwork = false), parsed.settings)
        assertEquals(4L, parsed.fileVersion)
        assertTrue(parsed.settings.keepEmergencyGestureOff)
        assertTrue(parsed.settings.keepPowerButtonEndsCall)
        assertTrue(parsed.settings.keepAutoRotateOff)
        assertEquals(DeviceSettings.FONT_SCALE_NOT_MANAGED, parsed.settings.fontScalePercent)
        assertEquals(emptyList<SettingsTransfer.Adjusted>(), parsed.adjusted)
    }

    @Test
    fun aFontSizeThatIsNotOfferedIsNotManagedAndListed() {
        val parsed = ok("$header\nschema_version=5\nfont_scale_percent=175\nkeep_auto_rotate_off=false\n")
        assertEquals(DeviceSettings.FONT_SCALE_NOT_MANAGED, parsed.settings.fontScalePercent)
        assertEquals(false, parsed.settings.keepAutoRotateOff)
        assertEquals(listOf(SettingsTransfer.Adjusted("font_scale_percent", "175", "0")), parsed.adjusted)
        assertEquals(115, ok("$header\nschema_version=5\nfont_scale_percent=115\n").settings.fontScalePercent)
    }

    @Test
    fun everyRefusal() {
        val tooLarge = ByteArray(SettingsTransfer.MAX_BYTES + 1) { 'a'.code.toByte() }
        assertEquals(Refusal.TOO_LARGE, (SettingsTransfer.parse(tooLarge) as Parsed.Refused).reason)
        assertEquals(
            Refusal.NOT_TEXT,
            (SettingsTransfer.parse(byteArrayOf(0x23, 0xC3.toByte(), 0x28)) as Parsed.Refused).reason,
        )
        assertEquals(Refusal.NOT_TEXT, (SettingsTransfer.parse(null) as Parsed.Refused).reason)
        assertEquals(Refusal.NOT_TEXT, refused("$header\nschema_version=1\u0000\n").reason)
        assertEquals(Refusal.NOT_SETTINGS, refused("").reason)
        assertEquals(Refusal.NOT_SETTINGS, refused("schema_version=1\n").reason)
        assertEquals(Refusal.NOT_SETTINGS, refused("<html><body>hello</body></html>").reason)
        assertEquals(Parsed.Refused(Refusal.MALFORMED_LINE, "3"), refused("$header\nschema_version=1\njust words\n"))
        assertEquals(Parsed.Refused(Refusal.MALFORMED_LINE, "2"), refused("$header\nMin Ring=40\n"))
        assertEquals(Parsed.Refused(Refusal.MALFORMED_LINE, "2"), refused("$header\n=40\n"))
        assertEquals(
            Parsed.Refused(Refusal.DUPLICATE_KEY, "min_ring_volume_percent"),
            refused("$header\nschema_version=1\nmin_ring_volume_percent=40\nmin_ring_volume_percent=90\n"),
        )
        assertEquals(Refusal.NO_VERSION, refused("$header\nmin_ring_volume_percent=40\n").reason)
        assertEquals(Refusal.NO_VERSION, refused("$header\nschema_version=one\n").reason)
        assertEquals(Refusal.NO_VERSION, refused("$header\nschema_version=0\n").reason)
        assertEquals(
            Parsed.Refused(Refusal.NEWER_SCHEMA, "8"),
            refused("$header\nschema_version=8\nmin_ring_volume_percent=40\n"),
        )
    }

    @Test
    fun outOfRangeValuesAreSanitisedAndListed() {
        val parsed = ok(
            "$header\nschema_version=1\nmin_ring_volume_percent=5\nlow_battery_percent=90\n" +
                "call_volume_floor_percent=80\ncall_volume_target_percent=60\nshow_missed_calls=maybe\n" +
                "uninstall_blocked.add=com.example.b,not a package,com.example.a\n",
        )
        assertEquals(DeviceSettings.VOLUME_FLOOR_LOWEST_PERCENT, parsed.settings.minRingPercent)
        assertEquals(DeviceSettings.LOW_BATTERY_HIGHEST_PERCENT, parsed.settings.lowBatteryPercent)
        assertEquals(80, parsed.settings.callVolumeTargetPercent)
        assertEquals(defaults.showMissedCalls, parsed.settings.showMissedCalls)
        assertEquals(setOf("com.example.a", "com.example.b"), parsed.settings.uninstallBlockedAdded)
        assertEquals(
            listOf(
                SettingsTransfer.Adjusted("call_volume_target_percent", "60", "80"),
                SettingsTransfer.Adjusted("low_battery_percent", "90", "50"),
                SettingsTransfer.Adjusted("min_ring_volume_percent", "5", "30"),
                SettingsTransfer.Adjusted("show_missed_calls", "maybe", defaults.showMissedCalls.toString()),
                SettingsTransfer.Adjusted(
                    "uninstall_blocked.add",
                    "com.example.b,not a package,com.example.a",
                    "com.example.a,com.example.b",
                ),
            ),
            parsed.adjusted,
        )
        // Only a different order of the packages is no adjustment.
        assertEquals(
            emptyList<SettingsTransfer.Adjusted>(),
            ok("$header\nschema_version=1\nuninstall_blocked.add=com.example.b, com.example.a\n").adjusted,
        )
    }

    @Test
    fun unknownKeysAreListedButNotApplied() {
        val parsed =
            ok(
                "$header\nschema_version=1\nhidden.add=com.android.settings\nmanaged.no_bluetooth=false\nmin_ring_volume_percent=80\n",
            )
        assertEquals(listOf("hidden.add", "managed.no_bluetooth"), parsed.unknownKeys)
        assertEquals(defaults.copy(minRingPercent = 80), parsed.settings)
    }

    @Test
    fun theConfirmationDiffListsEveryChangeAndCallsOutLowerProtection() {
        val current = defaults.copy(minRingPercent = 80)
        val parsed =
            ok(
                "$header\nschema_version=1\nmanaged.no_safe_boot=false\nmin_notification_volume_percent=40\nshow_contact_photos=true\n",
            )
        val changes = SettingsCodec.diff(current, parsed.settings)
        assertEquals(
            "managed.no_safe_boot: true -> false; min_notification_volume_percent: 70 -> 40; " +
                "min_ring_volume_percent: 80 -> 70; show_contact_photos: false -> true",
            SettingsCodec.describe(changes),
        )
        assertEquals(
            listOf("managed.no_safe_boot", "min_notification_volume_percent"),
            SettingsCodec.lowersProtection(changes).map { it.key },
        )
    }

    @Test
    fun loneCarriageReturnsAreLineBreaks() {
        // CR only (old Mac), CRLF (Windows) and mixed: all the same lines.
        val cr = ok("$header\rschema_version=1\rmin_ring_volume_percent=50\r")
        assertEquals(50, cr.settings.minRingPercent)
        val crlf = ok("$header\r\nschema_version=1\r\nmin_ring_volume_percent=50\r\n")
        assertEquals(50, crlf.settings.minRingPercent)
        // A CR ending a comment does not swallow the setting after it.
        val comment = ok("$header\n# note\rmin_ring_volume_percent=40\nschema_version=1\n")
        assertEquals(40, comment.settings.minRingPercent)
        // A CR inside a package list splits it like a line would: the next line is not key=value.
        assertEquals(
            Refusal.MALFORMED_LINE,
            refused("$header\nschema_version=1\nuninstall_blocked.add=com.example.a\rcom.example.b\n").reason,
        )
    }

    @Test
    fun aSchema1FileStillImports() {
        // Written before schema 2: return_home_after_call is not in it, so the import sets its default (on).
        val parsed = ok("$header\nschema_version=1\nmin_ring_volume_percent=50\n")
        assertEquals(1L, parsed.fileVersion)
        assertEquals(defaults.copy(minRingPercent = 50), parsed.settings)
        assertTrue(parsed.settings.returnHomeAfterCall)
        assertEquals(emptyList<String>(), parsed.unknownKeys)
        // A schema 2 file carries the switched-off value.
        val off = ok("# ElderShell settings, app x, schema 2\nschema_version=2\nreturn_home_after_call=false\n")
        assertEquals(defaults.copy(returnHomeAfterCall = false), off.settings)
        // The new key in a file that claims schema 1 is read all the same (it is known to this version).
        assertEquals(
            defaults.copy(returnHomeAfterCall = false),
            ok("$header\nschema_version=1\nreturn_home_after_call=false\n").settings,
        )
    }

    @Test
    fun aSchema3FileImportsWithOnlyWifiOn() {
        // Written before schema 4: only_unmetered_network is not in it, so the import sets its default (on).
        val parsed = ok("# ElderShell settings, app x, schema 3\nschema_version=3\nupdate_channel=beta\n")
        assertEquals(3L, parsed.fileVersion)
        assertTrue(parsed.settings.onlyUnmeteredNetwork)
        assertEquals(emptyList<SettingsTransfer.Adjusted>(), parsed.adjusted)
        // A schema 4 file carries the switched-off value.
        val off = ok("# ElderShell settings, app x, schema 4\nschema_version=4\nonly_unmetered_network=false\n")
        assertEquals(defaults.copy(onlyUnmeteredNetwork = false), off.settings)
    }

    @Test
    fun anExportSaysWhatItCannotCarry() {
        val text =
            SettingsTransfer.exportText(
                defaults.copy(minRingPercent = 50),
                "x",
                newerVersion = 8,
                unknownKeys = listOf("zeta", "alpha"),
            )
        assertEquals(
            "# ElderShell settings, app x, schema 7\n" +
                "# Not exported: this phone's settings were last written by a newer app version (schema 8); " +
                "settings this app version does not know: alpha, zeta\n" +
                "min_ring_volume_percent=50\nschema_version=7\n",
            text,
        )
        // The comment is no setting: the file still imports.
        assertEquals(50, ok(text).settings.minRingPercent)
        assertEquals(emptyList<String>(), ok(text).unknownKeys)
    }
}
