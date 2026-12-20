package dev.eldershell.app.report.telegram

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager
import android.util.Log
import dev.eldershell.app.DebugHooks
import dev.eldershell.app.net.SystemNetwork
import dev.eldershell.app.policy.KeyValueStore
import dev.eldershell.app.policy.RestoringStore
import dev.eldershell.app.policy.SafeStore
import dev.eldershell.app.settings.DeviceSettingsStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * A [KeyValueStore] on a credential-protected SharedPreferences file of its own: readable only after the first
 * unlock, never in device-protected storage (the app's default context is credential-protected; a device-protected
 * one is refused). Not open before the unlock or when the file cannot be opened: then reads are "missing" and writes
 * fail; [getStringOrThrow] and [getLongOrThrow] throw instead. Apart from those two never throws. Logs class names
 * only. Only for [TelegramWiring.credentials].
 *
 * [userUnlocked]: Android's answer whether the user is unlocked, null if it could not be asked; [open] opens the file
 * (throws if it cannot). Both are seams for the JVM test; the app uses the [Context] constructor.
 */
internal class CredentialProtectedStore(
    private val userUnlocked: () -> Boolean?,
    private val open: () -> SharedPreferences,
) : KeyValueStore {
    constructor(context: Context, name: String) : this(
        userUnlocked = { context.getSystemService(UserManager::class.java)?.isUserUnlocked },
        open = {
            check(!context.isDeviceProtectedStorage) { "device-protected" }
            context.getSharedPreferences(name, Context.MODE_PRIVATE)
        },
    )

    @Volatile private var opened: SharedPreferences? = null

    /**
     * True only if Android said the user is still locked (before the first unlock after a boot) and the file is not
     * open. A question that failed or got no answer is not "locked": the reads then throw, which is "unreadable".
     */
    fun isLocked(): Boolean = opened == null && try {
        userUnlocked() == false
    } catch (t: Throwable) {
        false
    }

    private val prefs: SharedPreferences?
        get() = opened ?: try {
            if (userUnlocked() != true) null else open().also { opened = it }
        } catch (t: Throwable) {
            TelegramWiring.warn("credential prefs unavailable (${t.javaClass.simpleName})")
            null
        }

    override fun getLong(key: String): Long? = orNull { getLongOrThrow(key) }
    override fun getString(key: String): String? = orNull { getStringOrThrow(key) }

    override fun getLongOrThrow(key: String): Long? {
        val p = prefs ?: throw IllegalStateException("locked")
        return if (p.contains(key)) p.getLong(key, 0) else null
    }

    override fun getStringOrThrow(key: String): String? {
        val p = prefs ?: throw IllegalStateException("locked")
        return p.getString(key, null)
    }

    override fun putLong(key: String, value: Long) = write { it.putLong(key, value) }
    override fun putString(key: String, value: String) = write { it.putString(key, value) }
    override fun remove(vararg keys: String) = write { editor -> keys.forEach { editor.remove(it) } }
    override fun putAll(values: Map<String, Any>) = write { editor ->
        for ((key, value) in values) {
            when (value) {
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
                else -> throw IllegalArgumentException("unsupported type")
            }
        }
    }

    override fun putAllAndRemove(values: Map<String, Any>, removals: Set<String>) = write { editor ->
        for ((key, value) in values) {
            when (value) {
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
                else -> throw IllegalArgumentException("unsupported type")
            }
        }
        removals.forEach { editor.remove(it) }
    }

    private inline fun <T> orNull(read: () -> T?): T? = try {
        read()
    } catch (t: Throwable) {
        TelegramWiring.warn("credential read failed (${t.javaClass.simpleName})")
        null
    }

    private inline fun write(change: (SharedPreferences.Editor) -> Unit): Boolean = try {
        val p = prefs
        p != null && p.edit().also(change).commit()
    } catch (t: Throwable) {
        TelegramWiring.warn("credential write failed (${t.javaClass.simpleName})")
        false
    }
}

/**
 * The Android wiring of the Telegram target. Not registered in `ReportTargets` (no screen lists it); the automatic
 * report (`ReportWork`) sends through it while its switch is on. Never throws.
 */
object TelegramWiring {
    private const val TAG = "ElderShellReport"

    @Volatile private var credentialsStore: TelegramCredentialsStore? = null

    /**
     * The credential store of this process, the same instance for every caller (its lock makes load, save and clear
     * atomic): [CredentialProtectedStore] through `SafeStore` and `RestoringStore`. Blocking reads and writes happen
     * only in its methods: background threads only.
     */
    fun credentials(context: Context): TelegramCredentialsStore = credentialsStore ?: synchronized(this) {
        credentialsStore ?: run {
            val app = context.applicationContext ?: context
            val raw = CredentialProtectedStore(app, TelegramCredentialsStore.FILE)
            val store =
                RestoringStore(SafeStore(raw), TelegramCredentialsStore.KEYS, TelegramCredentialsStore.LONG_KEYS)
            TelegramCredentialsStore(store) { raw.isLocked() }.also { credentialsStore = it }
        }
    }

    /**
     * The Bot API endpoint. A debug build may point it at a local test server (debug hook `telegram_base_url`,
     * loopback only); a release build has no such seam and always uses [TelegramEndpoint.API_BASE].
     */
    fun endpoint(context: Context): TelegramEndpoint {
        val hook = if (DebugHooks.TELEGRAM_TEST_SEAM) DebugHooks.telegramBaseUrl(context) else null
        return try {
            TelegramEndpoint(hook ?: TelegramEndpoint.API_BASE)
        } catch (e: IllegalArgumentException) {
            TelegramEndpoint(TelegramEndpoint.API_BASE)
        }
    }

    /** [io]: where the blocking requests run (the automatic report passes its own bounded workers). */
    fun target(context: Context, io: CoroutineDispatcher = Dispatchers.IO): TelegramTarget {
        val app = context.applicationContext ?: context
        return TelegramTarget(
            credentials = credentials(app),
            io = io,
            http = { TelegramHttp(endpoint(app), log = ::warn) },
            // Settings that cannot be read count as "Only over Wi-Fi" on, as for the updater.
            route = { meteredAllowed -> SystemNetwork.route(app, settings(app), meteredAllowed) },
            log = ::warn,
        )
    }

    private fun settings(app: Context): Boolean? = try {
        DeviceSettingsStore.get(app).currentOrNull()?.onlyUnmeteredNetwork
    } catch (t: Throwable) {
        null
    }

    /** Fixed text and reason ids only; never a throwable (its message may carry the token's URL). */
    internal fun warn(message: String) {
        try {
            Log.w(TAG, "$message")
        } catch (t: Throwable) {
            // No log: JVM tests, where android.util.Log throws.
        }
    }
}
