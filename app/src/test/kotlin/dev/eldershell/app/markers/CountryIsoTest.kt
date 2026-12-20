package dev.eldershell.app.markers

import org.junit.Assert.assertEquals
import org.junit.Test

class CountryIsoTest {
    @Test
    fun simComesFirst() {
        assertEquals("DE", resolveCountryIso("de", "at"))
    }

    @Test
    fun networkWhenTheSimIsNotReady() {
        assertEquals("AT", resolveCountryIso(null, "at"))
        assertEquals("AT", resolveCountryIso("", "at"))
        assertEquals("AT", resolveCountryIso("  ", "AT"))
    }

    @Test
    fun germanyWhenNeitherIsKnown() {
        assertEquals("DE", resolveCountryIso(null, null))
        assertEquals("DE", resolveCountryIso("", ""))
    }

    @Test
    fun onlyTwoLetterCodesCount() {
        assertEquals("FR", resolveCountryIso("deu", "fr"))
        assertEquals("DE", resolveCountryIso("1", "12"))
    }
}
