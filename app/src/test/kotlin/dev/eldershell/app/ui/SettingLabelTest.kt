package dev.eldershell.app.ui

import dev.eldershell.app.settings.SettingsCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The import confirmation names every setting in words, never by its raw key. */
class SettingLabelTest {
    // The schema version is no setting: it is never listed.
    private val settings = SettingsCodec.KNOWN_KEYS - SettingsCodec.KEY_VERSION

    @Test
    fun everyKnownSettingHasAName() {
        assertEquals(emptyList<String>(), settings.filter { settingLabelRes(it).isNullOrEmpty() })
        assertNull(settingLabelRes("no_such_setting"))
    }

    @Test
    fun noTwoSettingsShareAName() {
        val keysByName = settings.groupBy(::settingLabelRes)
        assertEquals(emptyList<List<String>>(), keysByName.values.filter { it.size > 1 })
    }
}
