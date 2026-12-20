package dev.eldershell.app.call

import org.junit.Assert.assertEquals
import org.junit.Test

class CallPlanTest {
    private val emergency = setOf("112", "110", "911")

    @Test
    fun normalNumberIsDirect() {
        assertEquals(CallPlan.Direct("0301234567"), planCall("0301234567", emergency))
    }

    @Test
    fun separatorsAreStripped() {
        assertEquals(CallPlan.Direct("0301234567"), planCall("(030) 123-45/67", emergency))
    }

    @Test
    fun leadingPlusIsKept() {
        assertEquals(CallPlan.Direct("+4930123456"), planCall("+49 30 123456", emergency))
    }

    @Test
    fun emptyAndBlankAreInvalid() {
        assertEquals(CallPlan.Invalid, planCall("", emergency))
        assertEquals(CallPlan.Invalid, planCall(" - () ", emergency))
    }

    @Test
    fun emergencyNumbersOpenDialer() {
        assertEquals(CallPlan.OpenDialer("112"), planCall("112", emergency))
        assertEquals(CallPlan.OpenDialer("110"), planCall(" 1 1 0 ", emergency))
        assertEquals(CallPlan.OpenDialer("911"), planCall("911", emergency))
    }

    @Test
    fun emergencyNumberAsPrefixIsNotEmergency() {
        assertEquals(CallPlan.Direct("1125"), planCall("1125", emergency))
    }

    @Test
    fun onlyVisualFormattingIsStripped() {
        assertEquals("+4930123456", normalizeNumber("+49.30.123456"))
        assertEquals("0301234", normalizeNumber("\u200E030\u202C 1234"))
        assertEquals("0301234", normalizeNumber("030\u00A0\u2013 12/34"))
        assertEquals("030123456,2", normalizeNumber("030 123456,2"))
        assertEquals("*31#030123456", normalizeNumber("*31# 030 123456"))
        assertEquals("tel0301234x", normalizeNumber("tel 030-1234x"))
        assertEquals("49+30", normalizeNumber("49+30"))
    }

    @Test
    fun pausesAndCodesGoToTheDialerUnchanged() {
        assertEquals(CallPlan.OpenDialer("030123456,2"), planCall("030 123456,2", emergency))
        assertEquals(CallPlan.OpenDialer("030123456;102"), planCall("030 123456;102", emergency))
        assertEquals(CallPlan.OpenDialer("*31#030123456"), planCall("*31#030123456", emergency))
        assertEquals(CallPlan.OpenDialer("#31#030123456"), planCall("#31# 030 123456", emergency))
        assertEquals(CallPlan.OpenDialer("*100#"), planCall("*100#", emergency))
    }

    @Test
    fun lettersAndInnerPlusGoToTheDialerUnchanged() {
        assertEquals(CallPlan.OpenDialer("0301234x"), planCall("030-1234x", emergency))
        assertEquals(CallPlan.OpenDialer("49+30"), planCall("49+30", emergency))
        assertEquals(CallPlan.OpenDialer("++4930"), planCall("++49 30", emergency))
    }

    @Test
    fun directNumberIsWhatTheConfirmationShowsAndDials() {
        // Re-planning the planned number gives the same plan: what is shown is what is dialled.
        for (raw in listOf("(030) 123-45/67", "+49 30 123456", "\u200E030\u202C 1234")) {
            val plan = planCall(raw, emergency) as CallPlan.Direct
            assertEquals(plan, planCall(plan.number, emergency))
        }
    }

    @Test
    fun noDigitsIsInvalid() {
        assertEquals(CallPlan.Invalid, planCall("+", emergency))
        assertEquals(CallPlan.Invalid, planCall("abc", emergency))
        assertEquals(CallPlan.Invalid, planCall("\u200E.\u202C", emergency))
    }

    @Test
    fun emergencyWithCountryOrTrunkPrefix() {
        assertEquals(CallPlan.OpenDialer("+49112"), planCall("+49 112", emergency))
        assertEquals(CallPlan.OpenDialer("0049112"), planCall("0049112", emergency))
        assertEquals(CallPlan.OpenDialer("0112"), planCall("0112", emergency))
        assertEquals(CallPlan.OpenDialer("0110"), planCall("0110", emergency))
        assertEquals(CallPlan.OpenDialer("+490112"), planCall("+49 0112", emergency))
    }

    @Test
    fun lookalikesAreNotEmergency() {
        assertEquals(CallPlan.Direct("00112"), planCall("00112", emergency))
        assertEquals(CallPlan.Direct("+4911234"), planCall("+4911234", emergency))
        assertEquals(CallPlan.Direct("01123"), planCall("01123", emergency))
    }
}
