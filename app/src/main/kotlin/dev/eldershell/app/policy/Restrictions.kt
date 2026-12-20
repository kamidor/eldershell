package dev.eldershell.app.policy

/**
 * What the Device Owner enforces. Plain values so the list can be unit-tested; the restriction keys are the
 * string values of the `UserManager.DISALLOW_*` constants (checked by an instrumented test).
 */
object Restrictions {
    const val AIRPLANE_MODE = "no_airplane_mode"
    const val CONFIG_MOBILE_NETWORKS = "no_config_mobile_networks"
    const val CONFIG_WIFI = "no_config_wifi"

    /** Switching Wi-Fi on or off (API 33+). On HyperOS `no_config_wifi` alone leaves the switch usable. */
    const val CHANGE_WIFI_STATE = "no_change_wifi_state"
    const val FACTORY_RESET = "no_factory_reset"
    const val SAFE_BOOT = "no_safe_boot"
    const val ADD_USER = "no_add_user"
    const val CONFIG_LOCALE = "no_config_locale"

    val USER_RESTRICTIONS = listOf(
        AIRPLANE_MODE,
        CONFIG_MOBILE_NETWORKS,
        CONFIG_WIFI,
        CHANGE_WIFI_STATE,
        FACTORY_RESET,
        SAFE_BOOT,
        ADD_USER,
        CONFIG_LOCALE,
    )

    /**
     * Restrictions an earlier version of this app set and the current one no longer manages: still ours, so enforce,
     * the crash-loop escape and the release clear them as strictly as [USER_RESTRICTIONS]. A key that leaves that
     * list moves here.
     */
    val FORMER_USER_RESTRICTIONS: List<String> = emptyList()

    /** Every restriction this app is answerable for: the release keeps Device Owner while one of them is active. */
    val OWN_RESTRICTIONS: List<String> = USER_RESTRICTIONS + FORMER_USER_RESTRICTIONS

    /**
     * Restrictions on this admin ([active], read from the device: `getUserRestrictions(admin)`) that are not ours
     * ([OWN_RESTRICTIONS]), e.g. one a vendor ROM or a later OS version attaches to the Device Owner. Clearing them is
     * best effort ([clearForeignRestrictions]): one that refuses or stays must never fail enforce, keep the crash-loop
     * escape incomplete or keep the Device Owner (removing the Device Owner drops its restrictions anyway).
     */
    fun foreignRestrictions(active: Set<String>): Set<String> = active - OWN_RESTRICTIONS.toSet()

    const val READ_CONTACTS = "android.permission.READ_CONTACTS"
    const val CALL_PHONE = "android.permission.CALL_PHONE"
    const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"

    /**
     * For the home screen after a call: Telecom's call state (`TelecomManager.isInCall`, which answers false without
     * it). Always granted: the feature acts only with it, and a call state that cannot be read means doing nothing.
     */
    const val READ_PHONE_STATE = "android.permission.READ_PHONE_STATE"

    /** For the missed-call markers. A hard-restricted permission: an adb install allowlists it. */
    const val READ_CALL_LOG = "android.permission.READ_CALL_LOG"

    /**
     * POST_NOTIFICATIONS exists from API 33 (Android 13) on. READ_PHONE_STATE always. READ_CALL_LOG only while the missed-call markers are on
     * ([missedCalls], from the settings).
     */
    fun selfGrantedPermissions(sdkInt: Int, missedCalls: Boolean): List<String> = buildList {
        add(READ_CONTACTS)
        add(CALL_PHONE)
        if (sdkInt >= 33) add(POST_NOTIFICATIONS)
        add(READ_PHONE_STATE)
        if (missedCalls) add(READ_CALL_LOG)
    }

    /** The own package always comes first. */
    fun uninstallBlockedPackages(ownPackage: String, configured: List<String>): List<String> =
        (listOf(ownPackage) + configured).distinct()

    /**
     * Force stop and clear data are blocked for these. The own package always comes first: stock Android greys these
     * out for a Device Owner by itself, but a manufacturer's Settings or cleaner app need not.
     */
    fun userControlDisabledPackages(ownPackage: String, configured: List<String>): List<String> =
        (listOf(ownPackage) + configured).distinct()
}

/** Stable ids of the status items and release steps. */
object PolicyIds {
    const val HOME = "home"
    const val CRASH_ESCAPE = "crash_escape"
    const val LOCAL_STATE = "local_state"
    const val DEVICE_OWNER = "device_owner"

    /** The sweep for blocked uninstalls could not be read. */
    const val UNINSTALL_SWEEP = "uninstall_sweep"

    /** Prefix of [userControlDisabled]; alone it names the user-control list as a whole. */
    const val USER_CONTROL_DISABLED = "user_control_disabled"

    fun restriction(key: String) = "restriction:$key"
    fun uninstallBlocked(pkg: String) = "uninstall_blocked:$pkg"
    fun userControlDisabled(pkg: String) = "$USER_CONTROL_DISABLED:$pkg"
    fun permission(permission: String) = "permission:$permission"
}

/** Tries to clear each of [keys] (see [Restrictions.foreignRestrictions]); returns those whose clear threw. Never throws. */
fun clearForeignRestrictions(keys: Collection<String>, clear: (String) -> Unit): Set<String> {
    val refused = linkedSetOf<String>()
    for (key in keys) {
        try {
            clear(key)
        } catch (t: Throwable) {
            refused += key
        }
    }
    return refused
}

/**
 * Enforce's handling of restrictions that are not ours ([Restrictions.foreignRestrictions]), best effort: each is
 * tried once per process (one the platform refuses or puts back is not written again on every guard tick), and one
 * whose clear threw or that is still there on a later enforce is reported once per process through [warn]. Never a
 * failure of enforce; never throws. Hold one instance per process.
 */
class ForeignRestrictionCleaner(private val warn: (Set<String>) -> Unit) {
    private val tried = mutableSetOf<String>()
    private var warned = false

    /** [active] is this admin's restrictions as read just now; null (unreadable) does nothing. */
    @Synchronized
    fun step(active: Set<String>?, clear: (String) -> Unit) {
        if (active == null) return
        val foreign = Restrictions.foreignRestrictions(active)
        val fresh = foreign - tried
        tried += fresh
        val stuck = (foreign - fresh) + clearForeignRestrictions(fresh, clear)
        if (stuck.isEmpty() || warned) return
        warned = true
        try {
            warn(stuck)
        } catch (t: Throwable) {
            logWarning("foreign restrictions: warning failed", t)
        }
    }
}
