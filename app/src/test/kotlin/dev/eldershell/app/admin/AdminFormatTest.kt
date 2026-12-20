package dev.eldershell.app.admin

import org.junit.Assert.assertEquals
import org.junit.Test

class AdminFormatTest {
    @Test
    fun remainingMinutesRoundUp() {
        assertEquals(0, ceilMinutes(0))
        assertEquals(0, ceilMinutes(-5))
        assertEquals(1, ceilMinutes(1))
        assertEquals(1, ceilMinutes(60_000))
        assertEquals(2, ceilMinutes(60_001))
        assertEquals(30, ceilMinutes(30 * 60_000L))
    }

    @Test
    fun agoRoundsDown() {
        assertEquals(0, agoMinutes(59_999))
        assertEquals(1, agoMinutes(60_000))
        assertEquals(0, agoMinutes(-1))
    }
}
