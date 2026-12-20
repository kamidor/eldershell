package dev.eldershell.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle

/**
 * Debug builds only: lets adb make the next activity starts crash, to test the crash-loop escape
 * (`DebugPolicyReceiver` actions `crash_on_start` / `no_crash`), and make the guard's `startForeground` fail
 * (`guard_fail_foreground` / `guard_fail_foreground_off`) to see what the system does then, and point the Signal
 * marker at another package (`marker_package` / `marker_package_reset`), since Signal is not on the emulator.
 * Device-protected, so the crash-loop escape at process start sees it too. Setters return false instead of throwing
 * when the storage cannot be written.
 */
object DebugHooks {
    private const val PREFS = "debug_hooks"

    /** Boolean key of older debug builds; removed when the crash hook is set. */
    private const val CRASH_ON_START_OLD = "crash_on_start"
    private const val CRASH_STARTS_LEFT = "crash_starts_left"
    private const val FAIL_FOREGROUND = "fail_foreground"
    private const val MARKER_PACKAGE = "marker_package"
    private const val UPDATE_BASE_URL = "update_base_url"
    private const val TELEGRAM_BASE_URL = "telegram_base_url"

    /** The updater may be pointed at a local test server ([updateBaseUrl]); false in release builds. */
    const val UPDATE_TEST_SEAM = true

    /** The Telegram report target may be pointed at a local test server ([telegramBaseUrl]); false in release builds. */
    const val TELEGRAM_TEST_SEAM = true

    private fun prefs(context: Context) =
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The next [count] activity starts crash (0: none). Limited, so the loop ends by itself: while the system keeps
     * restarting a crashing HOME, a broadcast to the app (such as `no_crash`) may never be delivered.
     */
    fun setCrashOnStart(context: Context, count: Int): Boolean = write(context) {
        it.remove(CRASH_ON_START_OLD).putInt(CRASH_STARTS_LEFT, count.coerceAtLeast(0))
    }

    fun setFailForegroundStart(context: Context, fail: Boolean): Boolean = write(context) {
        it.putBoolean(FAIL_FOREGROUND, fail)
    }

    private fun write(context: Context, change: (android.content.SharedPreferences.Editor) -> Unit): Boolean = try {
        prefs(context).edit().also(change).commit()
    } catch (e: Exception) {
        android.util.Log.w("ElderShellPolicy", "debug hooks: write failed", e)
        false
    }

    /**
     * Base URL of a local update test server (`http://127.0.0.1:<port>`, reached through `adb reverse`) instead of
     * the GitHub API; null resets. Only loopback URLs are accepted, anything else is refused (false).
     */
    fun setUpdateBaseUrl(context: Context, url: String?): Boolean {
        if (url != null && !LOOPBACK_BASE.matches(url)) return false
        return write(context) { if (url == null) it.remove(UPDATE_BASE_URL) else it.putString(UPDATE_BASE_URL, url) }
    }

    fun updateBaseUrl(context: Context): String? = try {
        prefs(context).getString(UPDATE_BASE_URL, null)?.takeIf { LOOPBACK_BASE.matches(it) }
    } catch (e: Exception) {
        null
    }

    /**
     * Base URL of a local Telegram Bot API test server (`http://127.0.0.1:<port>`, through `adb reverse`) instead of
     * `api.telegram.org`; null resets. Only loopback URLs are accepted, anything else is refused (false).
     */
    fun setTelegramBaseUrl(context: Context, url: String?): Boolean {
        if (url != null && !LOOPBACK_BASE.matches(url)) return false
        return write(context) {
            if (url == null) it.remove(TELEGRAM_BASE_URL) else it.putString(TELEGRAM_BASE_URL, url)
        }
    }

    fun telegramBaseUrl(context: Context): String? = try {
        prefs(context).getString(TELEGRAM_BASE_URL, null)?.takeIf { LOOPBACK_BASE.matches(it) }
    } catch (e: Exception) {
        null
    }

    private val LOOPBACK_BASE = Regex("^http://(127\\.0\\.0\\.1|localhost):[0-9]{1,5}\$")

    fun failForegroundStart(context: Context): Boolean = try {
        prefs(context).getBoolean(FAIL_FOREGROUND, false)
    } catch (e: Exception) {
        false
    }

    /** null resets to the configured Signal package. */
    fun setMarkerPackage(context: Context, pkg: String?): Boolean = write(context) {
        if (pkg == null) it.remove(MARKER_PACKAGE) else it.putString(MARKER_PACKAGE, pkg)
    }

    fun markerPackage(context: Context): String? = try {
        prefs(context).getString(MARKER_PACKAGE, null)
    } catch (e: Exception) {
        null
    }

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                val prefs = prefs(activity)
                val left = try {
                    prefs.getInt(CRASH_STARTS_LEFT, 0)
                } catch (e: ClassCastException) {
                    0
                }
                if (left > 0) {
                    prefs.edit().putInt(CRASH_STARTS_LEFT, left - 1).commit()
                    throw IllegalStateException("debug: crash on start requested")
                }
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
