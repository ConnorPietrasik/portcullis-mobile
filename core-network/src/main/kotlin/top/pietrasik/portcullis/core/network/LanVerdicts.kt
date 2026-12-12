package top.pietrasik.portcullis.core.network

/**
 * The last probe verdict and the network it was made on, held as one immutable value so a reader
 * can never pair a network with a verdict made on a different one.
 *
 * A verdict that says the server is not there expires after [leaseNanos] and is made again. A
 * probe that ran while the phone was asleep, or before the local-network permission landed, fails
 * for reasons that have nothing to do with the server, and holding that answer for the life of the
 * network means never noticing the difference. A verdict that says the server *is* there stands
 * until the network changes.
 */
internal class LanVerdicts(
    private val leaseNanos: Long = DEFAULT_LEASE_NS,
    private val clock: () -> Long = System::nanoTime,
) {

    private class Verdict(val network: Any, val reachable: Boolean, val at: Long)

    @Volatile private var verdict: Verdict? = null

    fun record(network: Any, reachable: Boolean) {
        verdict = Verdict(network, reachable, clock())
    }

    /** The last verdict for [network] however old, or null if it has never been made. */
    fun cached(network: Any): Boolean? = verdict?.takeIf { it.network == network }?.reachable

    /** [cached], but a "not reachable" verdict counts only inside its lease. */
    fun lookup(network: Any): Boolean? = verdict
        ?.takeIf { it.network == network && (it.reachable || clock() - it.at < leaseNanos) }
        ?.reachable

    private companion object {
        /** Long enough that being away costs one timed-out connect per half minute. */
        const val DEFAULT_LEASE_NS = 30_000_000_000L
    }
}
