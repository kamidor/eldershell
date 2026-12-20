package dev.eldershell.app.net

import java.net.URI

/**
 * Which URLs the updater may contact. [RELEASE] is the only policy of a release build: https, port 443, host
 * `api.github.com` or a host under `.githubusercontent.com` (the asset CDN the API redirects to), no user info.
 * [loopback] (debug builds only, for the local test server) also allows plain http to 127.0.0.1 and localhost.
 */
data class TransportPolicy(val hosts: Set<String>, val hostSuffixes: Set<String>, val loopback: Boolean = false) {
    fun allows(url: String): Boolean = try {
        allows(URI(url))
    } catch (e: Exception) {
        false
    }

    private fun allows(uri: URI): Boolean {
        val host = uri.host?.lowercase() ?: return false
        if (uri.rawUserInfo != null || !HOST.matches(host)) return false
        if (loopback && host in LOOPBACK && (uri.scheme == "http" || uri.scheme == "https")) return true
        if (uri.scheme != "https" || (uri.port != -1 && uri.port != HTTPS_PORT)) return false
        return host in hosts || hostSuffixes.any { host.endsWith(it) && host.length > it.length }
    }

    companion object {
        private val HOST = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$")
        private val LOOPBACK = setOf("127.0.0.1", "localhost")
        private const val HTTPS_PORT = 443
        const val API_BASE = "https://api.github.com"

        val RELEASE = TransportPolicy(hosts = setOf("api.github.com"), hostSuffixes = setOf(".githubusercontent.com"))

        /** The release policy, plus loopback when a debug build points the updater at a local test server. */
        fun forBase(base: String): TransportPolicy = if (base == API_BASE) RELEASE else RELEASE.copy(loopback = true)
    }
}
