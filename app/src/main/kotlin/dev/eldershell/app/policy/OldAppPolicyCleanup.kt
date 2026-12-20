package dev.eldershell.app.policy

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Every package an earlier version of this app hid (`setApplicationHidden`) or whose POST_NOTIFICATIONS it denied
 * (`setPermissionGrantState`). The app does neither any more: unwanted apps are switched off by hand during setup.
 * This list exists only so [cleanUpOldAppPolicies] can undo what such a version left on a phone that ran it.
 */
private val FORMER_APP_POLICY_PACKAGES = listOf(
    "com.facebook.katana",
    "com.facebook.appmanager",
    "com.facebook.services",
    "com.facebook.system",
    "com.zhiliaoapp.musically",
    "com.netflix.mediaclient",
    "com.spotify.music",
    "com.alibaba.aliexpresshd",
    "com.amazon.mShop.android.shopping",
    "com.amazon.mp3",
    "com.amazon.appmanager",
    "com.booking",
    "ctrip.english",
    "com.linkedin.android",
    "com.microsoft.bing",
    "com.opera.browser",
    "com.opera.preinstall",
    "cn.wps.xiaomi.abroad.lite",
    "com.mi.global.shop",
    "com.mi.global.bbs",
    "com.xiaomi.smarthome",
    "com.miui.android.fashiongallery",
    "com.xiaomi.mipicks",
    "com.miui.msa.global",
    "com.miui.analytics",
    "com.mi.globalminusscreen",
    "com.mi.globalbrowser",
    "com.xiaomi.discover",
    "com.xiaomi.glgm",
    "com.miui.videoplayer",
    "com.miui.player",
    "com.miui.cleaner",
    "com.google.android.apps.youtube.music",
    "com.google.android.videos",
    "com.google.android.apps.subscriptions.red",
    "com.google.android.apps.magazines",
    "com.google.android.apps.chromecast.app",
    "com.google.android.apps.tachyon",
    "com.google.android.apps.walletnfcrel",
    "com.mi.healthglobal",
    // Formerly denied notifications only.
    "com.google.android.youtube",
    "com.google.android.apps.photos",
    "com.google.android.apps.nbu.files",
    "com.xiaomi.midrop",
)

/** What the clean-up needs from the device. Implementations may throw. */
interface OldAppPolicyOps {
    /** The packages the old record file names; empty when there is no such file. */
    fun recordedPackages(): Set<String>

    /** Shows [pkg] again if it is hidden; true if it is visible afterwards or not installed. */
    fun unhide(pkg: String): Boolean

    /** Sets a DENIED POST_NOTIFICATIONS grant of [pkg] back to DEFAULT; true if it is not DENIED afterwards. */
    fun resetDeniedNotifications(pkg: String): Boolean

    /** Deletes the old record file (also an empty one) and the old mark; true if both are gone. */
    fun deleteOldRecords(): Boolean
}

/**
 * One-way clean-up of what an earlier version left: every package of [former] and of the old record file is shown
 * again, then its denied notification grant is reset (a hidden app refuses grant changes). Each package on its own:
 * a failure is logged and the others go on. The old records are deleted only when every package is clean, so a
 * failed one is tried again with the recorded names. Returns true when nothing is left. Never throws.
 */
fun cleanUpOldAppPolicies(ops: OldAppPolicyOps, former: Collection<String> = FORMER_APP_POLICY_PACKAGES): Boolean {
    val recorded = try {
        ops.recordedPackages()
    } catch (t: Throwable) {
        logWarning("old app policies: record unreadable: ${t.javaClass.simpleName}")
        null
    }
    val left = (former + recorded.orEmpty()).distinct().filterNot { pkg ->
        try {
            ops.unhide(pkg) && ops.resetDeniedNotifications(pkg)
        } catch (t: Throwable) {
            logWarning("old app policies: $pkg not cleaned up: ${t.javaClass.simpleName}")
            false
        }
    }
    if (left.isNotEmpty()) logWarning("old app policies: left $left")
    if (recorded == null || left.isNotEmpty()) return false
    return try {
        ops.deleteOldRecords()
    } catch (t: Throwable) {
        logWarning("old app policies: records not deleted: ${t.javaClass.simpleName}")
        false
    }
}

/**
 * Whether the preferences file [name] exists in [sharedPrefsDir]: also as only the backup (`<name>.xml.bak`) that a
 * write cut short by power loss leaves behind, which opening the preferences restores.
 */
fun recordFileExists(sharedPrefsDir: File, name: String): Boolean =
    File(sharedPrefsDir, "$name.xml").exists() || File(sharedPrefsDir, "$name.xml.bak").exists()

/** [OldAppPolicyOps] on the real Device Owner API and the app's device-protected storage. */
class DpmOldAppPolicyOps(
    private val context: Context,
    private val dpm: DevicePolicyManager,
    private val admin: ComponentName,
) : OldAppPolicyOps {
    private val storage: Context = context.createDeviceProtectedStorageContext()

    override fun recordedPackages(): Set<String> {
        // Checked first, so a phone that never had the file does not get an empty one opened for nothing.
        if (!recordFileExists(File(storage.dataDir, "shared_prefs"), RECORD_FILE)) return emptySet()
        val store = DeviceProtectedStore(context, RECORD_FILE)
        check(store.isAvailable()) { "record file unavailable" }
        return RECORD_KEYS.flatMap { key ->
            store.getString(key).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }.toSet()
    }

    override fun unhide(pkg: String): Boolean {
        if (!isPackagePresent(context.packageManager, pkg) || !dpm.isApplicationHidden(admin, pkg)) return true
        dpm.setApplicationHidden(admin, pkg, false)
        val shown = !dpm.isApplicationHidden(admin, pkg)
        if (shown) Log.i(TAG, "old app policies: $pkg shown again")
        return shown
    }

    override fun resetDeniedNotifications(pkg: String): Boolean {
        if (!isPackagePresent(context.packageManager, pkg) || !isDenied(pkg)) return true
        dpm.setPermissionGrantState(
            admin,
            pkg,
            Restrictions.POST_NOTIFICATIONS,
            DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT,
        )
        val reset = !isDenied(pkg)
        if (reset) Log.i(TAG, "old app policies: notifications of $pkg back to default")
        return reset
    }

    private fun isDenied(pkg: String) = dpm.getPermissionGrantState(admin, pkg, Restrictions.POST_NOTIFICATIONS) ==
        DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED

    override fun deleteOldRecords(): Boolean =
        storage.deleteSharedPreferences(RECORD_FILE) && DeviceProtectedStore(context).remove(OLD_MARK)

    companion object {
        private const val TAG = "ElderShellPolicy"

        /** The device-protected file in which an earlier version recorded the packages it changed. */
        const val RECORD_FILE = "app_ledger"
        private val RECORD_KEYS = listOf("hidden_packages", "notifications_denied_packages")

        /** A mark an earlier version kept in the policy store. */
        const val OLD_MARK = "app_policies_clean"
    }
}

/**
 * Runs [cleanUpOldAppPolicies] on this device as Device Owner: in the background at every process start and wherever
 * the uninstall sweep is requested (home screen start, boot, Device Owner gained), until a run in this process
 * succeeded; then nothing more in this process. "Remove Device Owner" runs it once more ([runForRelease]). All runs
 * go through one background thread, one after the other.
 */
object OldAppPolicyCleanup {
    private const val TAG = "ElderShellPolicy"

    /** How long the release waits for its run before it goes on without it. */
    const val RELEASE_WAIT_MILLIS = 5_000L

    private val done = AtomicBoolean(false)

    @Volatile private var appContext: Context? = null

    private val executor: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "eldershell-old-apps").apply { isDaemon = true } }
    }

    // A request that arrives while a run is going (e.g. Device Owner gained during a run without it) queues one more.
    private val runs by lazy {
        Coalescer<Unit>("old app policies", executor, { _, _ -> }) {
            if (!done.get() && run(checkNotNull(appContext))) done.set(true)
        }
    }

    /** Queues a run and does not wait for it; nothing once a run in this process succeeded. Never throws. */
    fun request(context: Context) {
        if (done.get()) return
        try {
            appContext = context.applicationContext ?: context
            runs.submit(Unit)
        } catch (t: Throwable) {
            logWarning("old app policies: not queued: ${t.javaClass.simpleName}")
        }
    }

    /**
     * For the release: one more run, also after a run in this process succeeded, on the same thread (after a run
     * already going), waited for at most [timeoutMillis]. True only if it finished in time with nothing left. A run
     * that is still going carries on; once Device Owner is gone each of its steps fails and is logged. Never throws.
     */
    fun runForRelease(context: Context, timeoutMillis: Long = RELEASE_WAIT_MILLIS): Boolean = try {
        val task = FutureTask { run(context) }
        executor.execute(task)
        task.get(timeoutMillis, TimeUnit.MILLISECONDS)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    } catch (t: Throwable) {
        logWarning("old app policies: release run not done: ${t.javaClass.simpleName}")
        false
    }

    /**
     * One run on the calling thread (Binder calls: off the main thread). True when nothing is left; false also when
     * this app is not Device Owner (nothing can be changed then; a later request as Device Owner tries again). Never
     * throws.
     */
    fun run(context: Context): Boolean = try {
        val dpm = checkNotNull(context.getSystemService(DevicePolicyManager::class.java)) { "no DevicePolicyManager" }
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            false
        } else {
            val admin = ComponentName(context, AdminReceiver::class.java)
            cleanUpOldAppPolicies(DpmOldAppPolicyOps(context, dpm, admin)).also {
                Log.i(TAG, "old app policies: clean-up complete=$it")
            }
        }
    } catch (t: Throwable) {
        logWarning("old app policies: clean-up failed: ${t.javaClass.simpleName}")
        false
    }
}
