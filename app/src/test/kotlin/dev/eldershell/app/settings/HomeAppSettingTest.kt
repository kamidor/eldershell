package dev.eldershell.app.settings

import dev.eldershell.app.Config
import dev.eldershell.app.markers.markerPackageOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The home app setting: default, storage, validation on import, and the package the marker watches. */
class HomeAppSettingTest {
    private val defaults = DeviceSettings.DEFAULTS
    private val pkg = SettingsCodec.KEY_HOME_APP_PACKAGE
    private val name = SettingsCodec.KEY_HOME_APP_NAME

    private fun decode(vararg values: Pair<String, String>) =
        SettingsCodec.decode(mapOf(SettingsCodec.KEY_VERSION to "7") + values)

    @Test
    fun theDefaultIsSignalAndOlderFilesReadAsIt() {
        assertEquals("", defaults.homeAppPackage)
        assertEquals("", defaults.homeAppName)
        assertEquals(Config.SIGNAL_PACKAGE, defaults.homeApp)
        for (version in 0L..6L) {
            val values = mapOf("schema_version" to version.toString(), "min_ring_volume_percent" to "40")
            val decoded = SettingsCodec.decode(values)
            assertEquals(Config.SIGNAL_PACKAGE, decoded.settings.homeApp)
            assertTrue(decoded.settings.homeAppIsDefault)
            assertEquals(emptyList<String>(), decoded.problems)
        }
    }

    @Test
    fun aChosenAppRoundTripsThroughTheTextForm() {
        val chosen = defaults.copy(homeAppPackage = "org.telegram.messenger", homeAppName = "Telegram")
        val encoded = SettingsCodec.encode(chosen)
        assertEquals(mapOf(pkg to "org.telegram.messenger", name to "Telegram"), encoded)
        val text = SettingsCodec.toText(encoded + (SettingsCodec.KEY_VERSION to "7"))
        val back = SettingsCodec.decode(SettingsCodec.fromText(text))
        assertEquals(chosen, back.settings)
        assertEquals(emptyList<String>(), back.problems)
    }

    @Test
    fun signalWrittenOutIsTheDefault() {
        val decoded = decode(pkg to Config.SIGNAL_PACKAGE, name to "Signal")
        assertTrue(decoded.settings.homeAppIsDefault)
        assertEquals("", decoded.settings.homeAppName)
        assertEquals(emptyList<String>(), decoded.problems)
        assertEquals(emptyMap<String, String>(), SettingsCodec.encode(decoded.settings))
    }

    @Test
    fun anInvalidPackageIsAProblemAndFallsBackToTheDefault() {
        for (bad in listOf("whatsapp", "com..whatsapp", "com.1whatsapp", "com.whats app", "dev.eldershell.app")) {
            val decoded = decode(pkg to bad, name to "WhatsApp")
            assertTrue(bad, decoded.settings.homeAppIsDefault)
            // The name belongs to the package: without it, it goes too.
            assertEquals(bad, "", decoded.settings.homeAppName)
            assertEquals(bad, listOf(pkg), decoded.problems)
        }
    }

    @Test
    fun aNameIsOneShortLine() {
        val decoded = decode(pkg to "com.whatsapp", name to "Whats\tApp\u0007  Business")
        assertEquals("Whats App Business", decoded.settings.homeAppName)
        assertEquals(listOf(name), decoded.problems)

        val long = "x".repeat(DeviceSettings.HOME_APP_NAME_MAX + 20)
        val cut = decode(pkg to "com.whatsapp", name to long)
        assertEquals(DeviceSettings.HOME_APP_NAME_MAX, cut.settings.homeAppName.length)
        assertEquals(listOf(name), cut.problems)

        // Never cut inside a surrogate pair.
        val emoji = "a".repeat(DeviceSettings.HOME_APP_NAME_MAX - 1) + "😀"
        assertEquals("a".repeat(DeviceSettings.HOME_APP_NAME_MAX - 1), SettingsCodec.cleanName(emoji))

        // Set in the app, not read from a file: sanitising gives the same line, so the text form keeps it one line.
        val set = SettingsCodec.sanitize(defaults.copy(homeAppPackage = "com.whatsapp", homeAppName = "A\nB\r\nC"))
        assertEquals("A B C", set.homeAppName)
        assertTrue(SettingsCodec.toText(SettingsCodec.encode(set)).lines().size == 2)
    }

    @Test
    fun aNameWithoutAPackageIsDropped() {
        assertEquals("", SettingsCodec.sanitize(defaults.copy(homeAppName = "Stray")).homeAppName)
        assertEquals("", decode(name to "Stray").settings.homeAppName)
    }

    @Test
    fun anEmptyNameIsAllowed() {
        val decoded = decode(pkg to "com.whatsapp")
        assertEquals("com.whatsapp", decoded.settings.homeApp)
        assertEquals("", decoded.settings.homeAppName)
        assertEquals(emptyList<String>(), decoded.problems)
    }

    @Test
    fun choosingAnotherAppAsksNothing() {
        val chosen = defaults.copy(homeAppPackage = "com.whatsapp", homeAppName = "WhatsApp")
        assertEquals(emptyList<SettingsCodec.Change>(), SettingsCodec.lowersProtection(defaults, chosen))
        assertEquals(emptyList<SettingsCodec.Change>(), SettingsCodec.lowersProtection(chosen, defaults))
    }

    @Test
    fun anImportOfAnOlderFileResetsTheHomeAppToTheDefault() {
        val file = "# ElderShell settings, app 0.2.4 (6), schema 6\nmin_ring_volume_percent=40\nschema_version=6\n"
        val parsed = SettingsTransfer.parse(file.toByteArray()) as SettingsTransfer.Parsed.Ok
        assertTrue(parsed.settings.homeAppIsDefault)
        val bad = "# ElderShell settings, app x, schema 7\nhome_app_package=not-a-package\nschema_version=7\n"
        val parsedBad = SettingsTransfer.parse(bad.toByteArray()) as SettingsTransfer.Parsed.Ok
        assertTrue(parsedBad.settings.homeAppIsDefault)
        assertEquals(listOf(pkg), parsedBad.adjusted.map { it.key })
    }

    @Test
    fun theMarkerWatchesTheHomeApp() {
        assertEquals(Config.SIGNAL_PACKAGE, markerPackageOf(null, defaults))
        assertEquals(Config.SIGNAL_PACKAGE, markerPackageOf(null, null))
        val chosen = defaults.copy(homeAppPackage = "com.whatsapp", homeAppName = "WhatsApp")
        assertEquals("com.whatsapp", markerPackageOf(null, chosen))
        // The debug override wins.
        assertEquals("com.android.shell", markerPackageOf("com.android.shell", chosen))
    }
}
