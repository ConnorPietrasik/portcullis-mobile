package top.pietrasik.portcullis.core.network

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LanVerdictsTest {

    private val home = Any()
    private val elsewhere = Any()

    @Test
    fun `a verdict is only reported for the network it was made on`() {
        val verdicts = LanVerdicts()
        verdicts.record(home, true)

        assertTrue(verdicts.lookup(home)!!)
        assertNull(verdicts.lookup(elsewhere))
    }

    @Test
    fun `a new probe replaces the old verdict wholesale`() {
        val verdicts = LanVerdicts()
        verdicts.record(home, true)
        verdicts.record(elsewhere, false)

        assertFalse(verdicts.lookup(elsewhere)!!)
        assertNull(verdicts.lookup(home))
    }

    @Test
    fun `an unprobed network has no verdict`() {
        assertNull(LanVerdicts().lookup(home))
    }

    // A probe that timed out is not a fact about the server: the phone may have been asleep, or
    // the permission not yet granted. So the answer is re-made rather than held.
    @Test
    fun `a verdict that says the server is away expires`() {
        var now = 0L
        val lease = 1_000_000_000L
        val verdicts = LanVerdicts(leaseNanos = lease, clock = { now })
        verdicts.record(home, false)

        now = lease - 1
        assertFalse(verdicts.lookup(home)!!)
        now = lease
        assertNull(verdicts.lookup(home))
    }

    @Test
    fun `a verdict that says the server is home does not`() {
        var now = 0L
        val verdicts = LanVerdicts(leaseNanos = 1_000_000_000L, clock = { now })
        verdicts.record(home, true)

        now = 600_000_000_000L
        assertTrue(verdicts.lookup(home)!!)
    }

    @Test
    fun `re-making a verdict does not carry over to another network`() {
        var now = 0L
        val verdicts = LanVerdicts(leaseNanos = 1_000_000_000L, clock = { now })
        verdicts.record(home, false)
        now = 2_000_000_000L
        verdicts.record(elsewhere, true)

        assertNull(verdicts.lookup(home))
        assertTrue(verdicts.lookup(elsewhere)!!)
    }

    // The screen shows the last verdict however old, so an expired "away" does not flicker to
    // "probing" between the lease running out and the next probe answering.
    @Test
    fun `cached reports the verdict however old`() {
        var now = 0L
        val verdicts = LanVerdicts(leaseNanos = 1_000_000_000L, clock = { now })
        verdicts.record(home, false)

        now = 600_000_000_000L
        assertFalse(verdicts.cached(home)!!)
        assertNull(verdicts.lookup(home))
    }
}
