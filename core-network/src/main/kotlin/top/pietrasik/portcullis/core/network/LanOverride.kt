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
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Points [domain] at the LAN address while that address is reachable, and leaves every other
 * name to system DNS.
 *
 * The verdict is cached per [Network], so a request only pays the probe's timeout on a network it
 * has not seen before — except that a verdict of "not reachable" expires, and [refresh] is what
 * makes it again.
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
    private val probeScheduled = AtomicBoolean(false)
    private val probeLock = Any()

    /** Resolves [domain] to the LAN address while it is reachable. Hand this to an OkHttpClient. */
    val dns: Dns = LanDns(domain, lanAddress, ::reachable)

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            try {
                executor.execute {
                    if (granted()) probeOnce(network)
                }
            } catch (rejected: RejectedExecutionException) {
                // stop() has already run; there is nothing left to probe for.
            }
        }
    }

    /** The verdict for the current network, or null if it has not been probed. Never blocks. */
    fun verdict(): Boolean? = connectivity.activeNetwork?.let(verdicts::cached)

    /** Whether a probe could succeed at all: without the permission no verdict will ever land. */
    val permissionGranted: Boolean
        get() = granted()

    /**
     * Makes the verdict again once the current one has expired. Something showing the verdict
     * polls this; the probe runs on the executor, so no caller waits for it.
     */
    fun refresh() {
        val network = connectivity.activeNetwork ?: return
        if (verdicts.lookup(network) != null) return
        // Without the permission every probe fails and records nothing, so a poller calling this
        // every couple of seconds would schedule the same doomed probe forever. The UI's prompt
        // for the permission is what makes refreshing worth anything.
        if (!granted()) return
        // A verdict poller calls this every couple of seconds; one scheduled probe is all it can
        // use, so a probe already queued makes this a no-op.
        if (!probeScheduled.compareAndSet(false, true)) return
        try {
            executor.execute {
                try {
                    probeIfStale()
                } finally {
                    probeScheduled.set(false)
                }
            }
        } catch (rejected: RejectedExecutionException) {
            // stop() has already run. Don't take the caller down with it, and don't leave the
            // flag latched true — that would silence refresh() for good.
            probeScheduled.set(false)
        }
    }

    fun start() = connectivity.registerDefaultNetworkCallback(callback)

    fun stop() {
        connectivity.unregisterNetworkCallback(callback)
        executor.shutdownNow()
    }

    private fun probeIfStale() {
        val network = connectivity.activeNetwork ?: return
        if (!granted()) return
        probeOnce(network)
    }

    /** Called from OkHttp's threads, so it may block for up to the probe's timeout. */
    private fun reachable(): Boolean {
        val network = connectivity.activeNetwork ?: return false
        if (!granted()) return false
        return probeOnce(network)
    }

    /** One probe at a time: a caller arriving while one is running waits, then reads its verdict. */
    private fun probeOnce(network: Network): Boolean = synchronized(probeLock) {
        verdicts.lookup(network)?.let { return@synchronized it }
        probe.reachable().also { verdicts.record(network, it) }
    }

    private fun granted(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
}
