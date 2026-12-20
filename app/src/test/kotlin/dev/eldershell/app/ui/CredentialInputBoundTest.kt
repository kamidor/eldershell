package dev.eldershell.app.ui

import dev.eldershell.app.report.telegram.TelegramCredentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Input longer than the longest valid value never reaches the dialog's state. */
class CredentialInputBoundTest {
    @Test
    fun theBoundIsTheValidatorsLongestValue() {
        val token = "1".repeat(16) + ":" + "a".repeat(100)
        assertEquals(token, boundedCredentialInput(token, TelegramCredentials.TOKEN_MAX_LENGTH))
        assertNull(boundedCredentialInput(token + "a", TelegramCredentials.TOKEN_MAX_LENGTH))
        val chat = "-" + "1".repeat(20)
        assertEquals(chat, boundedCredentialInput(chat, TelegramCredentials.CHAT_ID_MAX_LENGTH))
        assertNull(boundedCredentialInput(chat + "1", TelegramCredentials.CHAT_ID_MAX_LENGTH))
        assertNull(boundedCredentialInput("x".repeat(1_000_000), TelegramCredentials.CHAT_ID_MAX_LENGTH))
        assertEquals("", boundedCredentialInput("", TelegramCredentials.CHAT_ID_MAX_LENGTH))
    }

    /**
     * The bound applies to the trimmed text, as the validators see it, so the longest valid
     * values with surrounding whitespace or a trailing newline are taken and validate; the raw text has its own limit.
     */
    @Test
    fun theBoundAppliesToTheTrimmedText() {
        val token = "1".repeat(16) + ":" + "a".repeat(100)
        // The longest chat id the validator accepts: the sign and 20 digits, leading zeroes included.
        val chat = "-" + "0".repeat(19) + "1"
        assertNotNull(TelegramCredentials.validateChatId(chat))
        assertNull(TelegramCredentials.validateChatId(chat + "1"))
        for ((value, max) in listOf(
            token to TelegramCredentials.TOKEN_MAX_LENGTH,
            chat to TelegramCredentials.CHAT_ID_MAX_LENGTH,
        )) {
            val padding = " ".repeat(CREDENTIAL_INPUT_SLACK)
            for (padded in listOf("$value\n", " $value ", "\t$value\r\n", padding + value)) {
                assertEquals(padded, boundedCredentialInput(padded, max))
            }
            assertNull(boundedCredentialInput(" $value" + "1 ", max))
            assertNull(boundedCredentialInput(" ".repeat(CREDENTIAL_INPUT_SLACK + 1) + value, max))
        }
        val typedToken = boundedCredentialInput("$token\n", TelegramCredentials.TOKEN_MAX_LENGTH)
        assertEquals(token, typedToken?.let(TelegramCredentials::validateToken))
        val typedChat = boundedCredentialInput(" $chat\n", TelegramCredentials.CHAT_ID_MAX_LENGTH)
        assertEquals(chat, typedChat?.let(TelegramCredentials::validateChatId))
        assertEquals("1", TelegramCredentials.of(" $token\n", "\t1 ")?.chatId)
    }
}
