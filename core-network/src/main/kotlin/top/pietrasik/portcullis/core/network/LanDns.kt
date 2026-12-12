package top.pietrasik.portcullis.core.network

import okhttp3.Dns
import java.net.InetAddress

/**
 * Resolves [domain] and its subdomains to [lanAddress]; everything else goes to [fallback].
 * Suffix matching is on whole labels.
 */
class LanDns(
    private val domain: String,
    private val lanAddress: InetAddress,
    private val lanReachable: () -> Boolean,
    private val fallback: Dns = Dns.SYSTEM,
) : Dns {

    override fun lookup(hostname: String): List<InetAddress> =
        if (lanReachable() && isUnderDomain(hostname)) listOf(lanAddress) else fallback.lookup(hostname)

    private fun isUnderDomain(hostname: String): Boolean {
        val h = hostname.lowercase()
        val d = domain.lowercase()
        return h == d || h.endsWith(".$d")
    }
}
