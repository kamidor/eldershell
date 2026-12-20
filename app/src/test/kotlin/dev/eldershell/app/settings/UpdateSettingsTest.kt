package dev.eldershell.app.settings

import dev.eldershell.app.update.UpdateChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSettingsTest {
    private val defaults = DeviceSettings.DEFAULTS

    private fun decode(vararg pairs: Pair<String, String>) =
        SettingsCodec.decode(mapOf(SettingsCodec.KEY_VERSION to "3") + pairs.toMap())

    @Test
    fun defaults() {
        assertEquals(UpdateChannel.STABLE, defaults.updateChannel)
        assertEquals(7, defaults.updateDelayDays)
        assertEquals(2, defaults.updateWindowStartHour)
        assertEquals(5, defaults.updateWindowEndHour)
        assertTrue(SettingsCodec.encode(defaults).keys.none { it.startsWith("update_") })
    }

    @Test
    fun roundTrip() {
        val s = defaults.copy(
            updateChannel = UpdateChannel.BETA,
            updateDelayDays = 3,
            updateWindowStartHour = 23,
            updateWindowEndHour = 4,
        )
        val encoded = SettingsCodec.encode(s)
        assertEquals(
            mapOf(
                "update_channel" to "beta",
                "update_delay_days" to "3",
                "update_window_start_hour" to "23",
                "update_window_end_hour" to "4",
            ),
            encoded,
        )
        val d = SettingsCodec.decode(encoded + (SettingsCodec.KEY_VERSION to "3"))
        assertEquals(s, d.settings)
        assertEquals(emptyList<String>(), d.problems)
        assertEquals(UpdateChannel.OFF, decode("update_channel" to "off").settings.updateChannel)
    }

    @Test
    fun unusableValuesFallBack() {
        val d = decode("update_channel" to "nightly", "update_delay_days" to "0")
        assertEquals(UpdateChannel.STABLE, d.settings.updateChannel)
        assertEquals(1, d.settings.updateDelayDays)
        assertEquals(listOf("update_channel", "update_delay_days"), d.problems)
        assertEquals(30, decode("update_delay_days" to "400").settings.updateDelayDays)
        assertEquals(7, decode("update_delay_days" to "x").settings.updateDelayDays)
    }

    @Test
    fun windowIsSanitisedAsAPair() {
        fun window(start: String, end: String) =
            decode("update_window_start_hour" to start, "update_window_end_hour" to end).let {
                Triple(it.settings.updateWindowStartHour, it.settings.updateWindowEndHour, it.problems)
            }
        assertEquals(Triple(1, 6, emptyList<String>()), window("1", "6"))
        assertEquals(Triple(20, 4, emptyList<String>()), window("20", "4"))
        assertEquals(Triple(0, 8, emptyList<String>()), window("0", "8"))
        // Daytime, empty, reversed, too long, out of range: the default window as a whole.
        for ((start, end) in listOf(
            "12" to "14",
            "3" to "3",
            "5" to "2",
            "20" to "6",
            "7" to "9",
            "25" to "12",
            "x" to "14",
        )) {
            val (s, e, problems) = window(start, end)
            assertEquals("$start-$end", 2 to 5, s to e)
            assertTrue("$start-$end", problems.isNotEmpty())
        }
        assertFalse(DeviceSettings.isValidUpdateWindow(19, 22))
        assertTrue(DeviceSettings.isValidUpdateWindow(20, 21))
        assertTrue(DeviceSettings.isValidUpdateWindow(7, 8))
        assertFalse(DeviceSettings.isValidUpdateWindow(8, 9))
    }

    @Test
    fun betaAndShorterDelayLowerProtection() {
        fun lowers(after: DeviceSettings, before: DeviceSettings = defaults) =
            SettingsCodec.lowersProtection(SettingsCodec.diff(before, after)).map { it.key }
        assertEquals(listOf("update_channel"), lowers(defaults.copy(updateChannel = UpdateChannel.BETA)))
        assertEquals(
            listOf("update_channel"),
            lowers(defaults.copy(updateChannel = UpdateChannel.BETA), defaults.copy(updateChannel = UpdateChannel.OFF)),
        )
        assertEquals(emptyList<String>(), lowers(defaults.copy(updateChannel = UpdateChannel.OFF)))
        assertEquals(listOf("update_delay_days"), lowers(defaults.copy(updateDelayDays = 2)))
        assertEquals(emptyList<String>(), lowers(defaults.copy(updateDelayDays = 10)))
        assertEquals(emptyList<String>(), lowers(defaults.copy(updateWindowStartHour = 1)))
    }

    @Test
    fun anImportCannotChooseTheRepository() {
        val text = "# ElderShell settings, app x, schema 3\nschema_version=3\nupdate_channel=beta\n" +
            "update_repository=evil/repo\nupdate_base_url=http://evil.example\n"
        val parsed = SettingsTransfer.parse(text.toByteArray()) as SettingsTransfer.Parsed.Ok
        assertEquals(UpdateChannel.BETA, parsed.settings.updateChannel)
        assertEquals(listOf("update_base_url", "update_repository"), parsed.unknownKeys.sorted())
        assertTrue(SettingsCodec.KNOWN_KEYS.none { "repo" in it || "url" in it })
    }

    @Test
    fun olderSchemaReadsTheUpdateDefaults() {
        val d = SettingsCodec.decode(mapOf(SettingsCodec.KEY_VERSION to "2", "return_home_after_call" to "false"))
        assertEquals(UpdateChannel.STABLE, d.settings.updateChannel)
        assertEquals(emptyList<String>(), d.problems)
    }
}
