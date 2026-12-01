package com.dreamsofts.neodm.neo

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.dreamsofts.neodm.engine.resolveRoaming
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One reading of the device's networks (Beta, spec 014, Settings
 * lane). Unlike the engine's [com.dreamsofts.neodm.engine
 * .ConnectivitySnapshot] — which only knows the DEFAULT network —
 * this tracks BOTH transports, because the Dual toggle rule (owner,
 * Bug 2 Phase A) is "ON only when Wi-Fi AND mobile data are both
 * available", and the warn-before-data / stop-on-roaming / daily-cap
 * rules need the active transport and the roaming state.
 *
 * - [wifiAvailable]: a Wi-Fi network is up (transport + INTERNET
 *   capability, validated when the OS knows).
 * - [cellularAvailable]: a cellular network is up (same test).
 * - [activeIsWifi]: the default/active network is Wi-Fi (false =
 *   cellular, or no network — see [isConnected]).
 * - [isRoaming]: the active network is positively reported roaming
 *   (see [com.dreamsofts.neodm.engine.resolveRoaming] — absence of
 *   the `NET_CAPABILITY_NOT_ROAMING` attestation is NOT roaming).
 *   False when there is no active network.
 * - [isConnected]: any usable network is present.
 *
 * Availability is read from [ConnectivityManager.allNetworks] (not
 * just the default), so a second transport that is up but not the
 * default is still seen. Refreshes on every network callback and on
 * capability changes.
 */
data class NetworkAvailability(
    val wifiAvailable: Boolean = false,
    val cellularAvailable: Boolean = false,
    /** The default/active network is Wi-Fi. False also means "none". */
    val activeIsWifi: Boolean = false,
    val isRoaming: Boolean = false,
    val isConnected: Boolean = false,
) {
    companion object {
        val NONE = NetworkAvailability()
    }
}

/**
 * True when dual can be ON: both transports are available. This is
 * the owner's rule, exact (Bug 2 Phase A): the Dual switch is ON
 * only when Wi-Fi AND mobile data are both available.
 */
fun NetworkAvailability.dualAvailable(): Boolean = wifiAvailable && cellularAvailable

/** Human reason when dual is unavailable (null = dual is available). */
fun NetworkAvailability.dualUnavailableReason(): String? = when {
    !wifiAvailable && !cellularAvailable -> "No network — Dual needs Wi-Fi + mobile data"
    !wifiAvailable -> "Dual needs Wi-Fi + mobile data"
    !cellularAvailable -> "Dual needs Wi-Fi + mobile data"
    else -> null
}

/** App-level connectivity source (one registration, behind a class). */
class NetworkAvailabilitySource(
    context: Context,
) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _availability = MutableStateFlow(NetworkAvailability.NONE)
    val availability: StateFlow<NetworkAvailability> = _availability.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = refresh()
        override fun onUnavailable() = refresh()
    }

    init {
        connectivityManager.registerNetworkCallback(
            NetworkRequest.Builder().build(),
            callback,
        )
        refresh()
    }

    /** Stop listening (call when the host is destroyed). */
    fun close() {
        runCatching { connectivityManager.unregisterNetworkCallback(callback) }
    }

    private fun refresh() {
        var wifi = false
        var cellular = false
        for (network in connectivityManager.allNetworks) {
            val caps = connectivityManager.getNetworkCapabilities(network) ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = true
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) cellular = true
        }
        val active = connectivityManager.activeNetwork
        val activeCaps = active?.let { connectivityManager.getNetworkCapabilities(it) }
        val activeIsWifi = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        // Beta Bug 3: roaming resolves through the engine's
        // [com.dreamsofts.neodm.engine.resolveRoaming] — absence of
        // the NOT_ROAMING attestation is not roaming (see its KDoc).
        val isRoaming = resolveRoaming(
            activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING),
        )
        _availability.value = NetworkAvailability(
            wifiAvailable = wifi,
            cellularAvailable = cellular,
            activeIsWifi = activeIsWifi,
            isRoaming = isRoaming,
            isConnected = active != null,
        )
    }
}
