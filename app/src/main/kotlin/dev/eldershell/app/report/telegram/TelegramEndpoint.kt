package dev.eldershell.app.report.telegram

import dev.eldershell.app.net.TransportPolicy
import java.net.URI

/**
 * The Bot API at [base]: `https://api.telegram.org` ([API_BASE]); a debug build may use a local test server instead
 * (debug hook `telegram_base_url`, loopback only; a release build has no such seam, see [TelegramWiring.endpoint]).
 * The token is only ever put into the URL path, after it is checked again, and the URL is never logged or stored.
 */
class TelegramEndpoint(val base: String) {
    val policy: TransportPolicy = forBase(base)

    init {
        require(policy.allows(base) && bareOrigin(base)) { "base" }
    }

    fun sendMessageUrl(credentials: TelegramCredentials): String = url(credentials, "sendMessage")

    fun sendDocumentUrl(credentials: TelegramCredentials): String = url(credentials, "sendDocument")

    private fun url(credentials: TelegramCredentials, method: String): String {
        // Checked again here: whatever built the credentials, nothing but the token's own characters reaches the path.
        require(TelegramCredentials.validateToken(credentials.token) == credentials.token) { "token" }
        return "$base/bot${credentials.token}/$method"
    }

    companion object {
        const val API_BASE = "https://api.telegram.org"

        /** The only policy of a release build: https, port 443, host `api.telegram.org`, no user info. */
        val RELEASE = TransportPolicy(hosts = setOf("api.telegram.org"), hostSuffixes = emptySet())

        /** The release policy, plus loopback when a debug build points the target at a local test server. */
        fun forBase(base: String): TransportPolicy = if (base == API_BASE) RELEASE else RELEASE.copy(loopback = true)

        /** Scheme, host and port only: no path, query or fragment for the token path to be appended to. */
        private fun bareOrigin(base: String): Boolean = try {
            val uri = URI(base)
            uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawFragment == null
        } catch (e: Exception) {
            false
        }
    }
}
