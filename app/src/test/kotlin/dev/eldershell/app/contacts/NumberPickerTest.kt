package dev.eldershell.app.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NumberPickerTest {
    private fun n(number: String, default: Boolean = false, mobile: Boolean = false) =
        PhoneNumber(number, default, mobile)

    @Test
    fun defaultWinsOverMobile() {
        assertEquals("2", pickNumber(listOf(n("1", mobile = true), n("2", default = true), n("3"))))
    }

    @Test
    fun firstMobileWhenNoDefault() {
        assertEquals("2", pickNumber(listOf(n("1"), n("2", mobile = true), n("3", mobile = true))))
    }

    @Test
    fun firstWhenNothingSpecial() {
        assertEquals("1", pickNumber(listOf(n("1"), n("2"))))
    }

    @Test
    fun blankNumbersAreIgnored() {
        assertEquals("2", pickNumber(listOf(n("  ", default = true), n("2"))))
    }

    @Test
    fun entriesWithoutDigitsAreSkipped() {
        assertEquals("2", pickNumber(listOf(n(" .+ ", default = true), n("abc", mobile = true), n("2"))))
    }

    @Test
    fun emptyGivesNull() {
        assertNull(pickNumber(emptyList()))
    }
}
