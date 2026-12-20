package dev.eldershell.app.policy

import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Background work of the broadcast receivers (boot, update, maintenance alarm, Device Owner changes): one thread for
 * all of them, so back-to-back broadcasts queue instead of racing for the policy lock on threads of their own.
 */
object ReceiverWork {
    val serial: Executor by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "eldershell-receiver").apply { isDaemon = true } }
    }

    /**
     * Runs [work] on [executor] and calls [finish] (the receiver's `PendingResult.finish`) exactly once afterwards,
     * also when [work] throws and when the work cannot even be submitted. Never throws.
     */
    fun run(what: String, finish: () -> Unit, executor: Executor = serial, work: () -> Unit) {
        try {
            executor.execute {
                try {
                    work()
                } catch (t: Throwable) {
                    logWarning("$what failed", t)
                } finally {
                    finishSafely(what, finish)
                }
            }
        } catch (t: Throwable) {
            logWarning("$what not started", t)
            finishSafely(what, finish)
        }
    }
}

internal fun finishSafely(what: String, finish: () -> Unit) {
    try {
        finish()
    } catch (t: Throwable) {
        logWarning("$what: finishing failed", t)
    }
}

/**
 * Runs [work] on [executor] for every request, but requests that arrive while one is still queued (not yet started)
 * join it: [merge] combines them and the work runs once. A request that arrives while the work runs queues a new run,
 * so the newest state is always seen. Each request's `finish` is called exactly once, after the run that served it,
 * also when [work] throws or cannot be submitted. Never throws.
 */
class Coalescer<T : Any>(
    private val what: String,
    private val executor: Executor,
    private val merge: (T, T) -> T,
    private val work: (T) -> Unit,
) {
    private var pending: T? = null
    private val finishes = mutableListOf<() -> Unit>()

    fun submit(request: T, finish: () -> Unit = {}) {
        val start = synchronized(this) {
            finishes += finish
            val first = pending == null
            pending = pending?.let { merge(it, request) } ?: request
            first
        }
        if (!start) return
        try {
            executor.execute { drain(run = true) }
        } catch (t: Throwable) {
            logWarning("$what not started", t)
            drain(run = false)
        }
    }

    private fun drain(run: Boolean) {
        val (request, done) = synchronized(this) {
            val r = pending
            pending = null
            val f = finishes.toList()
            finishes.clear()
            r to f
        }
        try {
            if (run && request != null) work(request)
        } catch (t: Throwable) {
            logWarning("$what failed", t)
        } finally {
            for (f in done) finishSafely(what, f)
        }
    }
}
