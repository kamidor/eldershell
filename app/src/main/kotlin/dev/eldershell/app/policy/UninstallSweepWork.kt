package dev.eldershell.app.policy

import android.content.Context
import android.util.Log
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The uninstall-block sweep ([PolicyApplier.sweepUninstallBlocks]: a Binder call for every installed package) on a
 * background thread of its own, never on the main thread or inside a receiver's time limit. Requests that meet a
 * queued run join it.
 */
object UninstallSweepWork {
    private const val TAG = "ElderShellPolicy"

    @Volatile private var appContext: Context? = null

    private val executor: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "eldershell-sweep").apply { isDaemon = true } }
    }

    private val runs by lazy {
        Coalescer<String>("uninstall sweep", executor, { a, b -> "$a+$b" }) { reason ->
            val failed = PolicyApplier(checkNotNull(appContext)).sweepUninstallBlocks()
            if (failed.isNotEmpty()) Log.w(TAG, "uninstall sweep ($reason) failed=$failed")
        }
    }

    /** Queues a sweep. Never throws. */
    fun request(context: Context, reason: String) {
        try {
            appContext = context.applicationContext ?: context
            runs.submit(reason)
        } catch (t: Throwable) {
            logWarning("uninstall sweep ($reason) not queued: ${t.javaClass.simpleName}")
        }
    }
}
