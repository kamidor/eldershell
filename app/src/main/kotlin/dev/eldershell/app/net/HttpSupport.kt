package dev.eldershell.app.net

import java.io.InputStream
import java.util.concurrent.TimeoutException

/** Plain-JDK helpers shared by the app's HTTP clients (the updater, the report targets). Pure. */
object HttpSupport {
    /** Prefix of the reason id of a request the route's rule stopped; the route's reason follows. */
    const val NETWORK_STOPPED = "network:"
    private const val BUFFER_BYTES = 64 * 1024

    /**
     * The whole stream if it has at most [max] bytes, else null. Throws [TimeoutException] if it has not ended by
     * [deadlineNanos] (`System.nanoTime`, compared wrap-safe; checked between reads, each of which the read timeout
     * bounds); none without one. [beforeRead], called before every read, and [atEnd], called once at the end of
     * the body, may throw to break off (the route's rule; at the end the fresh look, as a body cut short by a
     * network change may end like a whole one).
     */
    fun readBounded(
        input: InputStream,
        max: Long,
        deadlineNanos: Long? = null,
        beforeRead: () -> Unit = {},
        atEnd: () -> Unit = beforeRead,
    ): ByteArray? = input.use {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_BYTES)
        var total = 0L
        while (true) {
            if (deadlineNanos != null && System.nanoTime() - deadlineNanos > 0) throw TimeoutException("body")
            beforeRead()
            val n = it.read(buffer)
            if (n < 0) {
                // The end of the body: also how a connection the route disconnected may end.
                atEnd()
                break
            }
            total += n
            if (total > max) return null
            out.write(buffer, 0, n)
        }
        out.toByteArray()
    }
}
