package dev.eldershell.app.report.telegram

import dev.eldershell.app.net.MiniJson
import dev.eldershell.app.report.SendResult
import java.util.Locale

/**
 * What a Bot API answer means, as fixed reason ids. Telegram's own text (`description`) is looked at in memory only
 * to tell a wrong chat id from other rejections; it is never part of a result, stored or logged. Pure; never throws.
 *
 * Only an answer of the Bot API itself (a JSON object with `"ok": false`) can stop the target: a 400 that names the
 * chat (moved, not found), 401 and 404 (the token is wrong or revoked) and 403 (the bot was blocked or never started)
 * are [SendResult.SetupNeeded]. Any other 400 of the Bot API refused this one request: [SendResult.Rejected]. That
 * includes a missing right (to send documents, or messages, in a group): it may concern only this kind of request, so
 * it never stops the target. A 413 (the upload too large for the server) is [SendResult.Rejected] too, unless a valid
 * `Retry-After` header makes it temporary: then [SendResult.RetryLater] with that wait. The same codes
 * without such a body (an empty, cut short, HTML or other answer: a proxy, a gateway) are transient, as are 429 with
 * its wait, 5xx, redirects (never followed), any other code and a 200 that does not say `ok`: [SendResult.RetryLater].
 */
internal object TelegramResponseParser {
    const val MIN_RETRY_AFTER_SECONDS = 5L
    const val MAX_RETRY_AFTER_SECONDS = 86_400L

    private val LIMITS = MiniJson.Limits(maxChars = 65_536, maxDepth = 16, maxStringChars = 4_096, maxValues = 2_000)

    private val CHAT_NOT_FOUND = listOf("chat not found", "peer_id_invalid", "user not found", "chat_id is empty")

    fun parse(httpCode: Int, body: String?, retryAfterHeader: String?): SendResult {
        val json = json(body)
        val refusedByApi = json != null && json["ok"] == false
        return when (httpCode) {
            HTTP_OK -> if (json?.get("ok") == true) SendResult.Ok else SendResult.RetryLater(BAD_RESPONSE)
            HTTP_BAD_REQUEST -> if (refusedByApi) badRequest(json) else SendResult.RetryLater("http_$httpCode")
            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN, HTTP_NOT_FOUND ->
                if (refusedByApi) SendResult.SetupNeeded("http_$httpCode") else SendResult.RetryLater("http_$httpCode")
            HTTP_TOO_MANY -> SendResult.RetryLater("http_$httpCode", retryAfter(json, retryAfterHeader))
            HTTP_TOO_LARGE -> validHeader(retryAfterHeader)?.let { SendResult.RetryLater("http_$httpCode", it) }
                ?: SendResult.Rejected("http_$httpCode")
            else -> SendResult.RetryLater("http_$httpCode")
        }
    }

    private fun badRequest(json: Map<*, *>?): SendResult {
        val parameters = json?.get("parameters") as? Map<*, *>
        if (parameters?.get("migrate_to_chat_id") is Long) return SendResult.SetupNeeded("chat_migrated")
        val description = (json?.get("description") as? String)?.lowercase(Locale.ROOT)
            ?: return SendResult.Rejected("http_400")
        return if (CHAT_NOT_FOUND.any { it in description }) {
            SendResult.SetupNeeded("chat_not_found")
        } else {
            SendResult.Rejected("http_400")
        }
    }

    /** `parameters.retry_after` of the body, else the `Retry-After` header (seconds); within 5 s to a day. */
    private fun retryAfter(json: Map<*, *>?, header: String?): Long? {
        val fromBody = ((json?.get("parameters") as? Map<*, *>)?.get("retry_after") as? Long)
        val seconds = fromBody ?: header?.trim()?.toLongOrNull() ?: return null
        return seconds.coerceIn(MIN_RETRY_AFTER_SECONDS, MAX_RETRY_AFTER_SECONDS)
    }

    /** The `Retry-After` header alone: a number of seconds from 0 on, within 5 s to a day; else null. */
    private fun validHeader(header: String?): Long? =
        header?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.coerceIn(MIN_RETRY_AFTER_SECONDS, MAX_RETRY_AFTER_SECONDS)

    private fun json(body: String?): Map<*, *>? = try {
        body?.let { MiniJson.parse(it, LIMITS) as? Map<*, *> }
    } catch (e: Exception) {
        null
    }

    const val BAD_RESPONSE = "bad_response"
    private const val HTTP_OK = 200
    private const val HTTP_BAD_REQUEST = 400
    private const val HTTP_UNAUTHORIZED = 401
    private const val HTTP_FORBIDDEN = 403
    private const val HTTP_NOT_FOUND = 404
    private const val HTTP_TOO_LARGE = 413
    private const val HTTP_TOO_MANY = 429
}
