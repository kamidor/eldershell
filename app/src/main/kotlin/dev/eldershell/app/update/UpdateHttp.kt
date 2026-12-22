package dev.eldershell.app.update

import dev.eldershell.app.net.DefaultRoute
import dev.eldershell.app.net.HttpSupport
import dev.eldershell.app.net.HttpSupport.readBounded
import dev.eldershell.app.net.NetworkRoute
import dev.eldershell.app.net.TransportPolicy
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** `owner/name` of the build-time repository; anything else is not a repository (updates off). */
object Repository {
    private val PATTERN = Regex("^[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}$")

    /** `owner/name`; not `.`, `..` or a clone URL's `name.git` (the API knows no such repository). */
    fun isValid(value: String): Boolean = PATTERN.matches(value) &&
        value.substringAfter('/').let { it != "." && it != ".." && !it.endsWith(".git", ignoreCase = true) }
}

/**
 * The GitHub REST endpoints of one repository. The asset is always fetched through the API URL built from its id,
 * never through a URL from the JSON, so the release list cannot choose a host.
 */
class UpdateEndpoint(val base: String, val repository: String) {
    init {
        require(Repository.isValid(repository)) { "repository" }
        require(TransportPolicy.forBase(base).allows(base)) { "base" }
    }

    val releasesUrl get() = "$base/repos/$repository/releases?per_page=$PER_PAGE"

    fun assetUrl(id: Long) = "$base/repos/$repository/releases/assets/$id"

    private companion object {
        const val PER_PAGE = 10
    }
}

/**
 * The updater's only network code: plain `HttpURLConnection` (HTTPS in release builds), no cookies, no credentials,
 * a fixed User-Agent, timeouts, bounded bodies, redirects followed by hand and only to URLs [policy] allows. Results
 * carry reason ids only (HTTP status, exception class), never response text. Blocking: background thread only.
 *
 * Every connection is opened on the caller's [NetworkRoute], whose rule is asked before every connection (every
 * redirect hop) and between the blocks of every body; a request it stops fails with [RequestFailure.NetworkStopped] and the
 * route's reason id, which the updater counts as waiting, not as a failure.
 */
class UpdateHttp(
    private val endpoint: UpdateEndpoint,
    private val policy: TransportPolicy = TransportPolicy.forBase(endpoint.base),
    private val connectTimeoutMillis: Int = 15_000,
    private val readTimeoutMillis: Int = 30_000,
    /** Whole-body limits: a server trickling bytes (each read within the read timeout) is cut off. */
    private val listDeadlineMillis: Long = 2 * 60_000L,
    private val smallDeadlineMillis: Long = 60_000L,
) {
    sealed interface ListResult {
        /** [dateMillis]: the server's `Date` header, null if missing or unreadable. */
        data class Ok(val body: String, val etag: String?, val dateMillis: Long?) : ListResult
        data class NotModified(val dateMillis: Long?) : ListResult

        /** 429, or 403 with no requests left; [retryAfterMillis] from `Retry-After` or `X-RateLimit-Reset`. */
        data class RateLimited(val retryAfterMillis: Long?) : ListResult
        data class Failed(val failure: RequestFailure) : ListResult
    }

    sealed interface DownloadResult {
        data class Ok(val sha256: String) : DownloadResult
        data class Failed(val failure: RequestFailure) : DownloadResult
    }

    /** A small asset (the checksum file): its text, or the reason id why not (the same ids as a download). */
    sealed interface SmallResult {
        data class Ok(val text: String) : SmallResult
        data class Failed(val failure: RequestFailure) : SmallResult
    }

    fun fetchReleases(etag: String?, route: NetworkRoute = DefaultRoute): ListResult {
        val url = endpoint.releasesUrl
        if (!policy.allows(url)) return ListResult.Failed(RequestFailure.RefusedUrl)
        var conn: HttpURLConnection? = null
        return try {
            conn = open(url, ACCEPT_JSON, route)
            if (etag != null && ETAG.matches(etag)) conn.setRequestProperty("If-None-Match", etag)
            val code = conn.responseCode
            val date = conn.date.takeIf { it > 0 }
            when {
                code == HttpURLConnection.HTTP_OK -> {
                    val deadline = System.nanoTime() + listDeadlineMillis * 1_000_000
                    val bytes = readBounded(
                        conn.inputStream,
                        MAX_LIST_BYTES,
                        deadline,
                        beforeRead = { stopIfHeld(route) },
                        atEnd = { stopIfHeldNow(route) },
                    )
                        ?: return ListResult.Failed(stoppedOr(RequestFailure.TooLarge, route))
                    ListResult.Ok(
                        String(bytes, Charsets.UTF_8),
                        conn.getHeaderField("ETag")?.takeIf { ETAG.matches(it) },
                        date,
                    )
                }
                code == HttpURLConnection.HTTP_NOT_MODIFIED -> ListResult.NotModified(date)
                code == HTTP_TOO_MANY || (code == HttpURLConnection.HTTP_FORBIDDEN && rateLimitExhausted(conn)) ->
                    ListResult.RateLimited(retryAfter(conn, date))
                else -> ListResult.Failed(stoppedOr(RequestFailure.Http(code), route))
            }
        } catch (t: Throwable) {
            ListResult.Failed(failure(t, route))
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Downloads asset [assetId] of exactly [size] bytes into [target] (replaced), hashing it on the way; [cancelled]
     * is polled between blocks. On any failure the partial file is deleted. A length header other than [size]
     * (`size_mismatch`) and more bytes than [size] (`too_large`) are the asset's fault; a stream that ends early
     * (`truncated`) may be the network's.
     */
    fun download(
        assetId: Long,
        size: Long,
        target: File,
        route: NetworkRoute = DefaultRoute,
        cancelled: () -> Boolean = { false },
    ): DownloadResult {
        if (size !in 1..ReleaseJson.MAX_APK_BYTES) return DownloadResult.Failed(RequestFailure.Size)
        var conn: HttpURLConnection? = null
        var ok = false
        try {
            conn = openFollowing(endpoint.assetUrl(assetId), route)
                ?: return DownloadResult.Failed(stoppedOr(RequestFailure.RefusedRedirect, route))
            val code = conn.responseCode
            if (code !=
                HttpURLConnection.HTTP_OK
            ) {
                return DownloadResult.Failed(stoppedOr(RequestFailure.Http(code), route))
            }
            val announced = conn.contentLengthLong
            if (announced >= 0 &&
                announced != size
            ) {
                return DownloadResult.Failed(stoppedOr(RequestFailure.SizeMismatch, route))
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            FileOutputStream(target).use { out ->
                conn.inputStream.use { input ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        // The route first: a stop that comes with the run's own time limit is still the network's.
                        route.problem()?.let { return DownloadResult.Failed(RequestFailure.NetworkStopped(it)) }
                        if (cancelled()) return DownloadResult.Failed(RequestFailure.Cancelled)
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > size) return DownloadResult.Failed(stoppedOr(RequestFailure.TooLarge, route))
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                    }
                }
                out.flush()
                out.fd.sync()
            }
            // A stream that ended early: also how a connection the route disconnected may end.
            if (total != size) return DownloadResult.Failed(stoppedOr(RequestFailure.Truncated, route))
            ok = true
            return DownloadResult.Ok(digest.digest().joinToString("") { "%02x".format(it) })
        } catch (t: Throwable) {
            return DownloadResult.Failed(failure(t, route))
        } finally {
            conn?.disconnect()
            if (!ok) target.delete()
        }
    }

    /** A small asset (the checksum file) as text, at most [maxBytes]. */
    fun fetchSmall(
        assetId: Long,
        maxBytes: Long = ReleaseJson.MAX_CHECKSUM_BYTES,
        route: NetworkRoute = DefaultRoute,
    ): SmallResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = openFollowing(endpoint.assetUrl(assetId), route)
                ?: return SmallResult.Failed(stoppedOr(RequestFailure.RefusedRedirect, route))
            val code = conn.responseCode
            if (code !=
                HttpURLConnection.HTTP_OK
            ) {
                return SmallResult.Failed(stoppedOr(RequestFailure.Http(code), route))
            }
            val deadline = System.nanoTime() + smallDeadlineMillis * 1_000_000
            val bytes = readBounded(
                conn.inputStream,
                maxBytes,
                deadline,
                beforeRead = { stopIfHeld(route) },
                atEnd = { stopIfHeldNow(route) },
            )
                ?: return SmallResult.Failed(stoppedOr(RequestFailure.TooLarge, route))
            SmallResult.Ok(String(bytes, Charsets.US_ASCII))
        } catch (t: Throwable) {
            SmallResult.Failed(failure(t, route))
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Follows up to [MAX_REDIRECTS] redirects, each checked against [policy] and each opened on [route] (its rule
     * asked again before every hop); null if one is refused.
     */
    private fun openFollowing(start: String, route: NetworkRoute): HttpURLConnection? {
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            if (!policy.allows(url)) return null
            val conn = open(url, ACCEPT_BINARY, route)
            val code = conn.responseCode
            if (code !in REDIRECTS) return conn
            val location = conn.getHeaderField("Location")
            conn.disconnect()
            url = location?.let { resolve(url, it) } ?: return null
        }
        return null
    }

    private fun resolve(current: String, location: String): String? = try {
        URL(URL(current), location).toString()
    } catch (e: Exception) {
        null
    }

    /** The route's rule first: a held route opens nothing. */
    private fun open(url: String, accept: String, route: NetworkRoute): HttpURLConnection {
        stopIfHeld(route)
        return (route.open(URL(url)) as HttpURLConnection).apply {
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = connectTimeoutMillis
            readTimeout = readTimeoutMillis
            requestMethod = "GET"
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", accept)
            setRequestProperty("X-GitHub-Api-Version", API_VERSION)
        }
    }

    private class NetworkStopped(val reason: String) : IOException(reason)

    private fun stopIfHeld(route: NetworkRoute) {
        route.problem()?.let { throw NetworkStopped(it) }
    }

    /** Like [stopIfHeld], with a fresh look at the network ([NetworkRoute.problemNow]). */
    private fun stopIfHeldNow(route: NetworkRoute) {
        route.problemNow()?.let { throw NetworkStopped(it) }
    }

    /** The failure of a request that threw: the route's, if its rule stopped it (or holds it back now). */
    private fun failure(t: Throwable, route: NetworkRoute): RequestFailure {
        if (t is NetworkStopped) return RequestFailure.NetworkStopped(t.reason)
        return stoppedOr(RequestFailure.Threw(t), route)
    }

    /**
     * [failure] of a request that did not succeed, unless the route was stopped (or its network is held back now,
     * looked at afresh): then the route's reason. A disconnect by the route may end a request in any of these ways
     * (an exception, an early end of the body, no answer, no redirect target), not only by an exception.
     */
    private fun stoppedOr(failure: RequestFailure, route: NetworkRoute): RequestFailure {
        val held = try {
            route.problemNow()
        } catch (e: Throwable) {
            null
        }
        return if (held != null) RequestFailure.NetworkStopped(held) else failure
    }

    private fun rateLimitExhausted(conn: HttpURLConnection) =
        conn.getHeaderField("X-RateLimit-Remaining")?.trim() == "0" || conn.getHeaderField("Retry-After") != null

    private fun retryAfter(conn: HttpURLConnection, date: Long?): Long? {
        conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull()?.let { return it * 1000 }
        val reset = conn.getHeaderField("X-RateLimit-Reset")?.trim()?.toLongOrNull() ?: return null
        val now = date ?: return null
        return reset * 1000 - now
    }

    companion object {
        const val USER_AGENT = "ElderShell-Updater"

        /** Prefix of the reason id of a request the route's rule stopped; the route's reason follows. */
        const val NETWORK_STOPPED = HttpSupport.NETWORK_STOPPED
        private const val API_VERSION = "2022-11-28"
        private const val ACCEPT_JSON = "application/vnd.github+json"
        private const val ACCEPT_BINARY = "application/octet-stream"
        const val MAX_LIST_BYTES = 1L shl 20
        private const val MAX_REDIRECTS = 3
        private const val BUFFER_BYTES = 64 * 1024
        private const val HTTP_TOO_MANY = 429
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        // A quoted (optionally weak) entity tag of plain characters, short enough to store.
        private val ETAG = Regex("^(W/)?\"[\\x21\\x23-\\x7E]{1,200}\"$")
    }
}

/** When to check next. Pure; times in wall-clock milliseconds, [random] in [0, 1). */
object UpdateBackoff {
    const val MINUTE = 60_000L
    const val HOUR = 60 * MINUTE
    const val CHECK_INTERVAL = 6 * HOUR
    const val JITTER = HOUR
    const val ERROR_BASE = 30 * MINUTE
    const val RATE_LIMIT_BASE = HOUR
    const val MAX = 24 * HOUR

    /** After a successful check (200 or 304). */
    fun afterSuccess(now: Long, random: Double): Long =
        now + CHECK_INTERVAL + (random.coerceIn(0.0, 1.0) * JITTER).toLong()

    /** After the [level]-th failure in a row (0 for the first). */
    fun afterError(now: Long, level: Int, random: Double): Long =
        now + (ERROR_BASE shl level.coerceIn(0, 6)).coerceAtMost(MAX) +
            (random.coerceIn(0.0, 1.0) * 5 * MINUTE).toLong()

    /** After a rate limit: the server's wait if given, else doubling from an hour; always within 1 h to 24 h. */
    fun afterRateLimit(now: Long, retryAfterMillis: Long?, level: Int): Long =
        now + (retryAfterMillis ?: (RATE_LIMIT_BASE shl level.coerceIn(0, 5))).coerceIn(RATE_LIMIT_BASE, MAX)

    /** A stored due time further ahead than this (the clock moved back) counts as due now. */
    fun isDue(now: Long, nextCheckAt: Long?): Boolean =
        nextCheckAt == null || now >= nextCheckAt || nextCheckAt - now > MAX + HOUR
}
