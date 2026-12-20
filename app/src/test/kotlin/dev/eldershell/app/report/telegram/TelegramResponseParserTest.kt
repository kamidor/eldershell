package dev.eldershell.app.report.telegram

import dev.eldershell.app.report.SendResult
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class TelegramResponseParserTest {
    private fun parse(code: Int, body: String?, header: String? = null) =
        TelegramResponseParser.parse(code, body, header)

    @Test
    fun okNeedsOkTrue() {
        assertEquals(SendResult.Ok, parse(200, """{"ok":true,"result":{}}"""))
        assertEquals(SendResult.RetryLater("bad_response"), parse(200, """{"ok":false}"""))
        assertEquals(SendResult.RetryLater("bad_response"), parse(200, "<html>"))
        assertEquals(SendResult.RetryLater("bad_response"), parse(200, null))
        assertEquals(SendResult.RetryLater("bad_response"), parse(200, """{"ok":"true"}"""))
    }

    @Test
    fun permanentErrors() {
        assertEquals(SendResult.SetupNeeded("http_401"), parse(401, """{"ok":false,"description":"Unauthorized"}"""))
        assertEquals(SendResult.SetupNeeded("http_404"), parse(404, """{"ok":false,"description":"Not Found"}"""))
        assertEquals(SendResult.SetupNeeded("http_403"), parse(403, """{"ok":false,"description":"Forbidden"}"""))
        assertEquals(
            SendResult.SetupNeeded("chat_migrated"),
            parse(400, """{"ok":false,"description":"x","parameters":{"migrate_to_chat_id":-100123}}"""),
        )
        val wrongChat =
            listOf("Bad Request: chat not found", "Bad Request: PEER_ID_INVALID", "Bad Request: chat_id is empty")
        for (d in wrongChat) {
            assertEquals(d, SendResult.SetupNeeded("chat_not_found"), parse(400, """{"ok":false,"description":"$d"}"""))
        }
    }

    /** A missing right may concern only documents or only messages: it drops this request, never the target. */
    @Test
    fun aRightsErrorDropsOnlyThisRequest() {
        for (d in listOf(
            "Bad Request: not enough rights to send text messages to the chat",
            "Bad Request: not enough rights to send documents to the chat",
            "Bad Request: have no rights to send a message",
        )) {
            assertEquals(d, SendResult.Rejected("http_400"), parse(400, """{"ok":false,"description":"$d"}"""))
        }
    }

    /** A 413 without a valid `Retry-After` refuses this upload for good: the same file would be refused again. */
    @Test
    fun tooLargeIsRejected() {
        assertEquals(SendResult.Rejected("http_413"), parse(413, null))
        assertEquals(SendResult.Rejected("http_413"), parse(413, """{"ok":false}"""))
    }

    /** A 413 with a valid `Retry-After` is temporary: tried again after that wait. */
    @Test
    fun aTemporary413KeepsItsWait() {
        assertEquals(SendResult.RetryLater("http_413", 60), parse(413, null, "60"))
        assertEquals(SendResult.RetryLater("http_413", 60), parse(413, """{"ok":false}""", " 60 "))
        assertEquals(SendResult.Rejected("http_413"), parse(413, null, "soon"))
        assertEquals(SendResult.Rejected("http_413"), parse(413, null, "-5"))
        assertEquals(SendResult.Rejected("http_413"), parse(413, null, null))
    }

    /** Only a Bot API answer (a JSON object with "ok": false) can stop the target; anything else is transient. */
    @Test
    fun withoutABotApiAnswerNothingIsPermanent() {
        for (code in listOf(400, 401, 403, 404)) {
            for (body in listOf(
                null, "", "garbage", "<html>Forbidden</html>", """{"ok":false""", """{"ok":true}""",
                """{"description":"Not Found"}""", """[false]""", """{"ok":"false"}""",
            )) {
                assertEquals("$code $body", SendResult.RetryLater("http_$code"), parse(code, body))
            }
        }
    }

    /** A 400 about this request's content drops the request, not the target. */
    @Test
    fun aPayloadRejectionIsNotPermanent() {
        for (d in listOf("Bad Request: message is too long", "Bad Request: message text is empty", "x")) {
            assertEquals(d, SendResult.Rejected("http_400"), parse(400, """{"ok":false,"description":"$d"}"""))
        }
        assertEquals(SendResult.Rejected("http_400"), parse(400, """{"ok":false}"""))
        assertEquals(SendResult.Rejected("http_400"), parse(400, """{"ok":false,"description":7}"""))
    }

    /** A Turkish phone lowercases "I" to a dotless "ı"; null is no migration target. */
    @Test
    fun localeAndJsonNull() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(
                SendResult.SetupNeeded("chat_not_found"),
                parse(400, """{"ok":false,"description":"Bad Request: PEER_ID_INVALID"}"""),
            )
        } finally {
            Locale.setDefault(saved)
        }
        for (v in listOf("null", "\"-100\"", "true", "{}", "1.5")) {
            assertEquals(
                v,
                SendResult.Rejected("http_400"),
                parse(400, """{"ok":false,"description":"x","parameters":{"migrate_to_chat_id":$v}}"""),
            )
        }
    }

    /** Hostile answers: deep nesting, duplicate keys, huge strings, wrong types: never permanent by accident. */
    @Test
    fun adversarialJson() {
        val deep = "[".repeat(10_000) + "]".repeat(10_000)
        assertEquals(SendResult.RetryLater("http_401"), parse(401, deep))
        assertEquals(SendResult.RetryLater("http_401"), parse(401, """{"ok":false,"ok":false}"""))
        val huge = "{\"ok\":false,\"d\":\"" + "a".repeat(100_000) + "\"}"
        assertEquals(SendResult.RetryLater("http_403"), parse(403, huge))
        assertEquals(SendResult.RetryLater("bad_response"), parse(200, """{"ok":1}"""))
        assertEquals(SendResult.RetryLater("http_429", null), parse(429, """{"parameters":{"retry_after":"5"}}"""))
    }

    @Test
    fun transientErrors() {
        assertEquals(
            SendResult.RetryLater("http_429", 30),
            parse(429, """{"ok":false,"parameters":{"retry_after":30}}""", "99"),
        )
        assertEquals(SendResult.RetryLater("http_429", 99), parse(429, "x", " 99 "))
        assertEquals(SendResult.RetryLater("http_429", 5), parse(429, """{"parameters":{"retry_after":0}}"""))
        assertEquals(SendResult.RetryLater("http_429", 86_400), parse(429, null, "999999999"))
        assertEquals(SendResult.RetryLater("http_429", null), parse(429, null))
        for (code in listOf(500, 502, 503, 504, 301, 302, 307, 409)) {
            assertEquals(SendResult.RetryLater("http_$code"), parse(code, """{"ok":false}"""))
        }
    }
}
