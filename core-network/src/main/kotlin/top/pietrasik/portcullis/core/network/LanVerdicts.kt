package top.pietrasik.portcullis.core.network

/**
 * The last probe verdict and the network it was made on, held as one immutable value so a
 * reader can never pair a network with a verdict made on a different one.
 */
internal class LanVerdicts {

    private class Verdict(val network: Any, val reachable: Boolean)

    @Volatile private var verdict: Verdict? = null

    fun record(network: Any, reachable: Boolean) {
        verdict = Verdict(network, reachable)
    }

    fun lookup(network: Any): Boolean? = verdict?.takeIf { it.network == network }?.reachable
}