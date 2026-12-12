package top.pietrasik.portcullis.core.network

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * A bare TCP connect: the LAN address is a static lease, so whatever answers is the server.
 */
class LanProbe(
    private val address: InetSocketAddress,
    private val timeoutMillis: Int = DEFAULT_TIMEOUT_MS,
) {
    constructor(host: String, port: Int = 443, timeoutMillis: Int = DEFAULT_TIMEOUT_MS) :
        this(InetSocketAddress(InetAddress.getByName(host), port), timeoutMillis)

    fun reachable(): Boolean = try {
        Socket().use { it.connect(address, timeoutMillis); true }
    } catch (_: IOException) {
        false
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 1500
    }
}
