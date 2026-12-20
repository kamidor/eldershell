package dev.eldershell.app.report.telegram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Also runs in the release unit tests: the release policy is the build's own. */
class TelegramEndpointTest {
    private val creds = TelegramCredentials.of("123456789:AAEexampleSECRETtokenValue_0123", "-1001234567890")!!

    @Test
    fun releasePolicyAllowsOnlyHttpsToTheBotApi() {
        val release = TelegramEndpoint.RELEASE
        assertEquals(release, TelegramEndpoint.forBase(TelegramEndpoint.API_BASE))
        assertTrue(release.allows("https://api.telegram.org/bot1:x/sendMessage"))
        assertTrue(release.allows("https://API.Telegram.org:443/bot1:x/sendMessage"))
        for (bad in listOf(
            "http://api.telegram.org/bot1/sendMessage",
            "https://api.telegram.org:8443/bot1/sendMessage",
            "https://user@api.telegram.org/bot1/sendMessage",
            "https://x.api.telegram.org/bot1/sendMessage",
            "https://api.telegram.org.evil.example/bot1/sendMessage",
            "https://telegram.org/bot1/sendMessage",
            "https://127.0.0.1/bot1/sendMessage",
            "http://127.0.0.1:8765/bot1/sendMessage",
            "http://localhost:8765/bot1/sendMessage",
            "ftp://api.telegram.org/bot1",
            "not a url",
        )) {
            assertFalse(bad, release.allows(bad))
        }
    }

    @Test
    fun loopbackOnlyForAnotherBase() {
        val debug = TelegramEndpoint.forBase("http://127.0.0.1:8765")
        assertTrue(debug.allows("http://127.0.0.1:8765/bot1/sendMessage"))
        assertFalse(debug.allows("http://10.0.0.1:8765/bot1/sendMessage"))
        assertFalse(TelegramEndpoint.RELEASE.loopback)
    }

    @Test
    fun urlsCarryTheTokenInThePathOnly() {
        val e = TelegramEndpoint(TelegramEndpoint.API_BASE)
        assertEquals("https://api.telegram.org/bot${creds.token}/sendMessage", e.sendMessageUrl(creds))
        assertEquals("https://api.telegram.org/bot${creds.token}/sendDocument", e.sendDocumentUrl(creds))
    }

    @Test
    fun baseMustBeABareAllowedOrigin() {
        for (bad in listOf(
            "https://evil.example",
            "http://api.telegram.org",
            "https://api.telegram.org/",
            "https://api.telegram.org/x",
            "https://api.telegram.org?x=1",
            "https://api.telegram.org#x",
            "http://10.0.0.1:80",
        )) {
            assertThrows(bad, IllegalArgumentException::class.java) { TelegramEndpoint(bad) }
        }
        TelegramEndpoint("http://127.0.0.1:8765")
        TelegramEndpoint("http://localhost:1")
    }
}
