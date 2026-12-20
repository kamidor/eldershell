package dev.eldershell.app.contacts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimAccountTypeTest {
    @Test
    fun simAccountTypesAreRecognised() {
        listOf(
            "com.android.contacts.usim", "com.android.contacts.sim", "vnd.sec.contact.sim", "vnd.sec.contact.sim2",
            "com.android.sim", "SIM", "USIM Account", "SIM Account", "CSIM Account", "RUIM Account", "sim-1",
            "com.oppo.contacts.sim",
        ).forEach { assertTrue(it, isSimAccountType(it)) }
    }

    @Test
    fun otherAccountTypesAreKept() {
        listOf(
            null, "", "com.android.contacts.default", "com.google", "com.xiaomi", "org.thoughtcrime.securesms",
            "vnd.sec.contact.phone", "com.example.simple", "com.simplemobiletools.contacts", "Simon Account",
        ).forEach { assertFalse(it.toString(), isSimAccountType(it)) }
    }
}
