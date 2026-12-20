package dev.eldershell.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import java.util.concurrent.atomic.AtomicReference

/** Reads the active network for [NetworkUse] and pins a run's connections to it. Never throws. */
object SystemNetwork {
    /** The active network now; [NetworkState.NONE] if there is none or it cannot be read. Reads nothing that names it. */
    fun state(context: Context): NetworkState = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        stateOf(cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) })
    } catch (t: Throwable) {
        Log.w(TAG, "active network not readable (${t.javaClass.simpleName})")
        NetworkState.NONE
    }

    fun stateOf(caps: NetworkCapabilities?): NetworkState = when {
        caps == null -> NetworkState.NONE
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> NetworkState.UNMETERED
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkState.METERED_WIFI
        else -> NetworkState.METERED_OTHER
    }

    /**
     * The route for one run's traffic. While "Only over Wi-Fi" holds ([NetworkUse.pinsToUnmetered]): the active
     * network if it is unmetered now, every connection bound to it ([Network.openConnection]: no fall-over to mobile
     * data on connect, on a redirect or on a DNS lookup) and watched by a network callback for the route's lifetime
     * (stopped at once when it is lost or becomes metered; [PinnedRoute]); else a [HeldRoute] with the reason. With
     * the setting off or the admin's allowance: [DefaultRoute]. Any error holds the traffic back (fail-closed). The
     * caller closes the route.
     */
    fun route(context: Context, onlyUnmetered: Boolean?, meteredAllowed: Boolean): NetworkRoute {
        if (!NetworkUse.pinsToUnmetered(onlyUnmetered, meteredAllowed)) return DefaultRoute
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java)
                ?: return HeldRoute(NetworkUse.NO_NETWORK)
            val network = cm.activeNetwork ?: return HeldRoute(NetworkUse.NO_NETWORK)
            NetworkUse.problem(onlyUnmetered, stateOf(cm.getNetworkCapabilities(network)))?.let {
                return HeldRoute(it)
            }
            pinned(cm, network, onlyUnmetered)
        } catch (t: Throwable) {
            Log.w(TAG, "no route (${t.javaClass.simpleName})")
            HeldRoute(NetworkUse.NO_NETWORK)
        }
    }

    private fun pinned(cm: ConnectivityManager, network: Network, onlyUnmetered: Boolean?): NetworkRoute {
        val callback = AtomicReference<ConnectivityManager.NetworkCallback?>(null)
        val route = PinnedRoute(
            opener = { network.openConnection(it) },
            look = { NetworkUse.problem(onlyUnmetered, stateOf(cm.getNetworkCapabilities(network))) },
            // Unregistered once, however often the route is closed.
            onClose = { callback.getAndSet(null)?.let { cm.unregisterNetworkCallback(it) } },
            offThread = { work -> Thread(work, "ElderShellNetworkStop").apply { isDaemon = true }.start() },
        )
        val watch = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(lost: Network) {
                try {
                    if (lost == network) stopSafely(route, NetworkUse.NO_NETWORK)
                } catch (t: Throwable) {
                    Log.w(TAG, "onLost failed (${t.javaClass.simpleName})")
                }
            }

            override fun onCapabilitiesChanged(changed: Network, caps: NetworkCapabilities) {
                val reason = try {
                    if (changed != network) return
                    NetworkUse.problem(onlyUnmetered, stateOf(caps))
                } catch (t: Throwable) {
                    NetworkUse.NO_NETWORK
                }
                if (reason != null) stopSafely(route, reason)
            }
        }
        try {
            // Every network (a VPN included), filtered to the pinned one above.
            cm.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities().build(), watch)
            callback.set(watch)
            route.watching = true
        } catch (t: Throwable) {
            // Without the watch the backstop look of the route still stops the traffic within a second.
            Log.w(TAG, "network not watched (${t.javaClass.simpleName})")
        }
        return route
    }

    /** Nothing may throw out of the system's callback. */
    private fun stopSafely(route: PinnedRoute, reason: String) {
        try {
            route.stop(reason)
        } catch (t: Throwable) {
            Log.w(TAG, "stop failed (${t.javaClass.simpleName})")
        }
    }

    private const val TAG = "ElderShellNetwork"
}
