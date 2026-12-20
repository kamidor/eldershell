package dev.eldershell.app.report

import dev.eldershell.app.Config

/**
 * The wait after a failed automatic send ([SendResult.RetryLater]). Pure. [level] is the number of failed sends in a
 * row, this one included (1 for the first): the steps of [Config.REPORT_BACKOFF_MILLIS], the last one repeating,
 * plus a jitter of up to [Config.REPORT_BACKOFF_JITTER] of the step ([random] in 0..1, values outside are clamped).
 * A wait the server asked for ([retryAfterSeconds]) wins if it is longer, cut to
 * [Config.REPORT_RETRY_AFTER_MAX_MILLIS].
 */
object ReportBackoff {
    fun delayMillis(level: Int, random: Double, retryAfterSeconds: Long? = null): Long {
        val steps = Config.REPORT_BACKOFF_MILLIS
        val step = steps[(level - 1).coerceIn(0, steps.size - 1)]
        val r = if (random.isNaN()) 0.0 else random.coerceIn(0.0, 1.0)
        val backoff = step + (step * Config.REPORT_BACKOFF_JITTER * r).toLong()
        val asked = retryAfterSeconds?.takeIf { it > 0 }
            ?.let { minOf(it, Config.REPORT_RETRY_AFTER_MAX_MILLIS / 1000) * 1000 } ?: 0L
        return maxOf(backoff, asked)
    }

    /** True from [level] on: no more urgent runs, only the periodic job tries again. */
    fun urgentStopped(level: Int): Boolean = level >= Config.REPORT_MAX_URGENT_FAILURES
}
