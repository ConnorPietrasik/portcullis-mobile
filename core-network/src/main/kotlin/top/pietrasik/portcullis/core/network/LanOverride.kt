package top.pietrasik.portcullis.core.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import okhttp3.Dns
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * Points [domain] at the LAN address while that address is reachable, and leaves every other
 * name to system DNS.
 *
 * The verdict is cached per [Network] and refreshed on network change, so a request only pays
 * the probe's timeout on a network it has not seen before.
 *
 * Without `ACCESS_LOCAL_NETWORK` Android 17 blocks the connect and reports a timeout, which is
 * indistinguishable from a dead server — so an ungranted permission means no verdict at all
 * rather than a false "not home".
 */
class LanOverride(
    private val context: Context,
    domain: String,
    lanIp: String,
    private val port: Int = 443,
) {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val lanAddress = InetAddress.getByName(lanIp)
    private val probe = LanProbe(InetSocketAddress(lanAddress, port))
    private val verdicts = LanVerdicts()
    private val executor = Executors.newSingleThreadExecutor()

    /** Resolves [domain] to the LAN address while it is reachable. Hand this to an OkHttpClient. */
    val dns: Dns = LanDns(domain, lanAddress, ::reachable)

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            executor.execute {
                if (granted()) verdicts.record(network, probe.reachable())
            }
        }
    }

    /** The verdict for the current network, or null if it has not been probed. Never blocks. */
    fun verdict(): Boolean? = connectivity.activeNetwork?.let(verdicts::lookup)

    fun start() = connectivity.registerDefaultNetworkCallback(callback)

    fun stop() {
        connectivity.unregisterNetworkCallback(callback)
        executor.shutdownNow()
    }

    /** Called from OkHttp's threads, so it may block for up to the probe's timeout. */
    private fun reachable(): Boolean {
        val network = connectivity.activeNetwork ?: return false
        if (!granted()) return false
        verdicts.lookup(network)?.let { return it }
        return probe.reachable().also { verdicts.record(network, it) }
    }

    private fun granted(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
}