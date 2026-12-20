package dev.eldershell.app.policy

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.eldershell.app.Config
import dev.eldershell.app.diag.EventKind
import dev.eldershell.app.diag.Events
import dev.eldershell.app.settings.settingsForCaller
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The device values (docs/administration.md, "Device values") on a background thread of their own: [PolicyApplier]'s
 * enforce (the guard tick and `HomeActivity.onCreate` on the main thread included) only [request]s a pass, never waits
 * for one and never holds the policy lock during its Binder calls (see [DeviceValueRunner]).
 */
object DeviceValueWork {
    private const val TAG = "ElderShellPolicy"

    /** Process-wide, so a device value that fails is retried and reported on the same schedule by every caller. */
    val keeper: DeviceValueKeeper = DeviceValueKeeper(
        nowMillis = SystemClock::elapsedRealtime,
        retryMillis = Config.DEVICE_VALUE_RETRY_MINUTES * 60_000L,
        maxRestores = Config.DEVICE_VALUE_MAX_RESTORES,
    ) { value, detail ->
        Log.w(TAG, "device value ${value.id}: $detail")
        Events.record(EventKind.ENFORCE_FAILED, "device value ${value.id}: $detail (reported once per process)")
    }

    @Volatile private var appContext: Context? = null

    private val executor: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "eldershell-device-values").apply { isDaemon = true } }
    }

    private val runner by lazy {
        DeviceValueRunner(
            executor,
            keeper,
            object : DeviceValueConditions {
                private fun context() = checkNotNull(appContext)
                override fun isDeviceOwner() = PolicyApplier(context()).isDeviceOwner()
                override fun settings() = settingsForCaller(context())
                override fun paused() = PolicyApplier(context()).deviceValuesPaused()
                override fun access(): DeviceValueAccess = SystemDeviceValueAccess(context())
            },
        )
    }

    /** Queues a pass and returns at once. Never throws. */
    fun request(context: Context) {
        try {
            appContext = context.applicationContext ?: context
            runner.request()
        } catch (t: Throwable) {
            logWarning("device values: not queued: ${t.javaClass.simpleName}")
        }
    }
}
