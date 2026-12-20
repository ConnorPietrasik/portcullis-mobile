package top.pietrasik.portcullis.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Cellular is metered by rule; other transports follow `NET_CAPABILITY_NOT_METERED`. */
enum class Metering { Unmetered, Metered }

/** Metering of the default network. Starts [Metering.Metered] until the callback answers. */
class NetworkMetering(context: Context) {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val observed = MutableStateFlow(Metering.Metered)

    val metering: StateFlow<Metering> = observed.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        // No onAvailable: the capabilities are not settled there, and onCapabilitiesChanged
        // follows it immediately on every supported release.
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            observed.value = meteringOf(capabilities)
        }

        // Handover: the successor may already be the default.
        override fun onLost(network: Network) {
            observed.value = read()
        }
    }

    fun start() = connectivity.registerDefaultNetworkCallback(callback)

    private fun read(): Metering {
        val capabilities = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)
            ?: return Metering.Metered
        return meteringOf(capabilities)
    }
}

private fun meteringOf(capabilities: NetworkCapabilities): Metering = meteringOf(
    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
)

/** Cellular is metered; everything else follows the capability. */
fun meteringOf(cellular: Boolean, unmetered: Boolean): Metering =
    if (cellular || !unmetered) Metering.Metered else Metering.Unmetered
