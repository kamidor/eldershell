package dev.eldershell.app.net

/**
 * What the phone's active network is, as far as [NetworkUse] and the admin area need it; nothing that names the
 * network. [UNMETERED]: Android reports `NET_CAPABILITY_NOT_METERED`. [METERED_WIFI]: a Wi-Fi network Android counts
 * as metered (marked as metered in its Wi-Fi settings, or a hotspot Android recognises). [METERED_OTHER]: mobile data
 * or any other metered network. [NONE]: no active network, or it cannot be read.
 */
enum class NetworkState { UNMETERED, METERED_WIFI, METERED_OTHER, NONE }

/**
 * Whether the app's own network traffic (the self-update; later every other feature that sends or fetches data) may
 * start now. The per-device setting "Only over Wi-Fi" (`DeviceSettings.onlyUnmeteredNetwork`) lets it start only on
 * an unmetered network: the app relies on Android's metered flag (`NET_CAPABILITY_NOT_METERED`) and has no hotspot
 * detection of its own. Pure; the caller reads the network ([SystemNetwork.state]) right before each request and
 * pins the request to that network ([SystemNetwork.route]).
 */
object NetworkUse {
    /** Reason id while traffic waits for an unmetered network (admin area, `last_blocked`); never a network name. */
    const val WAITS_FOR_UNMETERED = "no_unmetered_network"

    /** Reason id while the rule applies and there is no network at all (or it cannot be read). */
    const val NO_NETWORK = "no_network"

    /**
     * Null if traffic may start now, else [WAITS_FOR_UNMETERED] or [NO_NETWORK]. Fail-closed: an unknown network
     * never counts as unmetered.
     *
     * @param onlyUnmetered the setting; settings that cannot be read count as on.
     * @param state the active network now.
     * @param meteredAllowed the admin confirmed this one run over a metered network; it allows a metered network,
     *   never "no network".
     */
    fun problem(onlyUnmetered: Boolean?, state: NetworkState, meteredAllowed: Boolean = false): String? = when {
        onlyUnmetered == false -> null
        state == NetworkState.UNMETERED -> null
        state == NetworkState.NONE -> NO_NETWORK
        meteredAllowed -> null
        else -> WAITS_FOR_UNMETERED
    }

    /**
     * True if the traffic of a run must stay on the unmetered network it was allowed on (every connection pinned to
     * it, stopped once it is lost or metered): the setting is on (or unreadable) and the admin allowed no metered
     * network for this run. False: the default network, as Android chooses it.
     */
    fun pinsToUnmetered(onlyUnmetered: Boolean?, meteredAllowed: Boolean): Boolean =
        onlyUnmetered != false && !meteredAllowed
}
